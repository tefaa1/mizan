-- =====================================================================================================================
-- V1: platform foundation
--   * database roles: mizan_app (the API) and mizan_cloner (sandbox pool worker), default privileges
--   * tenants with their business date, Row Level Security helper, sandbox cloning registry and functions
--   * users and role grants; append-only audit trail; work queue (work_item)
--
-- Runs as the migration owner (compose: mizan_owner = POSTGRES_USER; Testcontainers: the container superuser).
-- The application connects as mizan_app (NOSUPERUSER, NOBYPASSRLS), so every policy below is enforced for it.
-- Every tenant-scoped table of every module follows the same recipe:
--     tenant_id uuid not null references tenant(id) on delete cascade,  -- FKs between business tables: NO ACTION
--     ...
--     select platform_enable_rls('the_table');
-- Entity-owned tables also carry entity_id uuid not null references legal_entity(id) and
--     select platform_enable_entity_rls('the_table');   (V4)
-- and, if the table belongs in a demo sandbox, a clone function registered in tenant_clone_step (see section 4).
-- =====================================================================================================================

-- 0. Preconditions ----------------------------------------------------------------------------------------------------
-- FORCE ROW LEVEL SECURITY applies to table owners too. The SECURITY DEFINER clone/delete functions run as the owner and
-- must read the seed tenant and write the sandbox in one statement, so the owner has to bypass RLS.
do $do$
begin
    if not exists (select 1 from pg_roles where rolname = current_user and (rolsuper or rolbypassrls)) then
        raise exception 'Mizan migrations must run as a superuser or a BYPASSRLS role (current_user = %)', current_user;
    end if;
end
$do$;

-- 1. Database roles ---------------------------------------------------------------------------------------------------
-- Roles are cluster-wide: create mizan_app if missing, otherwise re-assert the attributes RLS depends on and the password
-- from configuration (placeholder app_db_password <- MIZAN_APP_DB_PASSWORD).
do $do$
declare
    -- Dollar-quoted so quotes in the password are harmless. The spaces matter: without them the quote tag and the
    -- placeholder would touch and form "$$", and Flyway would leave the placeholder unreplaced.
    app_password constant text := btrim($pw$ ${app_db_password} $pw$);
begin
    if exists (select 1 from pg_roles where rolname = 'mizan_app') then
        execute format('alter role mizan_app with login nosuperuser nocreatedb nocreaterole nobypassrls password %L',
                       app_password);
    else
        execute format('create role mizan_app with login nosuperuser nocreatedb nocreaterole nobypassrls password %L',
                       app_password);
    end if;
    execute format('grant connect on database %I to mizan_app', current_database());
end
$do$;

-- mizan_cloner: the role of the sandbox-pool worker's own DataSource (SPEC 3.5). Created here without LOGIN and without
-- a password; the platform's pool lane gives it LOGIN, a password from configuration and becomes the only role with
-- EXECUTE on platform_clone_tenant / platform_delete_tenant. Until then mizan_app keeps that EXECUTE right as well.
do $do$
begin
    if not exists (select 1 from pg_roles where rolname = 'mizan_cloner') then
        create role mizan_cloner with nologin nosuperuser nocreatedb nocreaterole nobypassrls;
    end if;
end
$do$;

grant usage on schema public to mizan_app;
grant usage on schema public to mizan_cloner;

-- Everything the owner creates from here on (this migration included) is usable by the app role. Exceptions are
-- revoked explicitly below and in later migrations (tenant_clone_step, UPDATE/DELETE on audit_event, document_blob).
alter default privileges in schema public grant select, insert, update, delete on tables to mizan_app;
alter default privileges in schema public grant usage, select on sequences to mizan_app;

