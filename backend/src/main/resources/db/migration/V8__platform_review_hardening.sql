-- =====================================================================================================================
-- V8: platform hardening after the portfolio review (SPEC 2.3, 3.1, 3.2; ADR-013)
--   1. principal helpers: platform_principal_kind(), platform_portal_party_id(), platform_portal_user_id()
--   2. the portal fence: platform_portal_table (owner-only registry) and
--      platform_enable_portal_fence(regclass, party_column text, user_column text)
--   3. TEMPORARY on the database for mizan_app (intake stages statement lines with COPY into a temporary table)
--   4. webhook payload retention: webhook_inbox.payload_redacted_at, platform_redact_webhook_payloads(interval) and the
--      clone step that carries the new column
-- =====================================================================================================================

-- 1. Principal helpers -------------------------------------------------------------------------------------------------
-- The tenant-aware transaction manager sets, in one statement at transaction begin, app.tenant_id, app.entity_ids,
-- app.principal_kind and, for portal sessions only, app.party_id and app.user_id (empty otherwise).

-- The principal kind of the transaction: 'staff', 'system', 'portal', or '' for anything else (unset, blank, unknown).
-- Case and surrounding blanks are ignored exactly as in platform_entity_scope(), so both policies agree on the caller.
create or replace function platform_principal_kind() returns text
    language sql
    stable
    parallel safe
    set search_path = pg_catalog, pg_temp
as
$fn$
select case lower(btrim(coalesce(current_setting('app.principal_kind', true), '')))
           when 'staff' then 'staff'
           when 'system' then 'system'
           when 'portal' then 'portal'
           else ''
       end
$fn$;
grant execute on function platform_principal_kind() to mizan_app;

-- The party (app.party_id) and the user (app.user_id) of a portal session, or null when the setting is unset, blank or
-- not a uuid: a malformed setting matches no row instead of raising (fail closed).
create or replace function platform_portal_party_id() returns uuid
    language plpgsql
    stable
    parallel safe
    set search_path = pg_catalog, pg_temp
as
$fn$
declare
    raw text := btrim(coalesce(current_setting('app.party_id', true), ''));
begin
    if raw !~ '^[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}$' then
        return null;
    end if;
    return raw::uuid;
end
$fn$;
grant execute on function platform_portal_party_id() to mizan_app;

create or replace function platform_portal_user_id() returns uuid
    language plpgsql
    stable
    parallel safe
    set search_path = pg_catalog, pg_temp
as
$fn$
declare
    raw text := btrim(coalesce(current_setting('app.user_id', true), ''));
begin
    if raw !~ '^[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}$' then
        return null;
    end if;
    return raw::uuid;
end
$fn$;
grant execute on function platform_portal_user_id() to mizan_app;

-- 2. The portal fence (PRODUCT PP-2, SPEC 2.3, ADR-013) ----------------------------------------------------------------
-- Every table that portal users (employees, suppliers; R2a) may read is registered here by
-- platform_enable_portal_fence(). PrincipalIsolationIT fails when a registered table lacks the portal_fence policy
-- (pg_policies), so a later migration cannot drop or rename it silently. Owner-only metadata: the application role has no
-- privilege on it.
create table platform_portal_table (
    schema_name   text        not null,
    table_name    text        not null,
    party_column  text        null,
    user_column   text        null,
    registered_at timestamptz not null default now(),
    primary key (schema_name, table_name),
    constraint platform_portal_table_column_check check (party_column is not null or user_column is not null)
);
revoke all on platform_portal_table from mizan_app;
comment on table platform_portal_table is
    'Tables fenced for portal sessions by platform_enable_portal_fence(); owner-only, checked against pg_policies.';

-- Adds the RESTRICTIVE policy portal_fence to a table that already has the tenant policy (platform_enable_rls first),
-- for every command (reads and writes):
--   * staff and system sessions pass (the tenant and entity policies still apply to them);
--   * a portal session sees and writes only rows whose party column equals app.party_id or whose user column equals
--     app.user_id;
--   * a session without a principal kind, or a portal session whose setting is missing, sees nothing.
-- party_column and user_column name uuid columns of the table; one of them may be null. The settings are read once per
-- statement (InitPlans), not per row. Re-running it replaces the policy and the registration.
create or replace function platform_enable_portal_fence(tbl regclass, party_column text, user_column text)
    returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
declare
    party_col  text := nullif(btrim(coalesce(party_column, '')), '');
    user_col   text := nullif(btrim(coalesce(user_column, '')), '');
    rel_schema text;
    rel_name   text;
    col_type   regtype;
    col        text;
    matches    text[] := '{}';
    predicate  text;
