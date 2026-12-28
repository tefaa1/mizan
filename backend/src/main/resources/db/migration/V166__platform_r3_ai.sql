-- V166: the workspace's AI switch (ADR-014, r3.md 3.8). The application role only reads tenant; this function is the one
-- way to change tenant.ai_enabled, and only for the bound tenant.
create function platform_set_ai_enabled(tenant uuid, enabled boolean) returns void
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
begin
    if tenant is null or enabled is null
        or tenant is distinct from nullif(current_setting('app.tenant_id', true), '')::uuid then
        raise exception 'platform_set_ai_enabled: only the bound tenant can be changed' using errcode = '42501';
    end if;
    update public.tenant t set ai_enabled = enabled where t.id = tenant;
end
$fn$;
revoke execute on function platform_set_ai_enabled(uuid, boolean) from public;
grant execute on function platform_set_ai_enabled(uuid, boolean) to mizan_app;
