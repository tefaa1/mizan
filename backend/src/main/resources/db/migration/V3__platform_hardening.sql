-- =====================================================================================================================
-- V3: platform hardening (foundation review, docs/foundation-review.md)
--   1. tenant is read-only for the application role. Its writes go through SECURITY DEFINER functions: the activity
--      stamp (always "now") and the demo clock, which moves a SANDBOX tenant's business date forward by 1 to 30
--      business days of its primary entity's calendar.
--   2. work_item.lease_id: a fresh token per claim. Completing or failing an attempt must present it, so an attempt whose
--      lease expired cannot commit, even when the same worker process has re-claimed the item meanwhile.
--   3. app_user.session_version: session tokens carry the version they were issued with; bumping it revokes them.
--
-- Rule for later migrations: V1's default privileges give mizan_app SELECT/INSERT/UPDATE/DELETE on every new table.
-- That is right for tenant-scoped tables (RLS confines it to the bound tenant). A table WITHOUT row level security must
-- revoke what the application does not need, as tenant does here; RowLevelSecurityIT fails for any table without RLS
-- that mizan_app can write, apart from the cross-tenant work queue.
-- =====================================================================================================================

-- 1. tenant -----------------------------------------------------------------------------------------------------------
-- Tenants are created and deleted by platform_clone_tenant() / platform_delete_tenant() only. Without this revoke the
-- application role could rewrite any tenant (kind, business date, name), e.g. turn a SANDBOX into a SEED tenant.
-- The app's writes go through narrow functions instead: the activity stamp below and the demo clock further down.
revoke insert, update, delete on tenant from mizan_app;

-- Stamps the tenant as active now (the sandbox purge reads last_active_at) and reports whether it still exists; a
-- session whose tenant is gone ends. Only "now": the application cannot backdate a sandbox into the purge.
create or replace function platform_touch_tenant(target uuid) returns boolean
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
begin
    update tenant set last_active_at = now() where id = target;
    return found;
end;
$fn$;

revoke execute on function platform_touch_tenant(uuid) from public;
grant execute on function platform_touch_tenant(uuid) to mizan_app;

-- The demo clock: moves a sandbox's business date (tenant.as_of_date) forward by n business days of its primary
-- entity's calendar and returns the dates before and after. SANDBOX tenants only (42501), n from 1 to 30 (22023), and
-- only for the tenant bound to the calling transaction (42501). The calendar functions it calls are created in V4;
-- PL/pgSQL resolves them when the function first runs.
create or replace function platform_advance_business_days(target uuid, n int)
    returns table (previous_date date, new_date date)
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
declare
    target_kind    text;
    current_date_  date;
    primary_entity uuid;
    calendar       uuid;
    advanced       date;
begin
    if target is null or n is null then
        raise exception 'platform_advance_business_days: target and n are required' using errcode = '22004';
    end if;
    if n < 1 or n > 30 then
        raise exception 'platform_advance_business_days: n must be between 1 and 30, got %', n using errcode = '22023';
    end if;
    if target is distinct from nullif(current_setting('app.tenant_id', true), '')::uuid then
        raise exception 'platform_advance_business_days: tenant % is not the tenant of this transaction', target
            using errcode = '42501';
    end if;

    select t.kind, t.as_of_date, t.primary_entity_id
    into target_kind, current_date_, primary_entity
    from tenant t
    where t.id = target
        for update;
    if not found then
        raise exception 'platform_advance_business_days: tenant % does not exist', target using errcode = 'P0002';
    end if;
    if target_kind <> 'SANDBOX' then
        raise exception 'platform_advance_business_days: tenant % is a % tenant, only SANDBOX dates can be moved',
            target, target_kind using errcode = '42501';
    end if;
    if primary_entity is null then
        raise exception 'platform_advance_business_days: tenant % has no primary legal entity', target
            using errcode = '55000';
    end if;

    calendar := platform_entity_calendar(primary_entity);
    advanced := platform_add_business_days(calendar, current_date_, n);
    update tenant t set as_of_date = advanced where t.id = target;

    previous_date := current_date_;
    new_date := advanced;
    return next;
end
$fn$;
revoke execute on function platform_advance_business_days(uuid, int) from public;
grant execute on function platform_advance_business_days(uuid, int) to mizan_app;

-- 2. work item leases ---------------------------------------------------------------------------------------------------
alter table work_item add column lease_id uuid null;
comment on column work_item.lease_id is
    'Token of the current claim of a RUNNING item (null otherwise). DONE/failed updates must match it.';

-- 3. session revocation -------------------------------------------------------------------------------------------------
-- clone_platform_app_user() lists its columns, so sandbox users start at 0 like the seed's.
alter table app_user add column session_version integer not null default 0;
comment on column app_user.session_version is
    'Sessions carry the version they were issued with; bump it (logout, persona switch, deactivation) to revoke them.';
