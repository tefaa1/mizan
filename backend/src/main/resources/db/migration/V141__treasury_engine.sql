-- V141: treasury engine contract (lane TRE, docs/spec/r2c.md 2.10, 3.1, 3.6). Aligns V140's JSON paths with the
-- r2c 3.6 document (weeks use "start"/"end", outflows.totalMinor, inputs.overdue.amountMinor) and completes the
-- provider resolution of v_lag_sample (contract stub of the R2 contracts phase). Column lists are unchanged.

create or replace function treasury.fn_forecast_run_validate() returns trigger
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
            if (e ->> 'week')::int is distinct from w.week or (e ->> 'start')::date is distinct from w.start_date
                or (e ->> 'end')::date is distinct from w.end_date then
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

create or replace view treasury.v_forecast_run with (security_invoker = true) as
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
       (select sum((w -> 'outflows' ->> 'totalMinor')::bigint) from jsonb_array_elements(r.weeks) w)::bigint
                                                                                    as outflow_total_minor,
       (r.weeks -> 12 -> 'closing' ->> 'p50Minor')::bigint                          as closing_p50_week13_minor,
       (r.inputs -> 'overdue' ->> 'amountMinor')::bigint                            as overdue_minor,
       (r.accuracy ->> 'wapeBp')::int                                               as wape_bp,
       (r.accuracy ->> 'weeksScored')::int                                          as weeks_scored
from treasury.forecast_run r;

-- Provider of a closed item: its party, else the shipment's provider (SHIPMENT), else the provider code inside the
-- key (REMIT:{providerCode}:..., PAYOUT:{providerCode}:...).
create or replace view treasury.v_lag_sample with (security_invoker = true) as
select o.tenant_id,
       o.entity_id,
       coalesce(o.party_id, s.provider_party_id, pc.id)                                 as provider_party_id,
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
         left join lateral (select sh.provider_party_id
                            from commerce.v_shipment sh
                            where o.party_id is null
                              and o.key_prefix = 'SHIPMENT'
                              and sh.entity_id = o.entity_id
                              and sh.open_item_key = o.item_key
                            limit 1) s on true
         left join public.party pc
                   on o.party_id is null and o.key_prefix in ('REMIT', 'PAYOUT') and pc.tenant_id = o.tenant_id
                       and pc.code = split_part(o.item_key, ':', 2)
where o.key_prefix in ('SHIPMENT', 'REMIT', 'PAYOUT')
  and o.closed_on is not null;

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
