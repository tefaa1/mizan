-- V140: treasury (docs/spec/r2c.md 2.10, 3.1). One table: forecast_run, an immutable snapshot once COMPLETED.

create schema treasury;
grant usage on schema treasury to mizan_app;
alter default privileges in schema treasury grant select, insert, update, delete on tables to mizan_app;

create table treasury.forecast_run (
    id              uuid        primary key,
    tenant_id       uuid        not null references tenant (id) on delete cascade,
    entity_id       uuid        not null references legal_entity (id),
    kind            text        not null check (kind in ('SNAPSHOT', 'BACKTEST')),
    as_of           date        not null,
    horizon_weeks   int         not null default 13 check (horizon_weeks = 13),
    currency        char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    seed            bigint      not null,
    simulations     int         not null check (simulations between 100 and 10000),
    state           text        not null default 'QUEUED' check (state in ('QUEUED', 'RUNNING', 'COMPLETED', 'FAILED')),
    requested_at    timestamptz not null,
    completed_at    timestamptz null,
    failure         text        null,
    inputs          jsonb       null,
    weeks           jsonb       null,
    items           jsonb       null,
    accuracy        jsonb       null,
    snapshot_sha256 text        null check (snapshot_sha256 ~ '^[0-9a-f]{64}$'),
    version         int         not null default 0
);
create unique index forecast_run_snapshot_key on treasury.forecast_run (tenant_id, entity_id, as_of)
    where kind = 'SNAPSHOT';
create unique index forecast_run_backtest_key on treasury.forecast_run (tenant_id, entity_id, as_of)
    where kind = 'BACKTEST';
comment on table treasury.forecast_run is 'R2c: 13-week cash forecast snapshots and backtests.';
select platform_enable_rls('treasury.forecast_run');
select platform_enable_entity_rls('treasury.forecast_run');

-- Week 1 = as_of .. the next Saturday (as_of itself when a Saturday); weeks 2..13 Sunday..Saturday.
create function treasury.fn_forecast_weeks(p_as_of date)
    returns table
            (
                week       int,
                start_date date,
                end_date   date
            )
    language sql
    immutable
as
$fn$
with first as (select p_as_of + ((6 - extract(dow from p_as_of)::int + 7) % 7) as sat1)
select 1, p_as_of, f.sat1
from first f
union all
select g, f.sat1 + 1 + (g - 2) * 7, f.sat1 + (g - 1) * 7
from first f
         cross join generate_series(2, 13) g
$fn$;

create function treasury.fn_forecast_run_validate() returns trigger
    language plpgsql
    security invoker
    set search_path = treasury, public, pg_temp
as
$fn$
declare
    w record;
    e jsonb;
    i int := 0;
begin
    if new.weeks is null or jsonb_typeof(new.weeks) <> 'array' or jsonb_array_length(new.weeks) <> 13 then
        raise exception 'forecast run % needs 13 weeks', new.id
            using errcode = 'MZ031', detail = json_build_object('runId', new.id, 'rule', 'week_count')::text;
    end if;
    for w in select * from treasury.fn_forecast_weeks(new.as_of)
        loop
            e := new.weeks -> i;
            i := i + 1;
            if (e ->> 'week')::int is distinct from w.week or (e ->> 'startDate')::date is distinct from w.start_date
                or (e ->> 'endDate')::date is distinct from w.end_date then
                raise exception 'forecast run % weeks are not contiguous', new.id
                    using errcode = 'MZ031', detail = json_build_object('runId', new.id, 'rule', 'week_contiguity')::text;
            end if;
            if exists (select 1
                       from jsonb_each(e) b
                       where jsonb_typeof(b.value) = 'object'
                         and b.value ? 'p50Minor'
                         and not ((b.value ->> 'p10Minor')::bigint <= (b.value ->> 'p50Minor')::bigint
                           and (b.value ->> 'p50Minor')::bigint <= (b.value ->> 'p90Minor')::bigint)) then
                raise exception 'forecast run % bands are out of order', new.id
                    using errcode = 'MZ031', detail = json_build_object('runId', new.id, 'rule', 'band_order')::text;
            end if;
        end loop;
    return new;
end
$fn$;
create trigger forecast_run_validate
    before update on treasury.forecast_run
    for each row
    when (new.state = 'COMPLETED' and old.state <> 'COMPLETED')
execute function treasury.fn_forecast_run_validate();

create function treasury.fn_forecast_run_immutable() returns trigger
    language plpgsql
    security invoker
    set search_path = treasury, public, pg_temp
