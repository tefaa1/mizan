-- V160_3: platform additions of R2a (docs/spec/r2a.md 2.2, 6.1). r2-integration 1.2 names this file V160; R1 already
-- ships V160__platform_cut_over_month_start.sql, so it runs as V160_3 (r2-contracts-notes D-P1). The portal columns,
-- approval category/evidence and the v_approval_* views are in V9_3 because module migrations read them.

-- 1. Local accounts (prod auth mode only) --------------------------------------------------------------------------
alter table app_user
    add column password_hash          text        null,
    add column password_set_at        timestamptz null,
    add column invite_token_hash      bytea       null,
    add column invite_expires_at      timestamptz null,
    add column totp_secret_ciphertext bytea       null,
    add column totp_key_id            text        null,
    add column totp_enrolled_at       timestamptz null,
    add column totp_last_step         bigint      null,
    add column failed_logins          int         not null default 0 check (failed_logins >= 0),
    add column locked_until           timestamptz null,
    add column last_login_at          timestamptz null,
    add constraint app_user_totp_check check ((totp_secret_ciphertext is null) = (totp_key_id is null));
create unique index app_user_login_email on app_user (lower(email)) where password_hash is not null;

-- The login lookup runs before a tenant is known: SECURITY DEFINER, REAL tenants only.
create function platform_find_login(p_email text)
    returns table
            (
                user_id       uuid,
                tenant_id     uuid,
                app           text,
                password_hash text,
                totp_enrolled boolean,
                active        boolean,
                locked_until  timestamptz
            )
    language sql
    stable
    security definer
    set search_path = public, pg_temp
as
$fn$
select u.id, u.tenant_id, u.app, u.password_hash, u.totp_enrolled_at is not null, u.active, u.locked_until
from app_user u
         join tenant t on t.id = u.tenant_id
where lower(u.email) = lower(p_email)
  and u.password_hash is not null
  and t.kind = 'REAL'
$fn$;
revoke execute on function platform_find_login(text) from public;
grant execute on function platform_find_login(text) to mizan_app;

-- 5 consecutive failures lock the account for 15 minutes (wall clock: an authentication fact, not a business date).
create function platform_record_login(p_user uuid, p_success boolean) returns void
    language sql
    volatile
    security definer
    set search_path = public, pg_temp
as
$fn$
update app_user u
set failed_logins = case when p_success then 0 else u.failed_logins + 1 end,
    locked_until  = case
                        when p_success then null
                        when u.failed_logins + 1 >= 5 then clock_timestamp() + interval '15 minutes'
                        else u.locked_until end,
    last_login_at = case when p_success then clock_timestamp() else u.last_login_at end
from tenant t
where u.id = p_user
  and t.id = u.tenant_id
  and t.kind = 'REAL'
$fn$;
revoke execute on function platform_record_login(uuid, boolean) from public;
grant execute on function platform_record_login(uuid, boolean) to mizan_app;

-- 2. Approvals: line manager, reminders, RETURN ------------------------------------------------------------------
alter table approval_request
    add column line_manager_user_id uuid null references app_user (id),
    add column reminders_sent       int  not null default 0 check (reminders_sent >= 0),
    add column last_reminded_on     date null,
    add column escalated_on         date null;
alter table approval_request drop constraint approval_request_state_check;
alter table approval_request add constraint approval_request_state_check
    check (state in ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED', 'RETURNED'));
alter table approval_decision drop constraint approval_decision_decision_check;
alter table approval_decision add constraint approval_decision_decision_check
    check (decision in ('APPROVE', 'REJECT', 'RETURN'));

-- 3. Delegation --------------------------------------------------------------------------------------------------
alter table role_grant
    add column delegate_of_user_id uuid null references app_user (id),
    add column note                text null,
    add constraint role_grant_delegation_check check (delegate_of_user_id is null
        or (delegate_of_user_id <> user_id and valid_to is not null and valid_to <= valid_from + 31));

-- 4. Documents and connectors ------------------------------------------------------------------------------------
alter table document drop constraint document_kind_check;
alter table document add constraint document_kind_check
    check (kind in ('UPLOAD', 'EVIDENCE_PACK', 'EVIDENCE_CSV', 'EMAIL', 'EXPORT', 'PRINT', 'SAMPLE', 'RECEIPT',
                    'INVOICE', 'PAYMENT_FILE'));
alter table connector drop constraint connector_kind_check;
alter table connector add constraint connector_kind_check
    check (kind in ('SHOPIFY_MOCK', 'COURIER_FEED_MOCK', 'FX_MOCK', 'ETA_MOCK'));

-- 5. Clone steps carry the new columns (sandbox users never get credentials) -------------------------------------
create or replace function clone_platform_role_grant(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into role_grant (id, tenant_id, user_id, role, entity_ids, valid_from, valid_to, amount_cap_minor,
                            granted_by, state, approval_request_id, created_at, delegate_of_user_id, note)
    select remap_id(g.id, target), target, remap_id(g.user_id, target), g.role,
           case
               when g.entity_ids is null then null
               else coalesce((select array_agg(remap_id(x.e, target) order by x.o)
                              from unnest(g.entity_ids) with ordinality as x(e, o)), '{}'::uuid[])
               end,
           g.valid_from, g.valid_to, g.amount_cap_minor, remap_id(g.granted_by, target), g.state,
           remap_id(g.approval_request_id, target), g.created_at, remap_id(g.delegate_of_user_id, target), g.note
    from role_grant g
    where g.tenant_id = seed;
end
$fn$;

create or replace function clone_platform_approval_request(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into approval_request (id, tenant_id, entity_id, subject_type, subject_id, maker_id, amount_minor, currency,
                                  policy_id, policy_version, required_levels, current_level, state, summary, payload,
                                  decided_at, version, created_at, party_id, category, line_manager_user_id,
                                  reminders_sent, last_reminded_on, escalated_on)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), r.subject_type,
           remap_id(r.subject_id, target), remap_id(r.maker_id, target), r.amount_minor, r.currency,
           remap_id(r.policy_id, target), r.policy_version, r.required_levels, r.current_level, r.state, r.summary,
           r.payload, r.decided_at, r.version, r.created_at, remap_id(r.party_id, target), r.category,
           remap_id(r.line_manager_user_id, target), r.reminders_sent, r.last_reminded_on, r.escalated_on
    from approval_request r
    where r.tenant_id = seed;
end
$fn$;