-- 2. Tenants (no RLS: the platform reads them before a tenant is bound, e.g. at login) ---------------------------------
-- as_of_date is the tenant's business date (AppClock.today(), the :today bind parameter of business SQL). It replaces
-- Sanf's time offset: it only moves through platform_advance_business_days (V3), forward, for SANDBOX tenants.
create table tenant (
    id                uuid        primary key,
    name              text        not null,
    kind              text        not null check (kind in ('SEED', 'SANDBOX', 'REAL')),
    as_of_date        date        not null,
    ai_enabled        boolean     not null default false,
    pool_state        text        null check (pool_state in ('WARM', 'CLAIMED')),
    primary_entity_id uuid        null, -- references legal_entity (id), added in V4 where legal_entity is created
    seed_tenant_id    uuid        null references tenant (id) on delete set null,
    created_at        timestamptz not null default now(),
    last_active_at    timestamptz not null default now(),
    settings          jsonb       not null default '{}'::jsonb check (jsonb_typeof(settings) = 'object')
);
create index tenant_kind_last_active_idx on tenant (kind, last_active_at);

comment on table tenant is
    'Tenants. SEED = demo template, SANDBOX = per-visitor clone of a seed, REAL = a customer (R2a).';
comment on column tenant.as_of_date is
    'Business date of the tenant. Read through AppClock.today(); moved only by platform_advance_business_days().';
comment on column tenant.pool_state is
    'Sandbox pool: WARM = cloned and waiting for a visitor, CLAIMED = handed to a visitor, null = not pooled.';
comment on column tenant.settings is 'Free-form tenant settings (JSON object). No business date or clock lives here.';

-- 3. Row Level Security helper -----------------------------------------------------------------------------------------
-- app.tenant_id is set per transaction by the application (set_config(..., true)). When it is unset the policy compares
-- with NULL, so the app role sees and writes nothing. nullif() covers the empty string a placeholder GUC keeps after a
-- transaction-local set_config has been rolled back or committed.
create or replace function platform_enable_rls(tbl regclass) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    execute format('alter table %s enable row level security', tbl);
    execute format('alter table %s force row level security', tbl);
    if exists (select 1 from pg_policy p where p.polrelid = tbl and p.polname = 'tenant_isolation') then
        execute format('drop policy tenant_isolation on %s', tbl);
    end if;
    execute format('create policy tenant_isolation on %s'
                       || ' using (tenant_id = nullif(current_setting(%L, true), %L)::uuid)'
                       || ' with check (tenant_id = nullif(current_setting(%L, true), %L)::uuid)',
                   tbl, 'app.tenant_id', '', 'app.tenant_id', '');
end
$fn$;
revoke execute on function platform_enable_rls(regclass) from public;

-- 4. Sandbox cloning ---------------------------------------------------------------------------------------------------
-- Ids in a sandbox are derived from the seed ids, so foreign keys can be remapped without lookup tables and two clones of
-- the same seed never collide. Java mirror: app.mizan.platform.ids.Ids.remap(old, target).
create or replace function remap_id(old uuid, target uuid) returns uuid
    language sql
    immutable
    strict
    parallel safe
as
$fn$
select md5(old::text || target::text)::uuid
$fn$;

-- One row per clone step, executed in ordinal order. clone_fn names a function (seed uuid, target uuid) returns void
-- that copies one table (or a few tightly coupled tables) from the seed tenant to the target tenant, remapping every id
-- and foreign key with remap_id(). Steps run inside platform_clone_tenant(), i.e. as the owner, which bypasses RLS.
-- Ordinal ranges (docs/spec/platform.md): platform 0-999, then each module 100 x the start of its Flyway range
-- (ledger 1000-1999, postingrules 2000-2499, tax 2500-2999, commerce 3000-3999, intake 4000-4999, settlement 5000-5999,
-- banking 6000-6999, disputes 7000-7999, payables 10000-11999, tax R2 12000-12999, close 13000-13999, treasury
-- 14000-14999, profitability 15000-15999, platform R2 16000-16999, ai 17000-17999). Platform steps run first because
-- module tables reference platform tables (legal_entity, party, app_user, document).
create table tenant_clone_step (
    ordinal  int  primary key check (ordinal >= 0),
    module   text not null,
    clone_fn text not null unique check (clone_fn ~ '^[a-z_][a-z0-9_]*$')
);
comment on table tenant_clone_step is
    'Registry of per-table sandbox clone functions, run in ordinal order by platform_clone_tenant().';

-- Creates a SANDBOX tenant from a SEED tenant. SECURITY DEFINER: it runs as the owner (which bypasses RLS) because it
-- reads one tenant and writes another. Only SEED tenants can be cloned, so a caller cannot use it to copy another
-- visitor's sandbox. The sandbox starts on the seed's business date.
create or replace function platform_clone_tenant(seed uuid, target uuid, target_name text) returns void
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
declare
    source tenant%rowtype;
    step   record;
