# ADR-006: Module schemas and SQL contracts

- Status: accepted (R1)

## Context
Mizan is a modular monolith with thirteen functional modules. Java boundaries are checked by Spring Modulith, but most
coupling in a finance system happens in SQL: reports, the cockpit and close checks want to join everything.

## Decision
- Each module owns one Postgres schema (`ledger`, `posting`, `tax`, `commerce`, `intake`, `settlement`, `banking`,
  `disputes`, `reporting`, ...). Platform tables stay in `public` and are shared infrastructure.
- A module's **SQL API** is its `v_*` views and `fn_*` functions. Other modules' SQL (Java strings, views, reports) may
  reference only those, never base tables. Columns of a view may be added within a release, never renamed or dropped.
- No cross-schema foreign keys except to platform tables (`tenant`, `legal_entity`, `party`, `app_user`, `document`).
- **Writes go through the owner**: across modules, commands travel as jobs whose payload records live in an API
  package, plus the single `BusinessEvents.submit` command into the ledger. A module never injects another business
  module's Spring bean (SPEC 4.1); this keeps each module testable alone and every hand-off crash-safe.
- `SqlContractTest` scans migrations and Java string literals and fails on a cross-schema base-table reference and on
  `now()`/`current_date` in business SQL (business dates come from `:today`). `ApplicationModules.verify()` guards the
  Java side.

## Consequences
- Views add a little indirection, but give each module the freedom to refactor its tables.
- Reporting is a module with views only and no tables.
