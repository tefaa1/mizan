-- V167: sandbox claims for R2 (PLAT lane, platform free slot): portal personas can claim a sandbox (r2a 6.1: the
-- portal personas become available), and a claim picks the sandbox of a demo scenario (r2b 6.6; V164 tenant.scenario).
create or replace function platform_claim_sandbox(persona text, p_scenario text) returns uuid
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
      and t.scenario = coalesce(p_scenario, 'going-live')
      and exists (select 1
                  from app_user u
                  where u.tenant_id = t.id and u.persona_key = persona and u.active)
    order by t.created_at, t.id
    limit 1 for update of t skip locked;
    if claimed is null then
        return null;
    end if;
    update tenant t set pool_state = 'CLAIMED', last_active_at = now() where t.id = claimed;
    return claimed;
end
$fn$;
revoke execute on function platform_claim_sandbox(text, text) from public;
grant execute on function platform_claim_sandbox(text, text) to mizan_app;

create or replace function platform_claim_sandbox(persona text) returns uuid
    language sql
    security definer
    set search_path = public, pg_temp
as
$fn$
select platform_claim_sandbox(persona, 'going-live')
$fn$;
revoke execute on function platform_claim_sandbox(text) from public;
grant execute on function platform_claim_sandbox(text) to mizan_app;