begin
    if seed is null or target is null or target_name is null or btrim(target_name) = '' then
        raise exception 'platform_clone_tenant: seed, target and target_name are required' using errcode = '22004';
    end if;

    select t.* into source from tenant t where t.id = seed;
    if not found then
        raise exception 'platform_clone_tenant: seed tenant % does not exist', seed using errcode = 'P0002';
    end if;
    if source.kind <> 'SEED' then
        raise exception 'platform_clone_tenant: tenant % is a % tenant, only SEED tenants can be cloned',
            seed, source.kind using errcode = '42501';
    end if;

    -- primary_entity_id is set after the steps: it references legal_entity, which a step copies
    insert into tenant (id, name, kind, as_of_date, ai_enabled, seed_tenant_id, settings)
    values (target, target_name, 'SANDBOX', source.as_of_date, source.ai_enabled, seed, source.settings);

    for step in select s.clone_fn from tenant_clone_step s order by s.ordinal
        loop
            execute format('select %I($1, $2)', step.clone_fn) using seed, target;
        end loop;

    if source.primary_entity_id is not null then
        update tenant t set primary_entity_id = remap_id(source.primary_entity_id, target) where t.id = target;
    end if;
end
$fn$;
revoke execute on function platform_clone_tenant(uuid, uuid, text) from public;
grant execute on function platform_clone_tenant(uuid, uuid, text) to mizan_app, mizan_cloner;

-- Deletes a SANDBOX tenant and, through ON DELETE CASCADE, every row it owns. Missing tenants are ignored (idempotent);
-- SEED and REAL tenants are refused.
create or replace function platform_delete_tenant(target uuid) returns void
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
declare
    target_kind text;
begin
    select t.kind into target_kind from tenant t where t.id = target for update;
    if not found then
        return;
    end if;
    if target_kind <> 'SANDBOX' then
        raise exception 'platform_delete_tenant: tenant % is a % tenant, only SANDBOX tenants can be deleted',
            target, target_kind using errcode = '42501';
    end if;
    delete from tenant t where t.id = target;
end
$fn$;
revoke execute on function platform_delete_tenant(uuid) from public;
grant execute on function platform_delete_tenant(uuid) to mizan_app, mizan_cloner;

-- 5. Users and role grants (tenant-scoped, RLS) -------------------------------------------------------------------------
-- app: which shell a user signs in to. backoffice = the finance team's web app; portal = employees and suppliers (R2a).
create table app_user (
    id           uuid        primary key,
    tenant_id    uuid        not null references tenant (id) on delete cascade,
    persona_key  text        not null,
    display_name text        not null,
    title        text        not null,
    email        text        not null,
    locale       text        not null default 'en',
    app          text        not null check (app in ('backoffice', 'portal')),
    description  text        not null default '',
    active       boolean     not null default true,
    created_at   timestamptz not null default now(),
    unique (tenant_id, persona_key)
);

-- A user's permissions are the union of the permissions of the roles (Java enum app.mizan.platform.security.Role, stored
-- by key, e.g. finance_manager) of their ACTIVE grants valid on the tenant's business date. entity_ids null = every
-- legal entity of the tenant. Nobody grants a role to themselves (also when approving: segregation of duties).
create table role_grant (
    id                  uuid        primary key,
    tenant_id           uuid        not null references tenant (id) on delete cascade,
    user_id             uuid        not null references app_user (id),
    role                text        not null check (role ~ '^[a-z][a-z_]*$'),
    entity_ids          uuid[]      null,
    valid_from          date        not null,
    valid_to            date        null,
    amount_cap_minor    bigint      null check (amount_cap_minor >= 0),
    granted_by          uuid        not null references app_user (id),
    state               text        not null check (state in ('ACTIVE', 'PENDING', 'REVOKED')),
    approval_request_id uuid        null, -- references approval_request (id), added in V4
    created_at          timestamptz not null default now(),
    constraint role_grant_no_self_grant check (granted_by <> user_id),
    constraint role_grant_validity_check check (valid_to is null or valid_to >= valid_from)
);
create index role_grant_user_idx on role_grant (tenant_id, user_id);
create index role_grant_request_idx on role_grant (approval_request_id) where approval_request_id is not null;

