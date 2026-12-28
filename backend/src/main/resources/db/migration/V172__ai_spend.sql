-- V172: the one cross-tenant figure of the AI module: the LIVE spend of a UTC month, for the global budget cap. SECURITY
-- DEFINER on purpose (hence no fn_ prefix); it returns a single number and no tenant data.
create function ai.live_spend_month_total(month_start date) returns bigint
    language sql
    stable
    security definer
    set search_path = public, pg_temp
as
$fn$
select coalesce(sum(c.cost_usd_micros), 0)::bigint
from ai.ai_call c
where c.mode = 'LIVE'
  and c.created_at >= month_start::timestamp at time zone 'UTC'
  and c.created_at < (month_start + interval '1 month') at time zone 'UTC'
$fn$;
revoke execute on function ai.live_spend_month_total(date) from public;
grant execute on function ai.live_spend_month_total(date) to mizan_app;
