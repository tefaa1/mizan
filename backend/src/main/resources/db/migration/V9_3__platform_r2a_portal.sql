-- =====================================================================================================================
-- V9_3: portal isolation for R2 (docs/spec/r2a.md 2.3, r2-integration 4.3). Runs before every module migration.
--   1. the four columns the fence reads: approval_request.party_id, approval_decision.party_id, document.party_id,
--      idempotency_key.user_id (and their clone steps);
--   2. registry columns mode (FENCE | REFERENCE) and include_team;
--   3. platform_portal_party_ids(include_team): the session's party plus, for a line manager, the direct reports;
--   4. platform_enable_portal_fence(tbl, party_column, user_column, include_team default false) (replaces V8's
--      three-argument function; the three-argument call form keeps working through the default),
--      platform_enable_portal_reference(tbl);
--   5. deny by default: RESTRICTIVE policy portal_deny on every tenant table that is not registered, and
--      platform_enable_rls adds it to every later table;
--   6. registration of the platform tables the portal endpoints need.
-- =====================================================================================================================

-- 1. Columns ------------------------------------------------------------------------------------------------------------
alter table approval_request add column party_id uuid null references party (id);
alter table approval_decision add column party_id uuid null references party (id);
alter table document add column party_id uuid null references party (id);
alter table idempotency_key add column user_id uuid null;
create index approval_request_party_idx on approval_request (tenant_id, party_id) where party_id is not null;
create index document_party_idx on document (tenant_id, party_id) where party_id is not null;
comment on column approval_request.party_id is 'The subject''s party (employee of a claim or advance, vendor of a bill or bank account); portal fence.';
comment on column approval_decision.party_id is 'Copied from the request on insert (portal fence).';
comment on column document.party_id is 'The party a document belongs to (receipts, supplier invoices, bank letters, remittance advices); portal fence.';
comment on column idempotency_key.user_id is 'The portal user of a portal request (scope METHOD route user:{userId}); portal fence.';

-- approval_decision.party_id follows its request (runs as the caller: a decider who cannot see the request gets null and
-- the R1 guard refuses the decision anyway).
create or replace function platform_approval_decision_party_sync() returns trigger
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    select r.party_id into new.party_id from approval_request r where r.id = new.request_id;
    return new;
end
$fn$;
create trigger approval_decision_party_sync
    before insert on approval_decision
    for each row
execute function platform_approval_decision_party_sync();

-- 2. Registry -----------------------------------------------------------------------------------------------------------
alter table platform_portal_table
    add column mode         text    not null default 'FENCE' check (mode in ('FENCE', 'REFERENCE')),
    add column include_team boolean not null default false;
alter table platform_portal_table drop constraint platform_portal_table_column_check;
alter table platform_portal_table add constraint platform_portal_table_column_check
    check (mode = 'REFERENCE' or party_column is not null or user_column is not null);

-- 3. Party ids of the session -------------------------------------------------------------------------------------------
-- SECURITY DEFINER because party itself is fenced (a policy that reads its own table through RLS recurses). Only rows of
-- app.tenant_id; '{}' when the portal party setting is missing or malformed.
create or replace function platform_portal_party_ids(p_include_team boolean) returns uuid[]
    language plpgsql
    stable
    security definer
    set search_path = public, pg_temp
as
$fn$
declare
    uuid_re constant text := '^[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}$';
    me               uuid := platform_portal_party_id();
    usr              uuid := platform_portal_user_id();
    raw_tenant       text := btrim(coalesce(current_setting('app.tenant_id', true), ''));
    team             uuid[];
begin
    if me is null then
        return '{}'::uuid[];
    end if;
    if not coalesce(p_include_team, false) or usr is null or raw_tenant !~ uuid_re then
        return array [me];
    end if;
    select coalesce(array_agg(p.id), '{}'::uuid[]) into team
    from party p
    where p.tenant_id = raw_tenant::uuid
      and p.kind = 'EMPLOYEE'
      and p.manager_user_id = usr
      and p.id <> me;
    return array [me] || team;
end
$fn$;
revoke execute on function platform_portal_party_ids(boolean) from public;
grant execute on function platform_portal_party_ids(boolean) to mizan_app;

-- 4. Fence and reference ------------------------------------------------------------------------------------------------
drop function platform_enable_portal_fence(regclass, text, text);

create or replace function platform_enable_portal_fence(tbl regclass, party_column text, user_column text,
                                                        include_team boolean default false,
                                                        open_to_unset boolean default false)
    returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