select platform_enable_rls('app_user');
select platform_enable_rls('role_grant');

-- 6. Audit trail (tenant-scoped, RLS, append-only for the app role) ----------------------------------------------------
-- subject_type / subject_id: what the event is about (AuditLog.record(action, entityType, entityId, ...): the Java API
-- calls the subject "entity"). entity_id: the legal entity the event belongs to, null for tenant-wide events (V4 adds
-- the foreign key and the entity policy). created_xid, chain_seq, prev_hash, hash: the R2 hash chain; null until then.
create table audit_event (
    id             uuid        primary key,
    tenant_id      uuid        not null references tenant (id) on delete cascade,
    entity_id      uuid        null,
    at             timestamptz not null default now(),
    actor_user_id  uuid        null,
    actor_kind     text        not null check (actor_kind in ('HUMAN', 'RULE', 'AI', 'SYSTEM')),
    actor_role     text        null,
    action         text        not null,
    subject_type   text        not null,
    subject_id     text        not null,
    summary        text        not null,
    data           jsonb       not null default '{}'::jsonb,
    correlation_id uuid        null,
    created_xid    xid8        not null default pg_current_xact_id(),
    chain_seq      bigint      null,
    prev_hash      bytea       null,
    hash           bytea       null
);
create index audit_event_subject_idx on audit_event (tenant_id, subject_type, subject_id);
create index audit_event_at_idx on audit_event (tenant_id, at desc);
create index audit_event_entity_idx on audit_event (tenant_id, entity_id, at desc);

select platform_enable_rls('audit_event');

-- The application may only append. Deleting a tenant still removes its events: cascades run as the table owner.
revoke update, delete on audit_event from mizan_app;

-- 7. Work queue (no RLS: workers claim items of every tenant; never exposed raw, the admin API filters by tenant) -----
-- dedupe_key: JobQueue.enqueueOnce stores "<tenant or 'system'>|<key>"; while an item with the same type and key is
-- READY or RUNNING another one is not created.
create table work_item (
    id           uuid        primary key,
    tenant_id    uuid        null references tenant (id) on delete cascade,
    type         text        not null,
    dedupe_key   text        null,
    payload      jsonb       not null,
    status       text        not null check (status in ('READY', 'RUNNING', 'DONE', 'DEAD')),
    attempts     int         not null default 0 check (attempts >= 0),
    max_attempts int         not null default 8 check (max_attempts > 0),
    run_at       timestamptz not null default now(),
    locked_by    text        null,
    locked_at    timestamptz null,
    last_error   text        null,
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now()
);
create index work_item_ready_idx on work_item (run_at) where status = 'READY';
create index work_item_running_idx on work_item (locked_at) where status = 'RUNNING';
create index work_item_tenant_idx on work_item (tenant_id, created_at desc);
create unique index work_item_dedupe_idx on work_item (type, dedupe_key) where status in ('READY', 'RUNNING');

comment on table work_item is
    'Postgres work queue (FOR UPDATE SKIP LOCKED). READY -> RUNNING -> DONE, or back to READY with backoff, DEAD after max_attempts.';

-- 8. Platform clone steps -------------------------------------------------------------------------------------------
-- V4 defines and registers the remaining platform steps, including role_grant (160) and audit_event (900), whose rows
-- reference tables created there.
-- created_at is copied: it orders the persona list, so a sandbox lists its users exactly like the seed.
create or replace function clone_platform_app_user(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into app_user (id, tenant_id, persona_key, display_name, title, email, locale, app, description, active,
                          created_at)
    select remap_id(u.id, target), target, u.persona_key, u.display_name, u.title, u.email, u.locale, u.app,
           u.description, u.active, u.created_at
    from app_user u
    where u.tenant_id = seed;
end
$fn$;
revoke execute on function clone_platform_app_user(uuid, uuid) from public;

insert into tenant_clone_step (ordinal, module, clone_fn) values (0, 'platform', 'clone_platform_app_user');

-- The clone registry decides which functions run with owner privileges: the app role gets no access to it.
revoke all on tenant_clone_step from mizan_app;
