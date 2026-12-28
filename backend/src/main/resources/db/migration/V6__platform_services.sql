-- =====================================================================================================================
-- V6: platform services (P2, docs/spec/platform.md)
--   1. mizan_cloner gets LOGIN and a password from configuration (placeholder cloner_db_password <-
--      MIZAN_CLONER_DB_PASSWORD) and becomes the only role that may execute platform_clone_tenant() and
--      platform_delete_tenant(): they are revoked from mizan_app and PUBLIC (SPEC 3.5, RequestThreadsCannotCloneIT).
--   2. The sandbox pool: pool_state RETIRED; platform_pool_add_sandbox() and platform_pool_retire_warm() for the pool
--      worker (clone + WARM in one statement; WARM clones found by a new instance retired on its first pass);
--      platform_claim_sandbox() and platform_retire_sandbox() for the application role;
--      platform_touch_tenant() treats a RETIRED sandbox as gone, so its sessions end at once.
--   3. Webhooks: platform_connector_tenant() tells the unauthenticated webhook endpoint which tenant a connector
--      belongs to (connector has row-level security, and no tenant is bound before the signature is checked).
--   4. Idempotency keys: platform_purge_idempotency_keys() for the 24-hour retention reaper (a job without a tenant
--      cannot see the rows through row-level security).
--   5. Blobs: platform_put_blob() refreshes a re-stored blob; platform_purge_orphan_blobs() deletes the blobs no document
--      references any more (left behind by deleted sandboxes), for the sandbox purge as mizan_cloner.
-- =====================================================================================================================

-- 1. mizan_cloner -----------------------------------------------------------------------------------------------------
-- V1 created the role (NOLOGIN, no attributes); the migration owner, which created it, may give it LOGIN and a password.
-- Its other attributes are only checked: changing SUPERUSER, CREATEDB or BYPASSRLS needs those attributes, which the
-- owner (an ordinary role with CREATEROLE, db/init/01-mizan-owner.sql) does not have.
do
$do$
declare
    -- Dollar-quoted with spaces around the placeholder, exactly like the application role's password in V1.
    cloner_password constant text := btrim($pw$ ${cloner_db_password} $pw$);
begin
    if exists (select 1 from pg_roles where rolname = 'mizan_cloner') then
        execute format('alter role mizan_cloner with login password %L', cloner_password);
    else
        execute format('create role mizan_cloner with login nosuperuser nocreatedb nocreaterole nobypassrls password %L',
                       cloner_password);
    end if;
    if exists (select 1
               from pg_roles
               where rolname = 'mizan_cloner' and (rolsuper or rolbypassrls or rolcreaterole or rolcreatedb)) then
        raise exception 'mizan_cloner must be NOSUPERUSER NOBYPASSRLS NOCREATEROLE NOCREATEDB';
    end if;
    execute format('grant connect on database %I to mizan_cloner', current_database());
end
$do$;

-- Request threads run as mizan_app: from now on they cannot create or delete tenants at all.
revoke execute on function platform_clone_tenant(uuid, uuid, text) from public, mizan_app;
revoke execute on function platform_delete_tenant(uuid) from public, mizan_app;
grant execute on function platform_clone_tenant(uuid, uuid, text) to mizan_cloner;
grant execute on function platform_delete_tenant(uuid) to mizan_cloner;

-- The pool worker reads the tenant list (counts, idle and surplus sandboxes); it writes tenants only through the
-- SECURITY DEFINER functions above and below. It has no access to any tenant's business rows.
grant select on tenant to mizan_cloner;

-- 2. The sandbox pool -------------------------------------------------------------------------------------------------
alter table tenant drop constraint if exists tenant_pool_state_check;
alter table tenant
    add constraint tenant_pool_state_check check (pool_state in ('WARM', 'CLAIMED', 'RETIRED'));
alter table tenant
    add constraint tenant_pool_state_kind_check check (pool_state is null or kind = 'SANDBOX');
comment on column tenant.pool_state is
    'Sandbox pool: WARM = cloned and waiting for a visitor, CLAIMED = handed to a visitor, RETIRED = reset by its '
        'visitor and waiting for the pool worker to delete it (its sessions are already dead), null = not pooled.';
