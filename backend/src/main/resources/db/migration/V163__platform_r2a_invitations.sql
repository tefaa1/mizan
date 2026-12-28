-- V163: invitation lookup for prod-mode enrolment (docs/spec/r2a.md 6.1, 6.3 P1; PLAT lane, R2a reserve slot).
-- Runs before a tenant is known: SECURITY DEFINER, REAL tenants only, active users with an open invitation.
create function platform_find_invitation(p_hash bytea)
    returns table
            (
                user_id           uuid,
                tenant_id         uuid,
                email             text,
                invite_expires_at timestamptz
            )
    language sql
    stable
    security definer
    set search_path = public, pg_temp
as
$fn$
select u.id, u.tenant_id, u.email, u.invite_expires_at
from app_user u
         join tenant t on t.id = u.tenant_id
where u.invite_token_hash = p_hash
  and u.invite_expires_at is not null
  and u.active
  and t.kind = 'REAL'
$fn$;
revoke execute on function platform_find_invitation(bytea) from public;
grant execute on function platform_find_invitation(bytea) to mizan_app;
