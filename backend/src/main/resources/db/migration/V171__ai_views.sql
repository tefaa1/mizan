-- V171: read models of the AI module (docs/spec/r3.md 3.10, 3.11).
create view ai.v_ai_call with (security_invoker = true) as
select c.*, (c.mode = 'LIVE') as billed
from ai.ai_call c;

create view ai.v_ai_usage_month with (security_invoker = true) as
select c.tenant_id,
       c.entity_id,
       date_trunc('month', c.created_at at time zone 'UTC')::date as month,
       c.use_case,
       c.mode,
       count(*)                                                   as calls,
       coalesce(sum(c.accepted), 0)                               as accepted,
       sum(c.input_tokens)                                        as input_tokens,
       sum(c.output_tokens)                                       as output_tokens,
       sum(c.cost_usd_micros)                                     as cost_usd_micros
from ai.ai_call c
group by c.tenant_id, c.entity_id, date_trunc('month', c.created_at at time zone 'UTC')::date, c.use_case, c.mode;

grant select on ai.v_ai_call, ai.v_ai_usage_month to mizan_app;
