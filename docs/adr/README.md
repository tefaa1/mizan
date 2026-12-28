# Architecture decision records

| ADR | Title | Release |
|---|---|---|
| [001](001-the-invariant.md) | The invariant lives in the database | R1 |
| [002](002-multi-currency-posting-model.md) | Multi-currency posting model | R1 |
| [003](003-open-items-derived-from-the-ledger.md) | Open items are derived from the ledger | R1 |
| [004](004-posting-rule-ast-and-generations.md) | Posting rules as a typed AST, with generations | R1 |
| [005](005-go-live-and-opening-balances.md) | Go-live and opening balances | R1 |
| [006](006-module-schemas-and-sql-contracts.md) | Module schemas and SQL contracts | R1 |
| [007](007-event-inbox-without-the-modulith-registry.md) | A transactional event inbox instead of the Modulith registry | R1 |
| [008](008-demo-session-and-clock.md) | Demo sessions and the business clock | R1 |
| [009](009-sandbox-cloning.md) | Sandbox cloning | R1 |
| [010](010-documents-and-blob-dedupe.md) | Documents in Postgres, bytes deduplicated by SHA-256 | R1 |
| [011](011-journal-numbering.md) | Gapless journal numbers assigned after commit | R1 |
| [012](012-entity-modes-and-module-flags.md) | Entity modes and module flags | R1 |
| [013](013-tenant-entity-and-portal-isolation.md) | Tenant, entity and portal isolation in Postgres | R1 |
| [014](014-ai-switch-and-tenant-flag.md) | The AI switch and the tenant flag | R1 contract, R3 features |
| [015](015-auth-modes.md) | Auth modes, demo and prod | R1 |
| [016](016-payment-controls.md) | Who may move money, and how much | R2 |
| [017](017-local-accounts-and-one-time-secrets.md) | Local accounts and one-time secrets | R2 |
| [018](018-settling-bills-in-a-run.md) | Discounts, prepayments and foreign bills in a payment run | R2 |
| [019](019-ai-cost-and-budgets.md) | What an AI call of unknown cost does to a budget and to a total | R3 |
| [020](020-long-calls-in-jobs.md) | Jobs that wait for an outside service | R3 |
| [021](021-what-leaves-for-the-model.md) | What leaves the machine for a model, and what a model's quote must prove | R3 |