create index tenant_pool_idx on tenant (pool_state, created_at) where kind = 'SANDBOX';

-- Clones the seed into a new WARM sandbox in one statement (the pool worker runs in autocommit mode). Only for the
-- pool worker's role.
create or replace function platform_pool_add_sandbox(seed uuid, target uuid, target_name text) returns void
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
begin
    perform platform_clone_tenant(seed, target, target_name);
    update tenant t set pool_state = 'WARM', last_active_at = now() where t.id = target;
end
$fn$;
revoke execute on function platform_pool_add_sandbox(uuid, uuid, text) from public;
grant execute on function platform_pool_add_sandbox(uuid, uuid, text) to mizan_cloner;

-- Hands one WARM sandbox to a visitor: flips it to CLAIMED and stamps it active. SKIP LOCKED, so concurrent logins
-- never wait for each other or claim the same sandbox. Only sandboxes in which the persona can sign in qualify.
-- Returns null when the pool is empty (the caller waits for the pool worker or answers 503 demo_warming_up).
create or replace function platform_claim_sandbox(persona text) returns uuid
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
declare
    claimed uuid;
begin
    if persona is null or btrim(persona) = '' then
        raise exception 'platform_claim_sandbox: persona is required' using errcode = '22004';
    end if;
    select t.id into claimed
    from tenant t
    where t.kind = 'SANDBOX'
      and t.pool_state = 'WARM'
      and exists (select 1
                  from app_user u
                  where u.tenant_id = t.id and u.persona_key = persona and u.active and u.app = 'backoffice')
    order by t.created_at, t.id
    limit 1 for update of t skip locked;
    if claimed is null then
        return null;
    end if;
    update tenant t set pool_state = 'CLAIMED', last_active_at = now() where t.id = claimed;
    return claimed;
end
$fn$;
revoke execute on function platform_claim_sandbox(text) from public;
grant execute on function platform_claim_sandbox(text) to mizan_app;

-- A new instance's first pool pass retires every WARM sandbox it finds (they were cloned before it started and may
-- predate a rebuilt seed); the pool worker then deletes them and clones fresh ones. Rows a login is claiming right now
-- are skipped (SKIP LOCKED) and are CLAIMED once that login commits, so a visitor never loses the sandbox they just
-- got. Only for the pool worker's role.
create or replace function platform_pool_retire_warm() returns setof uuid
    language sql
    security definer
    set search_path = public, pg_temp
as
$fn$
update tenant t
set pool_state = 'RETIRED'
where t.pool_state = 'WARM'
  and t.id in (select s.id
               from tenant s
               where s.kind = 'SANDBOX' and s.pool_state = 'WARM'
               for update skip locked)
returning t.id;
$fn$;
revoke execute on function platform_pool_retire_warm() from public;
grant execute on function platform_pool_retire_warm() to mizan_cloner;

-- A visitor resets their demo: their sandbox becomes RETIRED (sessions end, see platform_touch_tenant below) and the
-- pool worker deletes it. Only the sandbox bound to the calling transaction (app.tenant_id) can retire itself, so a
-- request cannot retire somebody else's sandbox. Returns false for a tenant that is no sandbox or already retired.
create or replace function platform_retire_sandbox(target uuid) returns boolean
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
begin
    if target is null or target is distinct from nullif(current_setting('app.tenant_id', true), '')::uuid then
        raise exception 'platform_retire_sandbox: only the tenant bound to the transaction can be retired'
            using errcode = '42501';
    end if;
    update tenant t set pool_state = 'RETIRED'
    where t.id = target and t.kind = 'SANDBOX' and t.pool_state is distinct from 'RETIRED';
    return found;
end
$fn$;
revoke execute on function platform_retire_sandbox(uuid) from public;
grant execute on function platform_retire_sandbox(uuid) to mizan_app;

-- V3's activity stamp, now also "gone" for a RETIRED sandbox: a reset ends the old sandbox's sessions at once, before
-- the pool worker has deleted it.
create or replace function platform_touch_tenant(target uuid) returns boolean
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
begin
    update tenant set last_active_at = now() where id = target and pool_state is distinct from 'RETIRED';
    return found;
