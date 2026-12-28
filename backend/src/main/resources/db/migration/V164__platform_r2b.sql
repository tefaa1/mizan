-- V164: platform additions of R2b (docs/spec/r2b.md 2.4, 11.10): audit hash chain, demo scenarios, entity mode lock,
-- daily-flash subscriptions. Function bodies here are the contract; the PLAT lane may tune them.

-- 1. Demo scenarios ---------------------------------------------------------------------------------------------
alter table tenant add column scenario text not null default 'going-live'
    constraint tenant_scenario_check check (scenario ~ '^[a-z][a-z0-9-]{2,30}$');

-- A clone inherits the seed's scenario (platform_clone_tenant inserts the tenant row with seed_tenant_id).
create function platform_tenant_scenario_inherit() returns trigger
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    if new.seed_tenant_id is not null then
        new.scenario := coalesce((select s.scenario from tenant s where s.id = new.seed_tenant_id), new.scenario);
    end if;
    return new;
end
$fn$;
revoke execute on function platform_tenant_scenario_inherit() from public;
create trigger tenant_scenario_inherit
    before insert on tenant
    for each row
execute function platform_tenant_scenario_inherit();

-- The seed builder freezes a built sandbox as the SEED tenant of a scenario (owner only).
create function platform_promote_to_seed(target uuid, scenario text) returns void
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
begin
    update tenant t
    set kind           = 'SEED',
        scenario       = platform_promote_to_seed.scenario,
        pool_state     = null,
        seed_tenant_id = null
    where t.id = target;
    if not found then
        raise exception 'tenant % does not exist', target using errcode = 'P0002';
    end if;
end
$fn$;
revoke execute on function platform_promote_to_seed(uuid, text) from public;
grant execute on function platform_promote_to_seed(uuid, text) to mizan_cloner;

-- 2. Entity mode lock --------------------------------------------------------------------------------------------
create function platform_legal_entity_mode_guard() returns trigger
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    if new.mode is distinct from old.mode and old.go_live_state not in ('NOT_STARTED', 'IMPORTED') then
        raise exception 'entity % mode is locked after go-live', old.id
            using errcode = 'MZ008', detail = json_build_object('table', 'legal_entity', 'id', old.id,
                                                                'rule', 'mode_locked_after_go_live')::text;
    end if;
    return new;
end
$fn$;
revoke execute on function platform_legal_entity_mode_guard() from public;
create trigger legal_entity_mode_guard
    before update of mode on legal_entity
    for each row
execute function platform_legal_entity_mode_guard();

-- 3. Audit hash chain (PRODUCT 8.3) ------------------------------------------------------------------------------
grant update (chain_seq, prev_hash, hash) on audit_event to mizan_app;
create unique index audit_event_chain_seq_key on audit_event (tenant_id, chain_seq) where chain_seq is not null;
create index audit_event_unchained_idx on audit_event (tenant_id, id) where chain_seq is null;

create function platform_audit_canonical(e audit_event) returns text
    language sql
    stable
    security invoker
