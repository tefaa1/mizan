-- V161: supplier and employee bank accounts (docs/spec/r2a.md 2.2, 7.4). Tenant-wide like party; fenced to the own
-- party (never the line manager's team). Clone step 195 (after document 190: the letter FK).

create table party_bank_account (
    id                  uuid        primary key,
    tenant_id           uuid        not null references tenant (id) on delete cascade,
    party_id            uuid        not null references party (id),
    currency            char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    bank_name           text        not null,
    bic                 text        null check (bic ~ '^[A-Z]{6}[A-Z0-9]{2}([A-Z0-9]{3})?$'),
    account_holder_name text        not null,
    iban_ciphertext     bytea       not null,
    iban_key_id         text        not null,
    iban_hmac           bytea       not null,
    iban_last4          text        not null check (iban_last4 ~ '^[0-9A-Z]{4}$'),
    state               text        not null
        check (state in ('REQUESTED', 'VERIFIED', 'APPROVED', 'COOLING_OFF', 'ACTIVE', 'RETIRED', 'REJECTED')),
    origin              text        not null check (origin in ('PORTAL', 'BACKOFFICE', 'OPENING')),
    requested_by        uuid        not null references app_user (id),
    requested_at        timestamptz not null,
    verified_by         uuid        null references app_user (id),
    verified_at         timestamptz null,
    callback            jsonb       null check (callback is null or jsonb_typeof(callback) = 'object'),
    letter_document_id  uuid        null references document (id),
    approval_request_id uuid        null references approval_request (id),
    approved_by         uuid        null references app_user (id),
    approved_at         timestamptz null,
    cooling_off_until   date        null,
    activated_on        date        null,
    retired_on          date        null,
    rejected_by         uuid        null references app_user (id),
    rejection_reason    text        null,
    replaces_account_id uuid        null references party_bank_account (id),
    version             int         not null default 0,
    created_at          timestamptz not null default now(),
    constraint party_bank_account_verifier_check check (verified_by is null or verified_by <> requested_by),
    constraint party_bank_account_approver_check check (approved_by is null
        or (approved_by <> requested_by and approved_by is distinct from verified_by))
);
create unique index party_bank_account_one_active on party_bank_account (tenant_id, party_id, currency)
    where state = 'ACTIVE';
create unique index party_bank_account_one_pending on party_bank_account (tenant_id, party_id)
    where state in ('REQUESTED', 'VERIFIED', 'APPROVED', 'COOLING_OFF');
create index party_bank_account_hmac_idx on party_bank_account (tenant_id, iban_hmac);
comment on table party_bank_account is
    'R2a: payee bank accounts of suppliers and employees; maker, verifier (call-back) and approver differ.';

create function party_bank_account_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = public, pg_temp
as
$fn$
begin
    if tg_op = 'INSERT' then
        if (select p.kind from party p where p.id = new.party_id) not in ('SUPPLIER', 'EMPLOYEE') then
            raise exception 'party % cannot hold a payee bank account', new.party_id
                using detail = json_build_object('rule', 'invalid_party_kind', 'partyId', new.party_id)::text;
        end if;
        return new;
    end if;
    if (new.iban_ciphertext, new.iban_key_id, new.iban_hmac, new.iban_last4, new.party_id, new.currency,
        new.requested_by, new.tenant_id)
        is distinct from (old.iban_ciphertext, old.iban_key_id, old.iban_hmac, old.iban_last4, old.party_id,
                          old.currency, old.requested_by, old.tenant_id) then
        raise exception 'bank account % keeps its IBAN, party and currency', old.id
            using errcode = 'MZ008', detail = json_build_object('table', 'party_bank_account', 'id', old.id)::text;
    end if;
    if new.state is distinct from old.state and not (
        (old.state = 'REQUESTED' and new.state in ('VERIFIED', 'REJECTED'))
            or (old.state = 'VERIFIED' and new.state in ('APPROVED', 'COOLING_OFF', 'ACTIVE', 'REJECTED'))
            or (old.state = 'APPROVED' and new.state in ('COOLING_OFF', 'ACTIVE'))
            or (old.state = 'COOLING_OFF' and new.state in ('ACTIVE', 'REJECTED'))
            or (old.state = 'ACTIVE' and new.state = 'RETIRED')) then
        raise exception 'bank account % cannot move from % to %', old.id, old.state, new.state
            using errcode = 'MZ010',
                detail = json_build_object('subjectType', 'BANK_ACCOUNT', 'from', old.state, 'to', new.state)::text;
    end if;
    return new;
end
$fn$;
create trigger party_bank_account_guard
    before insert or update on party_bank_account
    for each row
execute function party_bank_account_guard();

select platform_enable_rls('party_bank_account');
select platform_enable_portal_fence('party_bank_account', 'party_id', null, false, true);

create view public.v_party_bank_account with (security_invoker = true) as
select b.tenant_id,
       b.id,
       b.party_id,
       b.currency,
       b.bank_name,
       b.bic,
       b.iban_last4,
       b.state,
       b.origin,
       b.cooling_off_until,
       b.activated_on,
       b.retired_on,
       b.replaces_account_id
from party_bank_account b;
comment on view public.v_party_bank_account is 'R2a: payee bank accounts without ciphertext (payables SQL reads it).';

create function clone_platform_party_bank_account(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into party_bank_account (id, tenant_id, party_id, currency, bank_name, bic, account_holder_name,
                                    iban_ciphertext, iban_key_id, iban_hmac, iban_last4, state, origin, requested_by,
                                    requested_at, verified_by, verified_at, callback, letter_document_id,
                                    approval_request_id, approved_by, approved_at, cooling_off_until, activated_on,
                                    retired_on, rejected_by, rejection_reason, replaces_account_id, version,
                                    created_at)
    select remap_id(b.id, target), target, remap_id(b.party_id, target), b.currency, b.bank_name, b.bic,
           b.account_holder_name, b.iban_ciphertext, b.iban_key_id, b.iban_hmac, b.iban_last4, b.state, b.origin,
           remap_id(b.requested_by, target), b.requested_at, remap_id(b.verified_by, target), b.verified_at,
           b.callback, remap_id(b.letter_document_id, target), remap_id(b.approval_request_id, target),
           remap_id(b.approved_by, target), b.approved_at, b.cooling_off_until, b.activated_on, b.retired_on,
           remap_id(b.rejected_by, target), b.rejection_reason, null, b.version, b.created_at
    from party_bank_account b
    where b.tenant_id = seed;
    update party_bank_account t
    set replaces_account_id = remap_id(b.replaces_account_id, target)
    from party_bank_account b
    where b.tenant_id = seed
      and b.replaces_account_id is not null
      and t.id = remap_id(b.id, target);
end
$fn$;
revoke execute on function clone_platform_party_bank_account(uuid, uuid) from public;
insert into tenant_clone_step (ordinal, module, clone_fn) values (195, 'platform', 'clone_platform_party_bank_account');

revoke insert, update, delete, truncate on public.v_party_bank_account from mizan_app;
