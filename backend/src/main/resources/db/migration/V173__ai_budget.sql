-- V173: a LIVE call whose cost is not known still counts against the budgets. cost_usd_micros stays null ("not known")
-- and budget_usd_micros holds what the budgets are charged: the cost, or the highest configured price for the usage.
alter table ai.ai_call add column budget_usd_micros bigint check (budget_usd_micros >= 0);
update ai.ai_call set budget_usd_micros = cost_usd_micros where mode = 'LIVE';

create or replace function ai.live_spend_month_total(month_start date) returns bigint
    language sql
    stable
    security definer
    set search_path = public, pg_temp
as
$fn$
select coalesce(sum(coalesce(c.budget_usd_micros, c.cost_usd_micros)), 0)::bigint
from ai.ai_call c
where c.mode = 'LIVE'
  and c.created_at >= month_start::timestamp at time zone 'UTC'
  and c.created_at < (month_start + interval '1 month') at time zone 'UTC'
$fn$;

create or replace view ai.v_ai_usage_month with (security_invoker = true) as
select c.tenant_id,
       c.entity_id,
       date_trunc('month', c.created_at at time zone 'UTC')::date as month,
       c.use_case,
       c.mode,
       count(*)                                                   as calls,
       coalesce(sum(c.accepted), 0)                               as accepted,
       sum(c.input_tokens)                                        as input_tokens,
       sum(c.output_tokens)                                       as output_tokens,
       sum(c.cost_usd_micros)                                     as cost_usd_micros,
       -- LIVE calls that may have been billed at a price this installation does not know
       count(*) filter (where c.mode = 'LIVE' and c.cost_usd_micros is null
                          and c.budget_usd_micros is not null)    as unpriced_calls
from ai.ai_call c
group by c.tenant_id, c.entity_id, date_trunc('month', c.created_at at time zone 'UTC')::date, c.use_case, c.mode;
