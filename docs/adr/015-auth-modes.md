# ADR-015: Auth modes, demo and prod

- Status: accepted (R1; local accounts arrived in R2a, see ADR-017 for the password hash in use)

## Context
The public demo needs one-click persona logins on disposable sandboxes. A real deployment must never expose them: a
persona login is an unauthenticated way into a tenant. The portfolio uses one switch with the same names in all three
repositories.

## Decision
- `app.auth.mode=demo|prod`, default `demo`; compose sets it explicitly.
- `demo`: persona logins (`/api/auth/personas`, `/api/auth/demo-login`), the demo endpoints (`/api/demo/*`), the sandbox
  pool and the business-clock control exist.
- `prod`: those beans and routes are not registered (404). Startup fails with a clear message if persona logins are
  enabled anyway (`app.auth.personas-enabled=true`, or any persona-login bean present). R1 has no other login, so `prod`
  is a locked-down profile until R2a adds invited local accounts with Argon2id passwords, TOTP, an idle timeout and
  audited logins.
- `GET /api/meta/auth` (public) reports the mode, so the landing page and the tours know which login to show.

## Consequences
- `AuthModeIT` starts the application in `prod` and asserts the demo routes answer 404, and asserts that a `prod`
  context with persona logins enabled fails to start.
- The hosted demo runs `demo` on synthetic data only; a client's local audit can run either mode.