as
$fn$
select concat_ws(E'\x1f', e.chain_seq::text, to_char(e.at at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                 e.actor_kind, coalesce(e.actor_role, ''), e.action, coalesce(e.subject_type, ''),
                 case
                     when e.subject_id ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' then ''
                     else coalesce(e.subject_id, '') end,
                 coalesce(e.summary, ''), coalesce(e.data::text, 'null'))
$fn$;
grant execute on function platform_audit_canonical(audit_event) to mizan_app;

create function platform_audit_event_chain_guard() returns trigger
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
declare
    prev bytea;
    rule text;
begin
    if (to_jsonb(new) - array ['chain_seq', 'prev_hash', 'hash'])
        is distinct from (to_jsonb(old) - array ['chain_seq', 'prev_hash', 'hash']) then
        rule := 'audit_append_only';
    elsif old.chain_seq is not null then
        rule := 'chain_set_once';
    elsif new.chain_seq is null or new.prev_hash is null or new.hash is null then
        rule := 'chain_incomplete';
    else
        if new.chain_seq = 1 then
            prev := '\x0000000000000000000000000000000000000000000000000000000000000000'::bytea;
        else
            select a.hash into prev
            from audit_event a
            where a.tenant_id = new.tenant_id
              and a.chain_seq = new.chain_seq - 1;
        end if;
        if prev is null or new.prev_hash <> prev then
            rule := 'chain_link';
        elsif new.hash <> sha256(new.prev_hash || convert_to(platform_audit_canonical(new), 'UTF8')) then
            rule := 'chain_hash';
        end if;
    end if;
    if rule is not null then
        raise exception 'audit event % refused (%)', old.id, rule
            using errcode = 'MZ008', detail = json_build_object('table', 'audit_event', 'id', old.id,
                                                                'rule', rule)::text;
    end if;
    return new;
end
$fn$;
revoke execute on function platform_audit_event_chain_guard() from public;
create trigger platform_audit_event_chain_guard
    before update on audit_event
    for each row
execute function platform_audit_event_chain_guard();

-- Chains up to p_max committed rows of the bound tenant; 0 when another session holds the tenant's chain lock.
create function platform_audit_chain_batch(p_max int) returns int
    language plpgsql
    security invoker
    set search_path = public, pg_temp
as
$fn$
declare
    t    uuid := nullif(current_setting('app.tenant_id', true), '')::uuid;
    seq  bigint;
    prev bytea;
    r    audit_event;
    n    int := 0;
begin
    if t is null then
        raise exception 'no tenant bound' using errcode = '42501';
    end if;
    if not pg_try_advisory_xact_lock(hashtextextended('audit-chain:' || t::text, 0)) then
        return 0;
    end if;
    select a.chain_seq, a.hash into seq, prev
    from audit_event a
    where a.tenant_id = t
      and a.chain_seq is not null
    order by a.chain_seq desc
    limit 1;
    seq := coalesce(seq, 0);
    prev := coalesce(prev, '\x0000000000000000000000000000000000000000000000000000000000000000'::bytea);
    for r in select a.*
             from audit_event a
             where a.tenant_id = t
               and a.chain_seq is null
               and a.created_xid < pg_snapshot_xmin(pg_current_snapshot())
             order by a.id
             limit p_max for update
        loop
            seq := seq + 1;
            r.chain_seq := seq;
            r.prev_hash := prev;
            r.hash := sha256(prev || convert_to(platform_audit_canonical(r), 'UTF8'));
            update audit_event a set chain_seq = r.chain_seq, prev_hash = r.prev_hash, hash = r.hash where a.id = r.id;
            prev := r.hash;
            n := n + 1;
        end loop;
    return n;
end
$fn$;
grant execute on function platform_audit_chain_batch(int) to mizan_app;

create function platform_audit_chain_verify()
    returns table
            (
                chained_count        bigint,
                verified_through_seq bigint,
                first_broken_seq     bigint,
                unchained_count      bigint,
                oldest_unchained_at  timestamptz
            )
    language plpgsql
    stable
    security definer
    set search_path = public, pg_temp
as
$fn$
declare
    t      uuid := nullif(current_setting('app.tenant_id', true), '')::uuid;
    prev   bytea := '\x0000000000000000000000000000000000000000000000000000000000000000'::bytea;
    r      audit_event;
    expect bigint := 1;
    broken bigint;
    good   bigint := 0;
begin
    if t is null then
        raise exception 'no tenant bound' using errcode = '42501';
    end if;
    for r in select a.* from audit_event a where a.tenant_id = t and a.chain_seq is not null order by a.chain_seq
        loop
            if broken is null and (r.chain_seq <> expect or r.prev_hash <> prev
                or r.hash <> sha256(prev || convert_to(platform_audit_canonical(r), 'UTF8'))) then
                broken := r.chain_seq;
            end if;
            if broken is null then
                good := r.chain_seq;
            end if;
            prev := r.hash;
            expect := expect + 1;
        end loop;
    return query
        select (select count(*) from audit_event a where a.tenant_id = t and a.chain_seq is not null),
               good,
               broken,
               (select count(*) from audit_event a where a.tenant_id = t and a.chain_seq is null),
               (select min(a.at) from audit_event a where a.tenant_id = t and a.chain_seq is null);
end
$fn$;
revoke execute on function platform_audit_chain_verify() from public;
grant execute on function platform_audit_chain_verify() to mizan_app;

create function platform_audit_unchained_tenants(p_limit int) returns setof uuid
    language sql
    stable
    security definer
    set search_path = public, pg_temp
as
$fn$
select distinct a.tenant_id from audit_event a where a.chain_seq is null limit p_limit
$fn$;
revoke execute on function platform_audit_unchained_tenants(int) from public;
grant execute on function platform_audit_unchained_tenants(int) to mizan_app;

create or replace function clone_platform_audit_event(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into audit_event (id, tenant_id, entity_id, at, actor_user_id, actor_kind, actor_role, action, subject_type,
                             subject_id, summary, data, correlation_id, chain_seq, prev_hash, hash)
    select remap_id(a.id, target), target, remap_id(a.entity_id, target), a.at, remap_id(a.actor_user_id, target),
           a.actor_kind, a.actor_role, a.action, a.subject_type,
           case
               when a.subject_id = seed::text then target::text
               when a.subject_id ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
                   then remap_id(a.subject_id::uuid, target)::text
               else a.subject_id
               end,
           a.summary, a.data, a.correlation_id, a.chain_seq, a.prev_hash, a.hash
    from audit_event a
    where a.tenant_id = seed;
end
$fn$;

-- 4. Daily flash (recipients live in legal_entity.settings.dailyFlash.recipientUserIds) --------------------------
create function platform_daily_flash_subscriptions()
    returns table
            (
                tenant_id uuid,
                entity_id uuid,
                time_zone text
            )
    language sql
    stable
    security definer
    set search_path = public, pg_temp
as
$fn$
select e.tenant_id, e.id, e.time_zone
from legal_entity e
where jsonb_typeof(e.settings -> 'dailyFlash' -> 'recipientUserIds') = 'array'
  and jsonb_array_length(e.settings -> 'dailyFlash' -> 'recipientUserIds') > 0
$fn$;
revoke execute on function platform_daily_flash_subscriptions() from public;
grant execute on function platform_daily_flash_subscriptions() to mizan_app;

-- 5. Statistics after a clone -------------------------------------------------------------------------------------
-- A clone brings thousands of rows of a tenant the statistics have never seen: until autovacuum reaches the tables
-- (a minute or more), Postgres expects one row everywhere and a close check or an invariant report plans nested loops
-- that run for minutes. The cloner calls this after a clone, as a statement of its own; it takes about two seconds.
create function platform_refresh_clone_statistics() returns void
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
declare
    t record;
begin
    -- in oid order, so two callers wait for each other instead of deadlocking
    for t in select c.oid::regclass as name
             from pg_class c
                      join pg_attribute a on a.attrelid = c.oid and a.attname = 'tenant_id' and not a.attisdropped
             where c.relkind = 'r'
               and c.relpersistence = 'p'
               and (c.reltuples >= 200 or c.reltuples < 0)
             order by c.oid
        loop
            execute format('analyze %s', t.name);
        end loop;
end
$fn$;
revoke execute on function platform_refresh_clone_statistics() from public;
grant execute on function platform_refresh_clone_statistics() to mizan_cloner;