end;
$fn$;
revoke execute on function platform_touch_tenant(uuid) from public;
grant execute on function platform_touch_tenant(uuid) to mizan_app;

-- 3. Webhooks ---------------------------------------------------------------------------------------------------------
-- The tenant of a connector, or null. Reveals nothing but the tenant id, which the endpoint binds before it verifies
-- the delivery's signature with the connector's secret (read through row-level security in that tenant).
create or replace function platform_connector_tenant(target uuid) returns uuid
    language sql
    stable
    security definer
    set search_path = public, pg_temp
as
$fn$
select c.tenant_id from connector c where c.id = target
$fn$;
revoke execute on function platform_connector_tenant(uuid) from public;
grant execute on function platform_connector_tenant(uuid) to mizan_app;

-- 4. Idempotency keys -------------------------------------------------------------------------------------------------
-- Deletes the stored responses of every tenant older than older_than (at least an hour; the API keeps them 24 hours).
create or replace function platform_purge_idempotency_keys(older_than interval) returns integer
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
declare
    purged integer;
begin
    if older_than is null or older_than < interval '1 hour' then
        raise exception 'platform_purge_idempotency_keys: keep keys at least an hour (got %)', older_than
            using errcode = '22023';
    end if;
    delete from idempotency_key k where k.created_at < now() - older_than;
    get diagnostics purged = row_count;
    return purged;
end
$fn$;
revoke execute on function platform_purge_idempotency_keys(interval) from public;
grant execute on function platform_purge_idempotency_keys(interval) to mizan_app;

-- 5. Blob garbage collection ------------------------------------------------------------------------------------------
-- document_blob is shared by content hash across tenants, so deleting a sandbox leaves behind the blobs only its own
-- documents used. V4's platform_put_blob, re-declared: storing content that is already there refreshes the blob's
-- created_at (read it as "last stored"), so the purge below, which only removes blobs older than a grace period, never
-- removes a blob an upload is about to reference; and when the purge removed it between the two statements, the loop
-- stores it again. The document insert that follows locks the blob row (foreign key), so a purge running meanwhile
-- re-checks created_at and skips it.
create or replace function platform_put_blob(sha bytea, bytes bytea) returns boolean
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
begin
    if sha is null or bytes is null then
        raise exception 'platform_put_blob: sha and bytes are required' using errcode = '22004';
    end if;
    if nullif(current_setting('app.tenant_id', true), '') is null then
        raise exception 'platform_put_blob: no tenant is bound to this transaction' using errcode = '42501';
    end if;
    if length(bytes) > 26214400 then
        raise exception 'platform_put_blob: content exceeds 25 MB' using errcode = '22023';
    end if;
    if sha256(bytes) <> sha then
        raise exception 'platform_put_blob: the digest does not match the content' using errcode = '22023';
    end if;
    loop
        insert into document_blob (sha256, bytes, size_bytes) values (sha, bytes, length(bytes)) on conflict do nothing;
        if found then
            return true;
        end if;
        update document_blob b set created_at = now() where b.sha256 = sha;
        if found then
            return false;
        end if;
    end loop;
end
$fn$;
revoke execute on function platform_put_blob(bytea, bytea) from public;
grant execute on function platform_put_blob(bytea, bytea) to mizan_app;

-- Deletes the blobs no document of any tenant references any more, if last stored before the grace period (at least
-- ten minutes: an upload stores its blob and then its document in one transaction). Run by the sandbox purge as the
-- pool worker's role, after it deleted sandboxes.
create or replace function platform_purge_orphan_blobs(older_than interval) returns integer
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
declare
    purged integer;
begin
    if older_than is null or older_than < interval '10 minutes' then
        raise exception 'platform_purge_orphan_blobs: the grace period must be at least ten minutes (got %)', older_than
            using errcode = '22023';
    end if;
    delete from document_blob b
    where b.created_at < now() - older_than
      and not exists (select 1 from document d where d.sha256 = b.sha256);
    get diagnostics purged = row_count;
    return purged;
end
$fn$;
revoke execute on function platform_purge_orphan_blobs(interval) from public;
grant execute on function platform_purge_orphan_blobs(interval) to mizan_cloner;