begin
    if tbl is null then
        raise exception 'platform_enable_portal_fence: the table is required' using errcode = '22004';
    end if;
    if party_col is null and user_col is null then
        raise exception 'platform_enable_portal_fence(%): name a party column, a user column or both', tbl
            using errcode = '22023';
    end if;
    if not exists (select 1 from pg_policy p where p.polrelid = tbl and p.polname = 'tenant_isolation') then
        raise exception 'platform_enable_portal_fence: call platform_enable_rls(%) first', tbl using errcode = '55000';
    end if;
    foreach col in array array_remove(array[party_col, user_col], null)
        loop
            select a.atttypid::regtype into col_type
            from pg_attribute a
            where a.attrelid = tbl and a.attname = col and a.attnum > 0 and not a.attisdropped;
            if not found then
                raise exception 'platform_enable_portal_fence: % has no column %', tbl, col using errcode = '42703';
            end if;
            if col_type <> 'uuid'::regtype then
                raise exception 'platform_enable_portal_fence: %.% is %, not uuid', tbl, col, col_type
                    using errcode = '42804';
            end if;
        end loop;
    if party_col is not null then
        matches := matches || format('%I = (select platform_portal_party_id())', party_col);
    end if;
    if user_col is not null then
        matches := matches || format('%I = (select platform_portal_user_id())', user_col);
    end if;
    predicate := format('(select platform_principal_kind()) in (%L, %L)'
                            || ' or ((select platform_principal_kind()) = %L and (%s))',
                        'staff', 'system', 'portal', array_to_string(matches, ' or '));

    if exists (select 1 from pg_policy p where p.polrelid = tbl and p.polname = 'portal_fence') then
        execute format('drop policy portal_fence on %s', tbl);
    end if;
    execute format('create policy portal_fence on %s as restrictive using (%s) with check (%s)',
                   tbl, predicate, predicate);

    select n.nspname, c.relname into rel_schema, rel_name
    from pg_class c
    join pg_namespace n on n.oid = c.relnamespace
    where c.oid = tbl;
    insert into platform_portal_table (schema_name, table_name, party_column, user_column)
    values (rel_schema, rel_name, party_col, user_col)
    on conflict (schema_name, table_name) do update
        set party_column  = excluded.party_column,
            user_column   = excluded.user_column,
            registered_at = now();
end
$fn$;
revoke execute on function platform_enable_portal_fence(regclass, text, text) from public;

-- 3. Temporary tables for the application -------------------------------------------------------------------------------
-- Intake stages parsed statement lines with COPY into "create temp table ... on commit drop" (docs/spec/intake.md D23).
-- PUBLIC holds TEMPORARY on a new database, but a hardened cluster may revoke it: grant it to mizan_app explicitly.
-- Temporary tables are private to the session and dropped at commit, so they carry no tenant data across requests.
do
$do$
begin
    execute format('grant temporary on database %I to mizan_app', current_database());
end
$do$;

-- 4. Webhook payload retention ----------------------------------------------------------------------------------------
-- Raw store deliveries carry customer names, phones and addresses. Once a delivery is final (PROCESSED, DUPLICATE or
-- FAILED) and older than the retention (app.webhooks.payload-retention, default 30 days, real time), the daily job
-- platform.redact-webhook-payloads replaces its payload with {"redacted": true}. The envelope (connector, event id, topic,
-- status, attempts, error, times) stays for the Integrations screen; a redacted delivery can no longer be replayed.
alter table webhook_inbox add column payload_redacted_at timestamptz null;
comment on column webhook_inbox.payload_redacted_at is
    'When the raw payload was replaced by {"redacted": true} after the retention period; null = payload kept.';

-- Cross-tenant like the idempotency purge (the job runs as a system job, no tenant bound); at least a day of retention.
create or replace function platform_redact_webhook_payloads(older_than interval) returns integer
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
declare
    redacted integer;
begin
    if older_than is null or older_than < interval '1 day' then
        raise exception 'platform_redact_webhook_payloads: keep payloads at least a day (got %)', older_than
            using errcode = '22023';
    end if;
    update webhook_inbox i
    set payload             = '{"redacted": true}'::jsonb,
        payload_redacted_at = now()
    where i.payload_redacted_at is null
      and i.status in ('PROCESSED', 'DUPLICATE', 'FAILED')
      and i.received_at < now() - older_than;
    get diagnostics redacted = row_count;
    return redacted;
end
$fn$;
revoke execute on function platform_redact_webhook_payloads(interval) from public;
grant execute on function platform_redact_webhook_payloads(interval) to mizan_app;

-- V4's clone step, re-declared to carry the new column (a sandbox keeps its seed's redactions).
create or replace function clone_platform_webhook_inbox(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into webhook_inbox (id, tenant_id, connector_id, provider_event_id, topic, received_at, signature_ok, payload,
                               status, attempts, last_error, processed_at, created_at, payload_redacted_at)
    select remap_id(w.id, target), target, remap_id(w.connector_id, target), w.provider_event_id, w.topic,
           w.received_at, w.signature_ok, w.payload, w.status, w.attempts, w.last_error, w.processed_at, w.created_at,
           w.payload_redacted_at
    from webhook_inbox w
    where w.tenant_id = seed;
end
$fn$;
revoke execute on function clone_platform_webhook_inbox(uuid, uuid) from public;