declare
    party_col  text := nullif(btrim(coalesce(party_column, '')), '');
    user_col   text := nullif(btrim(coalesce(user_column, '')), '');
    team       boolean := coalesce(include_team, false);
    -- open_to_unset: a session without a principal kind passes like staff (platform tables R1 reads before the
    -- principal is known, such as app_user during session lookup); portal sessions are fenced either way.
    unset_ok   boolean := coalesce(open_to_unset, false);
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
    foreach col in array array_remove(array [party_col, user_col], null)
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
        matches := matches || format('%I = any ((select platform_portal_party_ids(%L))::uuid[])', party_col, team);
    end if;
    if user_col is not null then
        matches := matches || format('%I = (select platform_portal_user_id())', user_col);
    end if;
    predicate := format('(select platform_principal_kind()) in (%L, %L%s)'
                            || ' or ((select platform_principal_kind()) = %L and (%s))',
                        'staff', 'system', case when unset_ok then ', ''''' else '' end, 'portal',
                        array_to_string(matches, ' or '));

    if exists (select 1 from pg_policy p where p.polrelid = tbl and p.polname = 'portal_fence') then
        execute format('drop policy portal_fence on %s', tbl);
    end if;
    if exists (select 1 from pg_policy p where p.polrelid = tbl and p.polname = 'portal_deny') then
        execute format('drop policy portal_deny on %s', tbl);
    end if;
    execute format('create policy portal_fence on %s as restrictive using (%s) with check (%s)',
                   tbl, predicate, predicate);

    select n.nspname, c.relname into rel_schema, rel_name
    from pg_class c
    join pg_namespace n on n.oid = c.relnamespace
    where c.oid = tbl;
    insert into platform_portal_table (schema_name, table_name, party_column, user_column, mode, include_team)
    values (rel_schema, rel_name, party_col, user_col, 'FENCE', team)
    on conflict (schema_name, table_name) do update
        set party_column  = excluded.party_column,
            user_column   = excluded.user_column,
            mode          = 'FENCE',
            include_team  = excluded.include_team,
            registered_at = now();
end
$fn$;
revoke execute on function platform_enable_portal_fence(regclass, text, text, boolean, boolean) from public;

-- A reference table: a portal session may read every row its tenant and entity policies allow, and write none.
create or replace function platform_enable_portal_reference(tbl regclass) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
declare
    rel_schema text;
    rel_name   text;
    refuse     constant text := '(select platform_principal_kind()) <> ''portal''';
    pol        text;
begin
    if tbl is null then
        raise exception 'platform_enable_portal_reference: the table is required' using errcode = '22004';
    end if;
    if not exists (select 1 from pg_policy p where p.polrelid = tbl and p.polname = 'tenant_isolation') then
        raise exception 'platform_enable_portal_reference: call platform_enable_rls(%) first', tbl
            using errcode = '55000';
    end if;
    foreach pol in array array ['portal_deny', 'portal_fence', 'portal_ref_insert', 'portal_ref_update',
        'portal_ref_delete']
        loop
            if exists (select 1 from pg_policy p where p.polrelid = tbl and p.polname = pol) then
                execute format('drop policy %I on %s', pol, tbl);
            end if;
        end loop;
    execute format('create policy portal_ref_insert on %s as restrictive for insert with check (%s)', tbl, refuse);
    execute format('create policy portal_ref_update on %s as restrictive for update using (%s) with check (%s)',
                   tbl, refuse, refuse);
    execute format('create policy portal_ref_delete on %s as restrictive for delete using (%s)', tbl, refuse);

    select n.nspname, c.relname into rel_schema, rel_name
    from pg_class c
    join pg_namespace n on n.oid = c.relnamespace
    where c.oid = tbl;
    insert into platform_portal_table (schema_name, table_name, party_column, user_column, mode, include_team)
    values (rel_schema, rel_name, null, null, 'REFERENCE', false)
    on conflict (schema_name, table_name) do update
        set party_column  = null,
            user_column   = null,
            mode          = 'REFERENCE',
            include_team  = false,
            registered_at = now();
end
$fn$;
revoke execute on function platform_enable_portal_reference(regclass) from public;

-- 5. Deny by default ----------------------------------------------------------------------------------------------------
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
    -- portal principals see nothing until the table is registered (platform_enable_portal_fence / _reference)
    if not exists (select 1
                   from platform_portal_table t
                            join pg_class c on c.relname = t.table_name
                            join pg_namespace n on n.oid = c.relnamespace and n.nspname = t.schema_name
                   where c.oid = tbl)
        and not exists (select 1 from pg_policy p where p.polrelid = tbl and p.polname = 'portal_deny') then
        execute format('create policy portal_deny on %s as restrictive using (%s) with check (%s)', tbl,
                       '(select platform_principal_kind()) <> ''portal''',
                       '(select platform_principal_kind()) <> ''portal''');
    end if;
end
$fn$;
revoke execute on function platform_enable_rls(regclass) from public;

do
$do$
declare
    rel regclass;
begin
    for rel in select p.polrelid::regclass
               from pg_policy p
               where p.polname = 'tenant_isolation'
                 and not exists (select 1 from pg_policy d where d.polrelid = p.polrelid and d.polname = 'portal_deny')
        loop
            execute format('create policy portal_deny on %s as restrictive using (%s) with check (%s)', rel,
                           '(select platform_principal_kind()) <> ''portal''',
                           '(select platform_principal_kind()) <> ''portal''');
        end loop;
end
$do$;

-- 6. Platform tables the portal reads -----------------------------------------------------------------------------------
-- open_to_unset = true: R1 reads these before a principal kind is set (session lookup, idempotency, audit).
select platform_enable_portal_fence('party', 'id', 'user_id', true, true);
select platform_enable_portal_fence('app_user', null, 'id', false, true);
select platform_enable_portal_fence('document', 'party_id', 'created_by', true, true);
select platform_enable_portal_fence('idempotency_key', null, 'user_id', false, true);
select platform_enable_portal_fence('audit_event', null, 'actor_user_id', false, true);
select platform_enable_portal_fence('approval_request', 'party_id', null, true, true);
select platform_enable_portal_fence('approval_decision', 'party_id', 'decided_by', true, true);
select platform_enable_portal_reference('legal_entity');
select platform_enable_portal_reference('business_calendar');
select platform_enable_portal_reference('approval_policy');

-- Clone steps of the tables that gained a column (same ordinals, R1's functions replaced).
create or replace function clone_platform_approval_request(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into approval_request (id, tenant_id, entity_id, subject_type, subject_id, maker_id, amount_minor, currency,
                                  policy_id, policy_version, required_levels, current_level, state, summary, payload,
                                  decided_at, version, created_at, party_id, category)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), r.subject_type,
           remap_id(r.subject_id, target), remap_id(r.maker_id, target), r.amount_minor, r.currency,
           remap_id(r.policy_id, target), r.policy_version, r.required_levels, r.current_level, r.state, r.summary,
           r.payload, r.decided_at, r.version, r.created_at, remap_id(r.party_id, target), r.category
    from approval_request r
    where r.tenant_id = seed;
end
$fn$;

create or replace function clone_platform_approval_decision(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into approval_decision (id, tenant_id, entity_id, request_id, level, decided_by, decision, reason, threshold,
                                   decided_at, created_at, party_id, evidence)
    select remap_id(d.id, target), target, remap_id(d.entity_id, target), remap_id(d.request_id, target), d.level,
           remap_id(d.decided_by, target),
           d.decision, d.reason, d.threshold, d.decided_at, d.created_at, remap_id(d.party_id, target), d.evidence
    from approval_decision d
    where d.tenant_id = seed;
end
$fn$;

create or replace function clone_platform_document(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into document (id, tenant_id, entity_id, kind, subject_type, subject_id, subject_key, file_name,
                          content_type, size_bytes, sha256, metadata, created_by, created_at, party_id)
    select remap_id(d.id, target), target, remap_id(d.entity_id, target), d.kind, d.subject_type,
           remap_id(d.subject_id, target), d.subject_key, d.file_name, d.content_type, d.size_bytes, d.sha256,
           d.metadata, remap_id(d.created_by, target), d.created_at, remap_id(d.party_id, target)
    from document d
    where d.tenant_id = seed;
end
$fn$;

-- 7. Approval read contract (r2a 3; created here, not in V160_3, because module migrations that run before V160_3 read
-- it: banking.v_cash_count, payables' release guard). category and evidence move here with it.
alter table approval_request add column category text null;
alter table approval_decision add column evidence jsonb null check (evidence is null or jsonb_typeof(evidence) = 'object');

create view public.v_approval_request with (security_invoker = true) as
select r.tenant_id,
       r.entity_id,
       r.id,
       r.subject_type,
       r.subject_id,
       r.maker_id,
       r.state,
       r.current_level,
       r.required_levels,
       r.amount_minor,
       r.currency,
       r.party_id,
       r.category,
       r.payload,
       r.created_at,
       r.decided_at
from approval_request r;
comment on view public.v_approval_request is 'R2a: approval requests for module SQL (modules never read platform base tables).';

create view public.v_approval_decision with (security_invoker = true) as
select d.tenant_id,
       d.entity_id,
       d.request_id,
       d.level,
       d.decided_by,
       d.decision,
       d.decided_at,
       d.evidence
from approval_decision d;
comment on view public.v_approval_decision is 'R2a: approval decisions for module SQL (payment-run release guard).';

revoke insert, update, delete, truncate on public.v_approval_request, public.v_approval_decision from mizan_app;
