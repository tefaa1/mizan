# ADR-013: Tenant, entity and portal isolation in Postgres

- Status: accepted (R1; the portal fence gets its first tables in R2a)

## Context
Mizan holds several merchants (tenants), each with one or more legal entities, and from R2a it lets suppliers and
employees into a portal. A controller bug must never show one tenant's, one entity's or one supplier's rows to another.
Postgres combines permissive policies with OR, so a second permissive policy narrows nothing: a tenant policy plus a
permissive entity policy would still show every entity of the tenant. Views are another trap: a view runs with its
owner's rights unless told otherwise, and Mizan's migration owner has BYPASSRLS, so a plain view would show every tenant.

## Decision
- **Three settings per transaction.** The tenant-aware transaction manager sets `app.tenant_id`, `app.entity_ids` and
  `app.principal_kind` (`staff`, `system` or `portal`) in one statement at transaction begin, transaction-local
  (`set_config(..., true)`), from the bound `TenantContext`. Web sessions are `staff` (back office) or `portal` (R2a,
  plus `app.party_id` or `app.user_id`); jobs, the seed builder and startup work are `system`.
- **Tenant policy** on every business table (`platform_enable_rls`): `tenant_id` equals the setting; FORCE ROW LEVEL
  SECURITY, so the table owner is not exempt either. Without the setting nothing is visible.
- **Entity policy, RESTRICTIVE** (`platform_enable_entity_rls`): `entity_id = any(platform_entity_scope())`. The scope
  function returns the empty array when the setting is missing or when the principal kind is missing, so the policy
  fails closed. Because it is restrictive, it is ANDed with the tenant policy.
- **Portal fence, RESTRICTIVE** (`platform_enable_portal_fence(table, party_column, user_column)`), keyed on the
  principal kind: `staff` and `system` pass; `portal` sees only rows of its own party or user; no principal kind, or a
  portal session without its party or user setting, sees nothing. The function registers the table in
  `platform_portal_table`, and a CI check over `pg_policies` fails when a registered table lacks the policy. This is the
  fence Tasyeer leads in the portfolio, reused rather than reinvented.
- **Views and contract functions run as the caller**: every view `WITH (security_invoker = true)`, every `fn_*` function
  SECURITY INVOKER. SECURITY DEFINER is kept for a few narrow platform functions (sandbox cloning, the business clock,
  blob storage, tenant reads), each with a fixed `search_path` and an explicit tenant check.
- **The app role** (`mizan_app`) is NOSUPERUSER and NOBYPASSRLS, and tests run the application as that role (no
  `@ServiceConnection` for the app datasource).

## Proof
- `RowLevelSecurityIT` enumerates every relation the app role can read (tables, partitions, views, materialized views,
  foreign tables, in every schema) and checks its protection: forced RLS and the tenant policy on tables, the entity
  policy where `entity_id` exists, `security_invoker` on views, no readable materialized view. Bound to a fresh tenant
  while other tenants' rows exist, every relation returns zero rows. Exceptions are listed with reasons (`tenant`,
  read-only to the app role; `job`, the cross-tenant queue whose claim must see every tenant). The test writes
  `rls-coverage.json`, which the Proof page shows.
- `EntityIsolationIT`: a session scoped to one entity reads zero rows of another entity of the same tenant.
- `PrincipalIsolationIT`: on a fenced table and an entity table, staff and system sessions see their tenant's rows, a
  portal session sees only its own party's rows, and a session without a principal kind sees nothing.

## Consequences
- Every module migration calls the platform functions; forgetting one fails the coverage test, not a code review.
- Cross-entity consolidation is a non-goal; a group view would need an explicit multi-entity scope.
- `security_invoker` views mean the app role needs SELECT on the base tables behind each view, granted per schema;
  RLS on those tables then applies through the view.