as
$fn$
begin
    if tg_op = 'DELETE' and pg_trigger_depth() > 1 then
        return old; -- the cascade of a deleted sandbox tenant
    end if;
    if old.state = 'COMPLETED' and (tg_op = 'DELETE'
        or (to_jsonb(new) - array ['accuracy', 'version']) is distinct from (to_jsonb(old) - array ['accuracy', 'version'])) then
        raise exception 'forecast run % is immutable', old.id
            using errcode = 'MZ008', detail = json_build_object('table', 'treasury.forecast_run', 'id', old.id,
                                                                'rule', 'immutable')::text;
    end if;
    if tg_op = 'UPDATE' and new.state is distinct from old.state and not (
        (old.state = 'QUEUED' and new.state in ('RUNNING', 'FAILED'))
            or (old.state = 'RUNNING' and new.state in ('COMPLETED', 'FAILED'))
            or (old.state = 'FAILED' and new.state = 'QUEUED')) then
        raise exception 'forecast run % cannot move from % to %', old.id, old.state, new.state
            using errcode = 'MZ008', detail = json_build_object('table', 'treasury.forecast_run', 'id', old.id,
                                                                'rule', 'state_transition')::text;
    end if;
    if tg_op = 'DELETE' then
        return old;
    end if;
    return new;
end
$fn$;
create trigger forecast_run_immutable
    before update or delete on treasury.forecast_run
    for each row
execute function treasury.fn_forecast_run_immutable();

create view treasury.v_forecast_run with (security_invoker = true) as
select r.tenant_id,
       r.entity_id,
       r.id,
       r.kind,
       r.as_of,
       r.horizon_weeks,
       r.currency,
       r.state,
       r.requested_at,
       r.completed_at,
       (select sum((w -> 'inflows' ->> 'p50Minor')::bigint) from jsonb_array_elements(r.weeks) w)::bigint
                                                                                    as inflow_p50_total_minor,
       (select sum((w ->> 'outflowsMinor')::bigint) from jsonb_array_elements(r.weeks) w)::bigint
                                                                                    as outflow_total_minor,
       (r.weeks -> 12 -> 'closing' ->> 'p50Minor')::bigint                          as closing_p50_week13_minor,
       (r.inputs ->> 'overdueMinor')::bigint                                        as overdue_minor,
       (r.accuracy ->> 'wapeBp')::int                                               as wape_bp,
       (r.accuracy ->> 'weeksScored')::int                                          as weeks_scored
from treasury.forecast_run r;

-- Closed items of the cash pipeline with their business-day lag. CONTRACT STUB for the provider of SHIPMENT items
-- without a party (commerce.v_shipment) and the REMIT/PAYOUT provider code: the TRE lane completes the body.
create view treasury.v_lag_sample with (security_invoker = true) as
select o.tenant_id,
       o.entity_id,
       o.party_id                                                                       as provider_party_id,
       case o.key_prefix
           when 'SHIPMENT' then 'DELIVERY_TO_STATEMENT'
           when 'REMIT' then 'STATEMENT_TO_BANK'
           else 'PAYOUT_TO_BANK' end                                                    as hop,
       o.item_key,
       o.opened_on,
       o.closed_on,
       platform_business_days_between(platform_entity_calendar(o.entity_id), o.opened_on, o.closed_on) as lag_bd,
       abs(o.original_minor)::bigint                                                    as amount_minor
from ledger.v_open_item o
where o.key_prefix in ('SHIPMENT', 'REMIT', 'PAYOUT')
  and o.closed_on is not null;

create function public.clone_treasury_forecast_run(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    -- forecast_run has a column named seed: the parameter is qualified below, and the insert list is a column list.
    -- The documents name providers, money accounts and open items by id, so their ids are remapped like the rows; the
    -- hash stays the one the seed's run was completed with.
    insert into treasury.forecast_run (id, tenant_id, entity_id, kind, as_of, horizon_weeks, currency, seed,
                                       simulations, state, requested_at, completed_at, failure, inputs, weeks, items,
                                       accuracy, snapshot_sha256, version)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), r.kind, r.as_of, r.horizon_weeks,
           r.currency, r.seed, r.simulations, r.state, r.requested_at, r.completed_at, r.failure,
           ledger_clone_remap_json(r.inputs, target), ledger_clone_remap_json(r.weeks, target),
           ledger_clone_remap_json(r.items, target), ledger_clone_remap_json(r.accuracy, target), r.snapshot_sha256, r.version
    from treasury.forecast_run r
    where r.tenant_id = clone_treasury_forecast_run.seed;
end
$fn$;
revoke execute on function public.clone_treasury_forecast_run(uuid, uuid) from public;
insert into tenant_clone_step (ordinal, module, clone_fn) values (14000, 'treasury', 'clone_treasury_forecast_run');

-- Views are read-only for the application (schema default privileges would grant writes on new views).
do $views$
declare
    v text;
begin
    for v in select format('%I.%I', schemaname, viewname) from pg_views where schemaname = 'treasury'
        loop
            execute format('revoke insert, update, delete, truncate on %s from mizan_app', v);
        end loop;
end
$views$;
