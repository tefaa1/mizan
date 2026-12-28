# Mizan: technical specification (v1, derived from PRODUCT.md v2)

> **What this is.** The engineering contract for building Mizan. `docs/PRODUCT.md` decides *what* (scope, modules,
> roles, workflows, releases); this file decides *how* the pieces fit: packages, schemas, cross-module views and events,
> Java APIs, endpoints, the seed and the tours. R1 is specified in full; R2 and R3 are outlined and refined when their
> release starts. Module-internal detail lives in `docs/spec/<module>.md`, written by the module's owners.
>
> **Rule of precedence.** PRODUCT.md wins on behaviour; this file wins on structure. Where this file deliberately
> deviates from a PRODUCT.md number (table counts, seed sizes), section 14 says so and why.

## 1. Architecture at a glance

- One Spring Boot 4.2 application (Java 25), a modular monolith checked by Spring Modulith (`ApplicationModules.verify()`).
- One Postgres 17 database. The platform lives in schema `public` (ported from Sanf's foundation); each business module
  owns one schema and publishes read-only `v_*` views as its SQL API.
- One Vite + React 19 project with two entry points: the back office at `/app` and (R2a) the portal at `/portal`, plus
  the public landing page `/` and (R3) the Proof page `/proof`. nginx serves both and proxies `/api/`.
- Compose has exactly `db`, `api`, `web`. Mock providers, queues, outbox, scheduler and documents live in api + Postgres.

```mermaid
flowchart LR
  subgraph web[web: nginx + SPA]
    BO[Back office /app]
    PO[Portal /portal R2a]
    LP[Landing + Proof]
  end
  subgraph api[api: Spring Boot modular monolith]
    PL[platform]
    CO[commerce] --> LE
    IN[intake] -->|StatementPublished jobs| SE & BA & DI & LE
    SE[settlement] -->|raise exceptions| DI
    SE --> LE
    BA[banking] --> LE
    DI[disputes] --> LE
    PR[postingrules] --> LE[ledger]
    RE[reporting] -.v_* views.-> LE & CO & IN & SE & BA & DI
    SD[seed] --> CO & IN & LE & SE & BA & DI
  end
  web -->|/api same origin, cookie JWT + CSRF, SSE| api
  api --> db[(Postgres 17: RLS by tenant, entity, party)]
```

### 1.1 Modules, packages, schemas, migration ranges

Every module is a top-level package `app.mizan.<module>`. Its **public API** (interfaces, records, enums, events that
other modules may use) sits directly in that package; everything else sits in sub-packages (`internal`, `web`, ...),
which Modulith treats as private. A module never imports another module's sub-packages.

| Module (package) | Schema | Flyway range | Release | Web feature folder |
|---|---|---|---|---|
| platform (`app.mizan.platform`) | `public` | V1-V9 | R1 (+R2) | `features/{auth,demo,audit,jobs,admin,approvals,integrations}` |
| ledger (`app.mizan.ledger`) | `ledger` | V10-V19 | R1 | `features/ledger`, `features/golive` |
| postingrules (`app.mizan.postingrules`) | `posting` | V20-V24 | R1 | `features/postingrules` |
| tax (`app.mizan.tax`) | `tax` | V25-V29, V120-V129 | R1 codes, R2 | `features/tax` |
| commerce (`app.mizan.commerce`) | `commerce` | V30-V39 | R1 | `features/commerce` |
| intake (`app.mizan.intake`) | `intake` | V40-V49 | R1 | `features/intake` |
| settlement (`app.mizan.settlement`) | `settlement` | V50-V59 | R1 | `features/settlement` |
| banking (`app.mizan.banking`) | `banking` | V60-V69 | R1 | `features/banking` |
| disputes (`app.mizan.disputes`) | `disputes` | V70-V79 | R1 | `features/disputes` |
| reporting (`app.mizan.reporting`) | `reporting` (views only) | V80-V89 | R1 | `features/reporting`, `features/cockpit` |
| seed (`app.mizan.seed`) | none | V90-V99 | R1 | `features/demo` (sample files) |
| payables (`app.mizan.payables`) | `payables` | V100-V119 | R2a | `features/payables`, portal |
| close (`app.mizan.close`) | `close` | V130-V139 | R2b | `features/close` |
| treasury (`app.mizan.treasury`) | `treasury` | V140-V149 | R2c | `features/treasury` |
| profitability (`app.mizan.profitability`) | `profit` | V150-V159 | R2c | `features/profitability` |
| platform R2 additions | `public` | V160-V169 | R2 | |
| ai (`app.mizan.ai`) | `ai` | V170-V179 | R3 | `features/ai`, `pages/ProofPage` |

Allowed module dependencies (Modulith enforces them; anything not listed is a violation):

```
platform      <- every module
ledger        <- postingrules, commerce, intake, settlement, banking, disputes, reporting, seed, (R2 modules)
postingrules  <- seed (to install the system ruleset)
tax           <- ledger? no. tax <- postingrules, settlement, reporting, seed
commerce      <- settlement, reporting, seed
intake        <- settlement, banking, disputes, ledger (go-live files), reporting, seed
settlement    <- banking (provider lookups), disputes (contracts, caps, windows), reporting, seed
banking       <- disputes (bank-transfer recoveries), reporting, seed
disputes      <- settlement (raising exceptions), reporting, seed
```

Cycles are broken with jobs and platform SPIs, never with a bean of another business module (4.1): intake enqueues
the consumer's job with the `intake.StatementPublished` payload (`settlement.process-statement`,
`banking.process-statement`, `disputes.process-response`, `ledger.golive-file-published`); producers raise
exceptions by enqueuing `disputes.raise-exceptions`; platform defines the SPIs `ApprovalSubjectHandler`,
`ClockAdvanceListener`, `WebhookProcessor` and `SeedTemplateBuilder` that modules implement; disputes reads contract
terms only through the SQL view `settlement.v_contract_terms`, never through settlement's Java API.

### 1.2 Cross-module rules

1. **SQL contracts.** Other modules' SQL (Java strings, views, functions) may reference only `<schema>.v_*` views of
   another module, never its base tables. Platform tables in `public` (`tenant`, `legal_entity`, `party`, `app_user`,
   `document`, ...) are shared infrastructure and may be referenced by anyone. `SqlContractTest` scans
   `src/main/resources/db/migration/*.sql` and `src/main/java/**/*.java` string literals and fails on a cross-schema
   base-table reference, and on `now()`, `current_date`, `current_timestamp` or `localtimestamp` in business-schema SQL
   (business dates come from the bind parameter `:today`; real timestamps in platform tables are exempt).
2. **No cross-schema foreign keys** except to `public` platform tables (`tenant`, `legal_entity`, `party`, `app_user`,
   `document`). References across modules are plain uuid/text columns validated by the owning service.
3. **Writes go through the owner.** A module changes another module's state only through that module's Java API
   (for example `IntakeApi.transitionStatement(...)`), never with SQL.
4. **Events between modules** are crash-safe: a producer either inserts a business event into `ledger.business_event`
   (ledger postings) or enqueues a platform job (`JobQueue.enqueue`) in its own transaction. Spring application events
   are used only for in-memory, after-commit side effects (SSE pushes). There is no Modulith event-publication registry
   (only `spring-modulith-starter-core`), recorded in ADR-007.

## 2. Conventions every module follows

### 2.1 Money
- Amounts are `long` minor units plus an ISO 4217 code: `app.mizan.platform.money.Money(long minor, String currency)`.
  `Currencies.minorUnits("EGP") = 2`, `SAR 2`, `USD 2`, `KWD 3`, `BHD 3`, `OMR 3`. No `double` anywhere near money;
  `BigDecimal` only at parse boundaries with an explicit `RoundingMode`.
- Residues are allocated by largest remainder (`platform.money.Allocation.largestRemainder(long total, long[] weights)`),
  tested for sum preservation and determinism (ties break by index).
- In JSON, amounts travel as integers of minor units with a `currency` sibling: `{"amountMinor": 125050, "currency": "EGP"}`.
  The web formats them with `Intl.NumberFormat` from the currency's minor units, always with tabular numerals.

### 2.2 Ids and time
- Ids are UUIDv7 from `platform.ids.Ids.newId()`, generated in Java. Sandbox clones remap ids with `remap_id(old, target)`.
- **Business date.** Each tenant has a business date `tenant.as_of_date` (R1 replaces Sanf's time offset). Java reads it
  through `platform.time.AppClock.today()`; SQL receives it as the bind parameter `:today`. The seed pins it two business
  days after the last seeded month. "Advance N business days" (permission `demo:clock`, SANDBOX tenants only) moves it
  forward through the SECURITY DEFINER function `platform_advance_business_days(tenant, n)`.
- Real timestamps (`created_at`, audit `at`, job timing) stay UTC wall-clock time; business dates are `LocalDate` in the
  entity's time zone.
- **Business days.** `platform.calendar.BusinessCalendar` (Java) and SQL functions
  `platform_add_business_days(calendar_id uuid, d date, n int) returns date` and
  `platform_business_days_between(calendar_id uuid, from date, to date) returns int` (exclusive of `from`, inclusive of
  `to`, weekends and holidays skipped). Every deadline, lag, aging bucket and due date in Mizan counts business days.

### 2.3 Tenancy, entity scope, RLS
- Every business table has `tenant_id uuid not null references tenant(id) on delete cascade` and
  `select platform_enable_rls('<schema>.<table>')` (tenant policy, FORCE RLS).
- Entity-owned tables also have `entity_id uuid not null references legal_entity(id)` and
  `select platform_enable_entity_rls('<schema>.<table>')`, which adds a RESTRICTIVE policy
  `entity_id = any(platform_entity_scope())`. `platform_entity_scope()` parses `current_setting('app.entity_ids')`
  (a Postgres uuid array literal); unset means an empty array, so the table is invisible (fail closed). It also returns
  the empty array unless `app.principal_kind` is `staff`, `system` or `portal`: a session without a principal kind sees
  no entity-owned row.
- The tenant-aware transaction manager sets `app.tenant_id`, `app.entity_ids` and `app.principal_kind` in one statement
  at transaction begin (plus `app.party_id` / `app.user_id` for portal sessions, R2a). The principal kind comes from the
  bound `TenantContext`: `staff` for back-office web sessions, `system` for jobs, the seed builder and startup work,
  `portal` for portal sessions (R2a). Web requests bind the session's entity scope (JWT claim `ents`); jobs and the seed
  builder bind all entities of their tenant (`EntityScope.allOf(tenant)`, cached). Code and tests bind a tenant only
  through `TenantContext` and the platform's test helpers, never with a raw `set_config`.
- The current entity of a request is the `X-Mizan-Entity` header when present (it must be in scope) or the tenant's
  primary entity; services receive it explicitly (`EntityContext.require()`), RLS is the backstop.
- **Portal fence** (PRODUCT PP-2; the function and its test ship in R1, the first portal-readable tables in R2a):
  `select platform_enable_portal_fence('<schema>.<table>', '<party column or null>', '<user column or null>')` adds the
  RESTRICTIVE policy `portal_fence` keyed on `app.principal_kind`: `staff` and `system` sessions pass; a `portal`
  session sees only rows whose party column equals `app.party_id` or whose user column equals `app.user_id`; a session
  with no principal kind, or a portal session whose setting is missing, sees nothing. The function also registers the
  table in `platform_portal_table`, and a test over `pg_policies` fails when a registered table lacks the fence.
- **Views and functions run as the caller.** Every view is created `WITH (security_invoker = true)` and every `fn_*`
  contract function is `SECURITY INVOKER` (the default), so RLS applies to the app role reading through them. A view
  without it reads with its owner's rights, and the migration owner has BYPASSRLS: such a view would show every
  tenant's rows. SECURITY DEFINER is reserved for the platform's narrow functions, each with
  `SET search_path = public, pg_temp` and an explicit tenant check. No materialized view is readable by the app role.
- `RowLevelSecurityIT` covers **every relation the app role can read**: every `pg_class` relation of kind r, p, v, m or
  f in any schema with `has_table_privilege('mizan_app', oid, 'SELECT')`. Each table has FORCE RLS and the tenant
  policy, each table with `entity_id` also the restrictive entity policy, each view `security_invoker=true`, and no
  materialized view is readable. Bound to a fresh tenant while other tenants' rows exist, every relation returns zero
  rows. Exceptions are listed in the test with a reason each (two: `public.tenant`, read-only, and
  `public.work_item`, the cross-tenant job queue). The test writes `target/artifacts/rls-coverage.json` (relations by kind, covered count,
  exceptions with reasons, and an uncovered list that must be empty) for the Proof page. `EntityIsolationIT` proves
  cross-entity reads return zero rows; `PrincipalIsolationIT` proves the entity policy and the portal fence (on a
  fenced table the test creates as the owner) for staff, portal, system and missing-principal sessions (ADR-013).

### 2.4 Database access
- `JdbcClient` (Spring) with explicit SQL and Java records. **No JPA entities in business modules**: set-based posting,
  RLS, views and custom SQLSTATEs are easier to reason about in plain SQL. (Hibernate stays on the classpath for the
  transaction manager only.)
- Tables are always schema-qualified in SQL (`ledger.journal`), never via `search_path`.
- Optimistic concurrency: mutable aggregates carry `version int not null default 0`; commands take `If-Match: "<version>"`
  and update with `where id = :id and version = :version`, answering 412 `stale_version` on a miss. GET responses of
  such resources carry `ETag: "<version>"`.
- Idempotency: commands that create things from outside input (uploads, webhooks, portal commands) take an
  `Idempotency-Key` header, stored in `idempotency_key` with a request fingerprint; the same key with another body
  answers 422 `idempotency_key_reused`; the same key and body replays the stored response.

### 2.5 Errors
- Every error is `application/problem+json` (ported `ProblemDetailsAdvice`) with a stable `code`. Business rule
  violations throw `DomainException(code, message, status, properties)`.
- Database invariants raise custom SQLSTATEs; `platform.web.SqlStateProblems` maps them (and the named constraint
  violations below) to problem types. The database's own message is never echoed.

| SQLSTATE / constraint | HTTP | `type` | `code` | extra members |
|---|---|---|---|---|
| `MZ001` | 409 | `/problems/period-closed` | `period_closed` | `periodId` |
| `MZ002` | 409 | `/problems/unbalanced-journal` | `unbalanced_journal` | `journalId` |
| `MZ003`, `open_item_side_check` | 409 | `/problems/open-item-would-cross-zero` | `open_item_would_cross_zero` | `openItemKey` |
| `MZ004` | 409 | `/problems/segregation-of-duties` | `segregation_of_duties` | `rule` |
| `MZ005` | 409 | `/problems/journal-generation` | `journal_generation` | `businessEventId` |
| `MZ006`, `journal_reverses_journal_id_key` | 409 | `/problems/already-reversed` | `already_reversed` | `journalId` |
| `MZ007`, `exception_item_recovered_check` | 409 | `/problems/over-recovery` | `over_recovery` | `exceptionId` |
| `MZ008` | 409 | `/problems/immutable` | `immutable` | |
| `MZ009` | 409 | `/problems/allocation-exceeds-open-amount` | `allocation_exceeds_open_amount` | |

`DomainException` gains an optional `type` (default `about:blank`), so domain problems can carry the same URIs.

### 2.6 Security and permissions
- Ported from Sanf: HS256 JWT in the HttpOnly cookie `MIZAN_SESSION`, CSRF double submit (`XSRF-TOKEN` cookie +
  `X-XSRF-TOKEN` header), session versions, `X-Mizan-Session` header, persona logins on sandbox tenants.
- **Permissions** are the Java enum `platform.security.Permission` (wire form `module:action`, e.g. `ledger:read`).
  **Roles** are the Java enum `platform.security.Role`, each a fixed set of permissions (table in section 4.3).
  A user's permissions are the union over their ACTIVE, currently valid `role_grant` rows. The JWT carries `perms`
  (permissions), `roles` and `ents` (entity scope). Endpoints use `@PreAuthorize("hasAuthority('ledger:read')")`.
- The admin role never holds an approval permission (enum check + `RolesTest`).
- Segregation of duties is enforced in domain services and backed by triggers (MZ004).
- **Auth mode** (ADR-015): `app.auth.mode=demo|prod`, default `demo` (compose sets it explicitly). In `demo` the
  persona logins, `/api/demo/*` and the sandbox pool exist. In `prod` their beans and routes are not registered (404),
  and startup fails with a clear message if persona logins are enabled anyway (`app.auth.personas-enabled=true` or a
  persona-login bean present). R1 has no other login, so `prod` is a locked-down profile until R2a adds local accounts.
  `AuthModeIT` proves both. `GET /api/meta/auth` (public) reports `{"mode":"demo"}`.

### 2.6a AI switch (R1 contract, AI features arrive in R3; ADR-014, `_shared/AI_GATEWAY_SPEC.md` section 3)
- `app.ai.mode=auto|live|mock|off`. R1 and R2 ship no AI code, so the default in `application.yaml` and compose is
  `off`; R3 keeps that default (ADR-014). Startup fails when the mode is not `off` and no `AiStatusProvider` bean
  exists (in R1 and R2 there is none), so a configuration cannot claim an AI mode the build does not have.
- `GET /api/meta/ai` (public, platform) returns the provider's status, or `{"mode":"off"}` (lowercase) when off. With
  `off`, no AI bean or route is registered (AI endpoints 404) and no `ai_call` row is ever written.
- `tenant.ai_enabled` (default false) exists from R1 and shows read-only on the settings screen. From R3, a global mode
  that is on with the tenant switch off makes AI endpoints answer 409 problem+json with code `ai-disabled`, and the UI
  renders no AI control.
- Every R1 and R2 tour's first step asserts `GET /api/meta/ai` = `{"mode":"off"}` and that no element with
  `data-ai-control` exists. Web code marks every future AI control with that attribute.

### 2.7 Audit
- `AuditLog.record(action, entityType, entityId, summary, data)` in the same transaction as the change, for every state
  transition and every decision. Actions are `module.verb` (`golive.approved`, `match.approved`, `claim.submitted`).
  Actor kinds: HUMAN, RULE, AI, SYSTEM. `audit_event.created_xid = pg_current_xact_id()` is filled by default (R2's
  chainer needs it).

### 2.8 API shape
- All endpoints under `/api`. JSON with camelCase. Lists return the ported `PageResponse<T>` (`items, page, size,
  total`) for small sets; large ledgers (postings, statement lines, audit) use keyset pagination:
  `{"items": [...], "nextCursor": "opaque"|null}` via `platform.web.CursorPage<T>`.
- One endpoint per command: `POST /api/<resource>/{id}/<verb>` (`/submit`, `/approve`, `/claim-next`, `/release`).
  Approvals of every subject are decided through `POST /api/approval-requests/{id}/decisions`.
- Each controller method has `@Operation(summary=...)` and a tag per module. springdoc serves the contract at
  `/api/openapi`; `OpenApiContractIT` writes it to `web/src/api/openapi.json`, and `npm run gen:api` turns it into
  `web/src/api/schema.d.ts` (openapi-typescript). Feature code calls the API through `@/lib/api` with those types.
- Module flags: `@RequiresMode(EntityMode.BOOKS)` on a controller (or method) answers 404 for entities in FINANCE_OPS
  mode (`ModuleFlagsIT`).

### 2.9 Realtime (SSE)
- Ported `EventHub`. Topics are declared `EventTopic` beans with the permission they need. R1 topics:
  `clock` (all), `ingestion` (`intake:read`: file pipeline progress), `matching` (`banking:read`: auto-match progress
  and queue changes), `cockpit` (`reports:read`: tiles changed), `approvals` (`approvals:read`).
- Events are published after commit. Payloads are small (ids, counts, states); the SPA re-fetches with react-query.

### 2.10 Jobs
- Ported Postgres job queue (`work_item` table, SKIP LOCKED, leases, backoff, dead letter). Job types are
  `module.verb` (`intake.process-file`, `postingrules.post-events`, `banking.auto-match`, `disputes.detect`).
- Handlers are idempotent; they run with the job's tenant and entity scope bound.
- Scheduled single-runner work (journal numbering, nightly detectors on the demo clock, sandbox pool top-up) holds a
  Postgres advisory lock so only one runner works per key.

## 3. Platform (module `platform`, schema `public`, V1-V9)

Mizan is greenfield, so the ported Sanf migrations V1-V3 are **edited in place** to Mizan's final shape (no "drop table"
migrations); V4-V9 add the rest. Every platform table below except `document_blob` has `tenant_id` and FORCE RLS.

### 3.1 Tables

| Table | Key columns (beyond `id uuid pk`, `tenant_id`, `created_at`) | Notes |
|---|---|---|
| `tenant` | `name`, `kind` (SEED/SANDBOX), `as_of_date date not null`, `ai_enabled bool default false`, `pool_state` (null/WARM/CLAIMED), `primary_entity_id`, `last_active_at`, `seed_tenant_id` | Replaces Sanf's `settings.time_offset_seconds`. App role keeps read-only access; writes go through SECURITY DEFINER functions (`platform_touch_tenant`, `platform_advance_business_days`, `platform_claim_sandbox`) |
| `business_calendar` | `code`, `name_en`, `name_ar`, `weekend_days smallint[]` (ISO 1=Mon..7=Sun), `holiday_dates date[]`, `holiday_names jsonb`, `verify_note` | EG default: weekend {5,6}; 2026-2027 Egyptian public holidays marked "verify per client" |
| `legal_entity` | `code`, `name_en`, `name_ar`, `country_pack` (EG/KSA), `mode` (FINANCE_OPS/BOOKS), `functional_currency char(3)`, `time_zone`, `calendar_id`, `cut_over_date`, `opening_period_end date`, `go_live_state` (NOT_STARTED/IMPORTED/TIED_OUT/APPROVED/POSTED), `settings jsonb`, `version` | `settings` holds typed JSON (dimensions, numbering prefixes). The seed has one entity `EG01` "Sahra Botanicals Egypt (fictional)", FINANCE_OPS, EGP, Africa/Cairo |
| `party` | `kind` (PROVIDER/SUPPLIER/EMPLOYEE/TAX_AUTHORITY/BANK/CUSTOMER_GROUP), `code`, `name_en`, `name_ar`, `tax_id`, `email`, `user_id`, `manager_user_id`, `settings jsonb`, `version` | Tenant-wide (not entity-owned). Couriers are PROVIDER parties; settlement adds their contracts |
| `app_user` | Sanf's columns; `app` values are `backoffice` and `portal` | R2a adds local-auth columns |
| `role_grant` | `user_id`, `role` (enum name), `entity_ids uuid[]` (null = all entities), `valid_from`, `valid_to`, `amount_cap_minor`, `granted_by`, `state` (ACTIVE/PENDING/REVOKED), `approval_request_id` | `CHECK (granted_by <> user_id)`. Replaces Sanf's `role`, `role_permission`, `user_role` (removed from V1/V2). Seed grants are `granted_by` the platform system user |
| `approval_policy` | `entity_id`, `subject_type`, `version`, `effective_from`, `effective_to`, `state` (DRAFT/PROPOSED/ACTIVE/SUPERSEDED), `rules jsonb`, `proposed_by`, `approved_by` | `rules`: `{"levels":[{"level":1,"permission":"writeoffs:approve","maxAmountMinor":500000}, {"level":2,"permission":"approvals:final"}], "autoApproveCeilingMinor": 2000000}`; a level applies when the amount exceeds the previous level's max |
| `approval_request` | `entity_id`, `subject_type`, `subject_id`, `maker_id`, `amount_minor`, `currency`, `policy_id`, `policy_version`, `required_levels`, `current_level`, `state` (PENDING/APPROVED/REJECTED/CANCELLED), `summary`, `payload jsonb`, `decided_at`, `version` | Partial unique index: one PENDING request per (subject_type, subject_id) |
| `approval_decision` | `request_id`, `level`, `decided_by`, `decision` (APPROVE/REJECT), `reason`, `threshold jsonb`, `decided_at` | `UNIQUE (request_id, decided_by)`, `UNIQUE (request_id, level)`; trigger raises MZ004 when `decided_by = maker_id` |
| `audit_event` | Sanf's columns + `entity_id`, `actor_role`, `correlation_id`, `created_xid xid8 default pg_current_xact_id()`, `chain_seq`, `prev_hash`, `hash` (null until R2) | Append-only (REVOKE UPDATE, DELETE) |
| `work_item` | Sanf's `job` table renamed, plus `dedupe_key text` with a partial unique index on (`type`, `dedupe_key`) where status in (READY, RUNNING) | No RLS (workers claim across tenants); `JobQueue.enqueueOnce(type, dedupeKey, payload)` is a no-op if an identical item is pending |
| `idempotency_key` | pk (`tenant_id`, `scope`, `key`), `fingerprint`, `response_status`, `response_body jsonb`, `created_at` | 24 h retention (reaper) |
| `connector` | `kind` (SHOPIFY_MOCK/COURIER_FEED_MOCK/FX_MOCK), `code`, `name`, `state`, `config jsonb`, `secret_ciphertext bytea`, `secret_key_id`, `version` | Secrets AES-GCM with a key from `MIZAN_DATA_KEY` (dev default in compose, never real) |
| `webhook_inbox` | `connector_id`, `provider_event_id`, `topic`, `received_at`, `signature_ok`, `payload jsonb`, `status` (RECEIVED/PROCESSED/FAILED/DUPLICATE), `attempts`, `last_error`, `processed_at` | `UNIQUE (tenant_id, connector_id, provider_event_id)` |
| `document` | `entity_id` (nullable), `kind` (UPLOAD/EVIDENCE_PACK/EVIDENCE_CSV/EMAIL/EXPORT/PRINT/SAMPLE), `subject_type`, `subject_id`, `subject_key` (unique when not null), `file_name`, `content_type`, `size_bytes`, `sha256 bytea`, `metadata jsonb`, `created_by` | Max 25 MB |
| `document_blob` | pk `sha256 bytea`, `bytes bytea`, `size_bytes`, `created_at` | **No tenant_id, no RLS; app role has no privilege on it.** Written and read only through SECURITY DEFINER `platform_put_blob(sha, bytes)` and `platform_read_document(document_id)`, which checks the document row is visible to the caller's tenant and entity scope (ADR-010) |

Clone steps: every tenant table registers its copy SQL in `tenant_clone_step` (Sanf pattern) from its own migration, with
an `ordinal` so the ledger can order periods, journals, postings, open items and period balances (ADR-009).

### 3.2 SQL functions every module may call

| Function | Purpose |
|---|---|
| `platform_enable_rls(regclass)` | Tenant policy + FORCE RLS (ported) |
| `platform_enable_entity_rls(regclass)` | Adds RESTRICTIVE policy `entity_scope`: `entity_id = any(platform_entity_scope())` |
| `platform_entity_scope() returns uuid[]` | Parses `current_setting('app.entity_ids', true)`; missing or empty means `'{}'` (fail closed) |
| `platform_add_business_days(calendar uuid, d date, n int) returns date` | n may be negative; STABLE |
| `platform_business_days_between(calendar uuid, a date, b date) returns int` | Business days in (a, b]; negative when b < a |
| `platform_is_business_day(calendar uuid, d date) returns bool` | |
| `platform_entity_calendar(entity uuid) returns uuid` | Convenience for module SQL |
| `remap_id(old uuid, target uuid) returns uuid` | Deterministic clone remap (ported) |

Custom SQLSTATE helpers: triggers `raise exception using errcode = 'MZ001', message = ..., detail = json_build_object(...)::text`.
`SqlStateProblems` reads the `detail` JSON for the problem's extra members.

### 3.3 Java API (package `app.mizan.platform` sub-packages that modules may use)

```java
// money
record Money(long minor, String currency)          // platform.money; plus(), minus(), negate(), isZero(), format()
final class Currencies                              // minorUnits(String), isSupported(String)
final class Allocation                              // long[] largestRemainder(long total, long[] weights)
// ids, time, calendar
final class Ids                                     // newId(), remap(UUID old, UUID target)
interface AppClock                                  // LocalDate today(); Instant instant(); ZoneId zone()
interface BusinessCalendar                          // isBusinessDay, addBusinessDays, businessDaysBetween (entity-aware)
interface ClockAdvanceListener                      // void onAdvanced(UUID tenantId, LocalDate from, LocalDate to) — runs in a job, tenant-bound
// tenancy and entities
final class TenantContext                           // ported (ScopedValue)
final class EntityScope                             // current(): List<UUID>; runWithAll(...) for jobs
interface EntityContext                             // UUID requireEntityId() (header X-Mizan-Entity or primary entity)
interface LegalEntities                             // find(id), primary(), setGoLiveState(id, expected, next) (audited)
enum EntityMode { FINANCE_OPS, BOOKS }
@interface RequiresMode                             // 404 when the current entity's mode differs
// parties
interface Parties                                   // find(id), findByCode(code), list(kind)
// security
enum Permission                                     // wire() -> "module:action"; isApproval()
enum Role                                           // permissions(); key(); the admin role holds no isApproval() permission
interface CurrentUser                               // userId(), personaKey(), has(Permission)
// audit, jobs, events
interface AuditLog                                  // ported: record(action, entityType, entityId, summary, data)
interface JobQueue                                  // ported enqueue(type, payload) + enqueueOnce(type, dedupeKey, payload)
interface JobHandler                                // ported: type(); handle(JsonNode payload)
EventHub / EventTopic                               // ported
// approvals
interface Approvals                                 // open(OpenApproval) -> ApprovalRef; cancel(id, reason); findPending(subjectType, subjectId)
interface ApprovalSubjectHandler                    // subjectType(); defaultPermission(); beforeDecision(req, decider, decision);
                                                    // onApproved(req, finalApprover); onRejected(req, decider, reason)
// documents, outbox, idempotency, webhooks
interface Documents                                 // store(NewDocument, byte[]) -> DocumentRef; read(UUID) -> byte[];
                                                    // findBySubjectKey(String)
interface Outbox                                    // queueEmail(EmailMessage) -> DocumentRef (kind EMAIL; nothing leaves the machine)
@interface Idempotent                               // on a controller method: requires Idempotency-Key, replays, 422 on reuse
interface WebhookProcessor                          // connectorKind(); topics(); process(WebhookEnvelope) — commerce implements
interface WebhookIntake                             // receive(connectorId, headers, body) -> id: the same path the HTTP endpoint
                                                    // and the seed builder use
```

### 3.4 Permissions and roles (R1)

| Permission | owner | finance_manager | accountant | analyst | treasurer | auditor | admin |
|---|---|---|---|---|---|---|---|
| `ledger:read`, `commerce:read`, `intake:read`, `settlement:read`, `banking:read`, `disputes:read`, `reports:read`, `approvals:read`, `rules:read` | x | x | x | x | x | x | |
| `audit:read` | x | x | x | | | x | x |
| `golive:prepare` | | | x | | | | |
| `golive:approve` * | | x | | | | | |
| `intake:upload` | | x | x | x | | | |
| `templates:author` | | x | | x | | | |
| `templates:activate`, `intake:spotcheck` * | | x | | x | | | |
| `statements:approve-revision` *, `statements:decide-footing` * | | x | | | | | |
| `contracts:manage`, `bankrules:manage` | | x | | | | | |
| `moneyaccounts:manage` | | x | | | x | | |
| `matches:propose` | | x | x | x | | | |
| `matches:approve` * | | x | | x | | | |
| `claims:manage`, `writeoffs:request` | | x | | x | | | |
| `writeoffs:approve` *, `claims:accept-rejection` * | | x | | | | | |
| `approvals:final` * | x | | | | | | |
| `grants:approve` * | x | | | | | | |
| `exports:run` | | x | x | | | x | |
| `admin:users`, `admin:settings`, `admin:connectors` | | | | | | | x |
| `ai:read` (R3; AI call log and traces) | x | x | x | x | x | x | x |
| `demo:reset` (R3: also starts the month-end rush) | x | x | x | x | x | x | x |
| `demo:clock` | | | | | | | x |

`*` marks approval permissions (`Permission.isApproval()`). Segregation of duties is always checked per document
(maker, proposer, template author, requester) on top of these permissions. Portal roles (employee, supplier) arrive in
R2a; their seed users exist from R1 but have no grants and cannot log in until then.

### 3.5 Session, demo, clock

- JWT claims: `sub`, `tid`, `persona`, `roles`, `perms`, `ents`, `aud` (`backoffice`), `sv`.
- `POST /api/auth/demo-login {persona}`: without a session it claims a WARM sandbox from the pool
  (`platform_claim_sandbox`, SKIP LOCKED) and waits up to 5 s for one if the pool is empty (503 `demo_warming_up`
  with `Retry-After` otherwise); with a session it re-issues the JWT for the same tenant (persona switch).
- `POST /api/demo/reset`: drops the caller's sandbox and claims a fresh one.
- Sandbox pool job `platform.sandbox-pool` keeps 3 WARM clones of the seed. It runs on a job worker with its own
  `DataSource` as role `mizan_cloner`, the only role with EXECUTE on `platform_clone_tenant` and
  `platform_delete_tenant`; `RequestThreadsCannotCloneIT` proves the app role gets "permission denied".
- `GET /api/demo/clock` → `{asOfDate, entityTimeZone, nextBusinessDay}`; `POST /api/demo/clock/advance {businessDays}`
  (`demo:clock`, SANDBOX only, 1..30) moves `as_of_date` with the primary entity's calendar, audits it, and enqueues
  `platform.clock-advanced {from, to}`, whose handler calls every `ClockAdvanceListener` bean in the tenant's scope.
- Readiness (`/actuator/health/readiness`) is DOWN until the seed template is built and frozen and the pool holds at
  least one WARM sandbox; `demo-gate.sh` waits on it.

## 4. Cross-module contract (R1)

### 4.1 Java dependencies (Modulith-verified)

```
platform     <- all
intake       -> platform
ledger       -> platform, intake (StatementPublished payload for go-live files)
tax          -> platform
postingrules -> platform, ledger, tax
commerce     -> platform, ledger, tax
settlement   -> platform, ledger, intake, disputes (RaiseExceptions payload), tax
banking      -> platform, ledger, intake, disputes (RaiseExceptions payload)
disputes     -> platform, ledger, intake
reporting    -> platform (+ SQL views only)
seed         -> everything (drives the public APIs; built last)
```

**Rule of the build:** a module never injects another business module's Spring bean. It talks to other modules in
exactly four ways: (1) SQL reads of `v_*` views and `fn_*` functions; (2) jobs, whose payload records live in the API
package of the module named in the table below; (3) `ledger.BusinessEvents.submit(...)`, the one cross-module command
bean, implemented in the contracts phase; (4) platform SPIs (`WebhookProcessor`, `ApprovalSubjectHandler`,
`ClockAdvanceListener`), injected by platform as lists. This keeps every module testable on its own (its tests insert
upstream rows directly) and makes every hand-off crash-safe, because `JobQueue.enqueue` joins the caller's transaction.

### 4.2 Jobs between modules

| Job type | Enqueued by | Handled by | Payload (record) |
|---|---|---|---|
| `platform.process-webhook` | platform `WebhookIntake` | platform, dispatching to the `WebhookProcessor` of the connector kind | `{inboxId}` |
| `platform.send-email` | platform `Outbox` | platform (simulated send) | `{documentId}` |
| `platform.sandbox-pool` | platform scheduler | platform (cloner DataSource) | `{}` |
| `platform.clock-advanced` | platform clock | platform, calling every `ClockAdvanceListener` | `{from, to}` |
| `ledger.post-events` | `BusinessEvents.submit` (enqueueOnce per tenant) | postingrules posting worker | `{}` |
| `ledger.number-journals` | ledger after a post (enqueueOnce per entity) | ledger numbering (advisory lock per entity) | `{entityId}` |
| `intake.process-file` | intake upload | intake pipeline | `{importFileId}` |
| `intake.transition-statement` | settlement, banking, disputes | intake | `intake.TransitionStatement(statementId, from, to, actorKind, reason)` |
| `settlement.process-statement` | intake on publish, kinds REMITTANCE and WALLET | settlement | `intake.StatementPublished(statementId, entityId, kind, counterpartyId, revision, supersedesStatementId)` |
| `banking.process-statement` | intake on publish, kind BANK | banking (then `banking.auto-match`) | `intake.StatementPublished` |
| `disputes.process-response` | intake on publish, kind COURIER_RESPONSE | disputes | `intake.StatementPublished` |
| `ledger.golive-file-published` | intake on publish, kinds OPENING_TB and OPENING_ITEMS | ledger go-live | `intake.StatementPublished` |
| `disputes.raise-exceptions` | settlement, banking | disputes (idempotent per evidence key) | `disputes.RaiseExceptions(List<ExceptionDraft>)` |
| `disputes.detect` | disputes (after a statement, and from its `ClockAdvanceListener`) | disputes detectors | `{asOf}` |
| `banking.auto-match` | banking | banking matching engine | `{entityId, moneyAccountId}` |
| `reporting.build-export` | reporting | reporting | `{documentId}` |

`ExceptionDraft(entityId, type, evidenceKey, providerPartyId, shipmentId, awb, statementId, statementLineIds,
exposureMinor, currency, triggerDate, evidence JsonNode)`. Disputes computes the claimable amount and the deadline from
`settlement.v_contract_terms`; producers never type them.

### 4.3 Business events (producer -> posting rules -> ledger)

`BusinessEvents.submit(BusinessEventDraft(entityId, eventType, eventKey, documentDate, sourceModule, sourceType,
sourceId, payload))` inserts into `ledger.business_event` (unique `(tenant_id, event_key)`, so a retry is a no-op) and
wakes the posting worker. Amounts are minor units in the entity's functional currency unless a `currency` member says
otherwise. Lines that touch a control account always carry an open-item key.

| Event type (producer) | Event key | Payload members | Posts (EG system ruleset) |
|---|---|---|---|
| `OrderDelivered` (commerce) | `OrderDelivered:{shipmentId}` | `shipmentId, awb, orderId, orderNumber, providerPartyId, deliveredOn, codFinalMinor, lines[{orderLineId, sku, qty, deliveredQty, grossMinor, netMinor, vatMinor, taxCode, costMinor}], shippingGrossMinor, shippingNetMinor, shippingVatMinor` | Dr CASH_AT_COURIER codFinal [`SHIPMENT:{awb}`] / Cr SALES lines net, Cr SHIPPING_INCOME, Cr OUTPUT_VAT; Dr COGS / Cr INVENTORY (sum of costMinor) |
| `PartialDelivery` (commerce) | `PartialDelivery:{shipmentId}` | as OrderDelivered with `deliveredQty < qty` lines; refused lines carry `deliveredQty 0` | as OrderDelivered for the delivered part |
| `RefusalFeeCollected` (commerce) | `RefusalFeeCollected:{shipmentId}` | `shipmentId, awb, providerPartyId, collectedOn, feeGrossMinor, feeNetMinor, feeVatMinor` | Dr CASH_AT_COURIER [`SHIPMENT:{awb}`] / Cr REFUSAL_FEE_INCOME, OUTPUT_VAT |
| `ExchangeDelivered` (commerce) | `ExchangeDelivered:{shipmentId}` | `shipmentId, awb, providerPartyId, deliveredOn, codNetMinor (>= 0), returnedLines[...], newLines[...]` | Dr CASH_AT_COURIER codNet [`SHIPMENT:{awb}`], Dr SALES_RETURNS + OUTPUT_VAT (returned), Dr INVENTORY (returned cost) / Cr SALES + OUTPUT_VAT (new), Cr COGS (returned cost); Dr COGS / Cr INVENTORY (new cost) |
| `ReturnPickupRefundPaidByCourier` (commerce) | `ReturnPickupRefund:{shipmentId}` | `shipmentId, awb, providerPartyId, pickedUpOn, refundGrossMinor, lines[...]` | Dr SALES_RETURNS, OUTPUT_VAT, INVENTORY / Cr CASH_AT_COURIER [`SHIPMENT:{awb}`] (credit-side item), Cr COGS |
| `CashCollected` (commerce) | `CashCollected:{shipmentId}` | `shipmentId, awb, orderId, collectedOn, amountMinor` | Dr CASH_AT_COURIER [`SHIPMENT:{awb}`] / Cr CUSTOMER_DEPOSITS |
| `RemittanceVerified` (settlement) | `RemittanceVerified:{statementId}` | `statementId, statementKey, providerPartyId, providerCode, statementDate, netMinor, lines[{awb, shipmentId, codMinor, fees[{feeType, netMinor, vatMinor}]}], adjustments[{kind, amountMinor, reference, openItemKey}]` | Dr REMITTANCE_IN_TRANSIT net [`REMIT:{statementKey}`] (or Cr PROVIDER_PAYABLE deficit [`PROVIDER_AP:{statementKey}`]); Dr COURIER_FEES by type; Dr INPUT_VAT_PENDING [`FEEINV:{providerCode}:{yyyy-mm}`] / Cr CASH_AT_COURIER cod per AWB [`SHIPMENT:{awb}`, overflow `OVERPAY:{statementKey}`] |
| `StatementRevised` (settlement) | `StatementRevised:{statementId}` | `statementId, statementKey, supersedesStatementId, banked, lines[...signed deltas as above], netDeltaMinor` | The deltas, as above; a lower net after BANKED goes to [`OVERPAY:{statementKey}`] |
| `BankLineMatched` (banking) | `BankLineMatched:{matchGroupId}` | `matchGroupId, moneyAccountId, ledgerAccountId, valueDate, amountMinor (signed), allocations[{openItemKey, accountKey, amountMinor}], differenceMinor, differenceAccountKey` | Dr/Cr the money account's BANK account / the allocations' accounts and keys; any difference to BANK_CHARGES or SUSPENSE |
| `BankMatchReversed` (banking) | `BankMatchReversed:{matchGroupId}` | `matchGroupId` | Reversal of the BankLineMatched journal (generation rules) |
| `BankLineCategorized` (banking) | `BankLineCategorized:{bankLineId}` | `bankLineId, moneyAccountId, ledgerAccountId, valueDate, amountMinor, category (BANK_CHARGES/OWN_TRANSFER/SYSTEM_OF_RECORD), reference` | BANK vs BANK_CHARGES, TRANSFERS_IN_TRANSIT [`XFER:{reference}`] or SOR_CLEARING |
| `ClaimRecovered` (disputes) | `ClaimRecovered:{recoveryId}` | `recoveryId, claimId, providerCode, kind (CREDIT_NOTE/STATEMENT_ADJUSTMENT/BANK_TRANSFER/LUMP_SUM), documentDate, receivableKey, allocations[{exceptionId, awb, component (COD/FEE), feeType, amountMinor, vatMinor}]` | Dr REMITTANCE_IN_TRANSIT [`REMIT:{providerCode}:CN-{number}`] (or the key given) / Cr CASH_AT_COURIER [`SHIPMENT:{awb}`] for COD; Cr COURIER_FEES + INPUT_VAT_PENDING for fees |
| `WriteOffApproved` (disputes) | `WriteOffApproved:{exceptionId}` | `exceptionId, awb, component, amountMinor` | Dr COD_LOSSES / Cr CASH_AT_COURIER [`SHIPMENT:{awb}`] (fees: Dr COD_LOSSES / Cr the fee receivable key) |
| `GoLiveApproved` (ledger) | `GoLiveApproved:{entityId}` | `entityId, cutOverDate, lines[{accountCode, openItemKey, partyId, amountMinor (signed), reference}]` | OPENING ruleset: each line, offset to OPENING_BALANCE_CLEARING, into the opening period, which then closes |

Fee types (R1): `DELIVERY`, `COD_COLLECTION`, `RETURN`, `REFUSAL`, `WEIGHT_SURCHARGE`, `OTHER`; each maps to a
COURIER_FEES_* account in the EG ruleset. Open-item keys are `PREFIX:` + a value with no spaces; `statementKey` is
`{providerCode}:{statementRef}`.

### 4.4 SQL views (the SQL contract)

Every view below has `tenant_id` and (where the base table is entity-owned) `entity_id`, so RLS still applies. Each
module's contracts migration creates its views; columns may be added later, never renamed or dropped within a release.

| View | Columns (beyond tenant/entity) |
|---|---|
| `ledger.v_account` | `id, code, system_key, name_en, name_ar, type (ASSET/LIABILITY/EQUITY/INCOME/EXPENSE), normal_side, is_control, parent_id, is_postable` |
| `ledger.v_fiscal_period` | `id, code ('2026-11', 'OPENING'), kind (OPENING/REGULAR), start_date, end_date, status (OPEN/SOFT_CLOSED/CLOSED/REOPENED)` |
| `ledger.v_journal` | `id, number, document_date, period_id, period_code, late, source_module, source_type, source_id, business_event_id, generation, reverses_journal_id, reversed_by_journal_id, description, created_at` |
| `ledger.v_posting` | `id, journal_id, line_no, account_id, account_code, txn_currency, txn_amount_minor, functional_amount_minor, open_item_key, document_date, period_id` |
| `ledger.v_open_item` | `id, account_id, account_code, account_system_key, item_key, key_prefix, side (DEBIT/CREDIT), balance_minor (signed, + = debit), original_minor, currency, party_id, opened_on, last_movement_on, closed_on` |
| `ledger.v_business_event` | `id, event_type, event_key, document_date, source_module, source_type, source_id, status (PENDING/POSTED/FAILED), attempts, last_error, journal_id, created_at` |
| `ledger.fn_account_balances(entity uuid, as_of date)` | `account_id, account_code, debit_minor, credit_minor, balance_minor` (frozen balances of closed periods + live delta) |
| `commerce.v_order` | `id, order_number, external_id, channel, ordered_at, payment_method, currency, total_minor, status, reference_only` |
| `commerce.v_shipment` | `id, order_id, order_number, awb, awb_normalized, provider_party_id, carrier_party_id, kind (FORWARD/EXCHANGE/RETURN_PICKUP/CASH_COLLECTION), status, money_state, expected_cod_minor, final_cod_minor, declared_weight_grams, zone, picked_up_on, out_for_delivery_on, delivered_on, returned_on, reference_only, currency` |
| `commerce.v_shipment_line` | `shipment_id, order_line_id, sku, qty, delivered_qty, gross_minor, unit_cost_minor` |
| `commerce.v_cod_change` | `shipment_id, seq, source, old_minor, new_minor, changed_at, before_out_for_delivery` |
| `intake.v_import_file` | `id, file_name, sha256_hex, kind, counterparty_party_id, state, template_id, template_version, oracle_method, row_count, uploaded_by, uploaded_at, document_id` |
| `intake.v_statement` | `id, import_file_id, kind, counterparty_party_id, statement_ref, statement_key, period_start, period_end, statement_date, revision, supersedes_statement_id, state, oracle_method, currency, opening_balance_minor, closing_balance_minor, declared_net_minor, computed_net_minor, line_count` |
| `intake.v_statement_line` | `id, statement_id, line_no, line_type, txn_date, value_date, reference, reference_normalized, awb, awb_normalized, carrier_code, amount_minor, currency, description, description_normalized, payload` |
| `settlement.v_contract_terms` | `provider_party_id, provider_code, provider_kind, contract_id, version, effective_from, effective_to, currency, tolerance_minor, tolerance_bp, rounding_mode, rounding_level, expected_lag_bd, grace_bd, claim_windows (jsonb: type -> business days), liability_rule (jsonb), response_time_bd, calendar_id` |
| `settlement.v_settlement_line` | `id, statement_id, statement_line_id, shipment_id, awb, carrier_party_id, match_method, status, cod_collected_minor, expected_cod_minor, fees (jsonb: type -> {charged, expected}), variance_minor, exception_types` |
| `settlement.v_provider_lag` | `provider_party_id, sample_size, p50_bd, p90_bd, source (HISTORY/CONTRACT)` |
| `banking.v_money_account` | `id, code, kind, name, bank_name, currency, iban_last4, ledger_account_id, opening_balance_minor, opening_date` |
| `banking.v_bank_line` | `id, money_account_id, statement_id, statement_line_id, value_date, booking_date, amount_minor, currency, narration, narration_normalized, reference, state, category, match_group_id` |
| `banking.v_match_group` | `id, state, actor_kind, strategy, rule_version, ambiguous, proposed_by, approved_by, proposed_at, approved_at, amount_minor, difference_minor` |
| `banking.v_match_item` | `match_group_id, side (BANK_LINE/OPEN_ITEM), bank_line_id, open_item_key, amount_minor` |
| `disputes.v_exception` | `id, type, state, provider_party_id, shipment_id, awb, statement_id, evidence_key, exposure_minor, claimable_minor, recovered_minor, written_off_minor, currency, trigger_date, deadline_date, claim_id` |
| `disputes.v_claim` | `id, number, provider_party_id, state, period_start, period_end, submitted_on, acknowledged_on, claimable_minor, accepted_minor, recovered_minor, currency` |
| `disputes.v_recovery` | `id, claim_id, kind, document_number, document_date, amount_minor, allocated_minor, recorded_on` |

## 5. Modules (R1)

Each module's internal design (algorithms, DSL grammar, edge cases) lives in `docs/spec/<module>.md`. Behaviour is in
PRODUCT.md sections 3-4; the lists below fix tables, state machines, endpoints and screens. Endpoints marked `If-Match`
use optimistic concurrency; `Idem` means `@Idempotent`.

### 5.1 platform (lane P)
- Endpoints (25): `GET /api/meta/ai`, `GET /api/meta/auth`, `GET /api/auth/personas`, `POST /api/auth/demo-login`, `GET /api/auth/me`, `POST /api/auth/logout`,
  `POST /api/demo/reset`, `GET /api/demo/clock`, `POST /api/demo/clock/advance`, `GET /api/demo/files`,
  `GET /api/demo/files/{name}`, `GET /api/events` (SSE), `GET /api/audit-events`, `GET /api/approval-requests`,
  `POST /api/approval-requests/{id}/decisions` (If-Match), `GET /api/users`, `POST /api/role-grants`,
  `POST /api/role-grants/{id}/revoke`, `GET /api/entities/current`, `PUT /api/entities/{id}/settings` (If-Match),
  `GET /api/parties`, `GET /api/webhook-inbox`, `POST /api/webhook-inbox/{id}/replay`, `POST /api/webhooks/{connectorId}`,
  `GET /api/outbox`, `GET /api/documents/{id}/content` (plus Sanf's jobs admin endpoints).
- Screens: 3 Approvals inbox, 23 Settings, 24 Users and role grants, 25 Audit log, 26 Integrations (with lane B).
- State machines: role grant (PENDING -> ACTIVE -> REVOKED), approval request.

### 5.2 ledger + postingrules + tax (lane A)
- Tables: `ledger.account, journal, posting, fiscal_period, period_balance, fx_rate, open_item, business_event`;
  `posting.posting_ruleset`; `tax.tax_code`.
- Invariants (ADR-001): statement-level AFTER INSERT trigger on `posting` over the transition table checks both
  balance rules per journal (MZ002); closed-period trigger (MZ001); `open_item` CHECK never crosses zero (MZ003);
  `UNIQUE (business_event_id, generation)`, generation n+1 only after n is reversed (MZ005); `reverses_journal_id UNIQUE`
  (MZ006); REVOKE UPDATE, DELETE on `journal` (except `number`, `numbered_at` through the numbering function) and on
  `posting`; control accounts accept only postings with an open-item key.
- Posting is one set-based statement (`INSERT ... SELECT FROM unnest(...)` in a data-modifying CTE that also upserts
  `open_item`, keys sorted). Late-posting router: a journal goes to its document date's period if OPEN, else to the
  first OPEN period with `late = true`.
- Journal numbers: `{entityCode}-{yyyy}-{seq:6}`, gapless, assigned after commit by `ledger.number-journals` under a
  per-entity advisory lock.
- Posting rules: a JSON ruleset parsed into a sealed AST (`Rule`, `LineTemplate`, `AmountExpr`, `AccountExpr`,
  `KeyExpr`, `Condition`, line kinds NORMAL/REVALUATION/REALIZED_FX/FX_ROUNDING); the EG system ruleset (all events of
  4.3) and the OPENING ruleset are seeded ACTIVE and read-only. The ruleset state machine exists in code (R2b UI).
- Go-live: `legal_entity.go_live_state` NOT_STARTED -> IMPORTED -> TIED_OUT -> APPROVED -> POSTED; files arrive through
  intake (`ledger.golive-file-published`); tie-outs per control account and per money account (PRODUCT 4.5).
- Tax: `tax.tax_code` (code, name_en, name_ar, rate_bp, kind OUTPUT/INPUT/INPUT_PENDING/EXEMPT/REVERSE_CHARGE,
  effective_from/to, source, last_verified) with EG codes `EG-VAT-14`, `EG-VAT-10-PRO`, `EG-EXEMPT`, `EG-RC-14`.
- Endpoints (15): `GET /api/accounts`, `GET /api/periods`, `GET /api/journals` (cursor), `GET /api/journals/{id}`,
  `GET /api/open-items` (cursor), `GET /api/business-events` (cursor), `GET /api/ledger/trial-balance`,
  `GET /api/ledger/gl-detail` (cursor), `GET /api/go-live`, `POST /api/go-live/tie-outs`, `POST /api/go-live/submit`,
  `GET /api/invariants`, `GET /api/posting-rulesets`, `GET /api/posting-rulesets/{id}`, `GET /api/tax-codes`.
- Screens: 4 Go-live, 17 Chart of accounts, 18 Journals, 19 Trial balance and GL detail, 21 Posting rules viewer.
- `GET /api/invariants` returns `[{check, description, violations}]` for: journals balanced (functional and per
  currency), open items equal the sum of their postings, no open item crossed zero, no posting in a CLOSED period after
  close, one live journal per event, every reversal reverses a live journal, numbering gapless per entity and year,
  cash-at-courier keys belong to known shipments or go-live items, waterfall bands sum to the total.
- The checks live in one SQL function, `ledger.fn_invariant_report() returns table(tenant_id uuid, check_id text,
  description text, violations bigint)` (SECURITY INVOKER; the waterfall check reads `reporting.v_waterfall_check`).
  `GET /api/invariants` calls it under the caller's RLS (one tenant); `scripts/restore-drill.sh` calls it as the owner
  in the restored scratch database (every tenant); `SeedStoryIT` writes its result as `invariants-seed.json`.

### 5.3 commerce (lane B)
- Tables: `commerce.sales_order, sales_order_line, shipment (cod_history jsonb, delivered quantities per line in
  shipment_line jsonb or a child table counted in sales_order_line), product, product_cost`.
- Webhook processing (`WebhookProcessor` for SHOPIFY_MOCK and COURIER_FEED_MOCK): topics `orders/create`,
  `orders/updated`, `orders/cancelled`, `fulfillments/create`, `shipments/status` (IN_TRANSIT, OUT_FOR_DELIVERY,
  DELIVERED, PARTIALLY_DELIVERED, RETURNED, LOST), `shipments/cod_changed`. Source-ordering guard by provider
  `updated_at`/`sequence`; duplicates by provider event id (platform inbox).
- Orders dated before the entity's cut-over date are `reference_only` and never post; their AWBs resolve to go-live
  open items.
- Customer name and phone: AES-GCM envelope (`MIZAN_DATA_KEY`) + HMAC blind index columns.
- Shipment money state is a projection (view `commerce.v_shipment.money_state`) from status + `ledger.v_open_item` +
  `disputes.v_exception`; nobody edits it.
- Endpoints (5): `GET /api/orders` (cursor), `GET /api/orders/{id}`, `GET /api/shipments` (cursor),
  `GET /api/shipments/{id}/money-journey`, `GET /api/products`.
- Screens: 5 Orders and shipments, 6 Order money journey.

### 5.4 intake (lane B)
- Tables: `intake.import_file, import_template, statement, statement_line`.
- Pipeline (job `intake.process-file`): UPLOADED -> SCANNED -> TEMPLATE_FOUND | NEEDS_MAPPING -> PARSED ->
  VERIFIED | UNVERIFIED | REJECTED -> PUBLISHED. SHA-256 dedupe returns the existing file (HTTP 200 with
  `duplicateOf`). Business key `(counterparty, statement_ref, period)`: a re-issue becomes revision n+1 with a line diff;
  publishing a revision of a BANKED statement opens a STATEMENT_REVISION approval. Oracle hierarchy: footer/summary
  totals, then bank credit + row count, then per-row identity on >= 99.5% of rows + 5-row spot check signed by someone
  other than the template author (SPOT_CHECK approval), else UNVERIFIED.
- Statement states (owned here, moved by jobs from downstream): PUBLISHED -> MATCHED -> POSTED -> BANKED -> CLOSED;
  DOES_NOT_FOOT; SUPERSEDED. Template states: DRAFT -> ACTIVE -> SUSPENDED -> ACTIVE | RETIRED.
- Parsers: CSV (RFC 4180, BOM, UTF-8 and Windows-1256), XLSX through the POI event API (two passes, merged regions,
  1900/1904 dates, shared strings), MT940. Hardening: 25 MB cap, `ZipSecureFile` ratio and entry limits, XXE-safe
  parsers, CSV-injection-safe exports, content sniffing. Arabic canonicalization (PRODUCT 8.6) as
  `platform.text.ArabicText` so other modules can reuse it.
- Template DSL (JSON, closed set of operations): sheet locator, header rows (1-2, merged), data start, column bindings
  by header text or column letter, date format, digit set, decimal and thousands separators, sign convention
  (SIGNED/DEBIT_CREDIT/PARENTHESES/TRAILING_MINUS), row filters (skip blank, skip footer by label), footer or summary
  locators (cell references on a named sheet), constant fields (statement ref and period from cells or file name).
  Layout fingerprint = hash of normalized header cells + sheet names + column count.
- Endpoints (11): `POST /api/import-files` (multipart, Idem), `GET /api/import-files`, `GET /api/import-files/{id}`,
  `GET /api/import-files/{id}/grid` (first 200 rows of raw cells for the mapper), `POST /api/import-files/{id}/mapping`
  (DSL -> preview parse + oracle result; creates or updates a DRAFT template), `POST /api/templates/{id}/activate`
  (If-Match), `GET /api/templates`, `POST /api/import-files/{id}/spot-check`, `GET /api/statements`,
  `GET /api/statements/{id}` (header + lines, cursor), `GET /api/statements/{id}/diff`.
- Screens: 7 Import center, 8 Template mapper (with lane D's grid), 9 Statement detail and revision diff.
- SSE topic `ingestion`: `{fileId, state, step, progress}`.

### 5.5 settlement (lane C)
- Tables: `settlement.provider_contract` (provider party, kind COURIER/AGGREGATOR, version, effective dates, terms
  jsonb: zone map, COD % and min/max, return and refusal fees, VAT, rounding mode and level, tolerance, payout cadence,
  minimum payout, claim windows per exception type, liability rule, response time, expected lag, grace),
  `settlement.rate_card_line` (contract, zone, weight band, service, fee type, amount), `settlement.settlement_line`.
- On `settlement.process-statement`: match lines to shipments (exact AWB, then normalized AWB or order number incl.
  Arabic-Indic digits; aggregator lines name the carrier, so the fee audit uses the carrier's contract); audit fees
  against the rate card; detect FEE_OVERCHARGE, UNKNOWN_SHIPMENT, STATUS_CONFLICT, SHORT_COLLECTION (expected COD = last
  value before out-for-delivery, explained by COD changes, partial deliveries and refusal fees), DUPLICATE_CHARGE,
  WEIGHT_BAND_DISPUTE; submit `RemittanceVerified` (or `StatementRevised` for a revision); enqueue
  `disputes.raise-exceptions`; move the statement to MATCHED then POSTED; a negative net opens `PROVIDER_AP:`.
  A statement whose footer disagrees with verified lines moves to DOES_NOT_FOOT and posts nothing until a finance
  manager decides (`statements:decide-footing`).
- Overdue detection data: `settlement.v_provider_lag` (P50/P90 business-day lag from delivery to remittance per
  provider with `percentile_cont`, falling back to the contract's expected lag below 30 samples).
- Endpoints (5): `GET /api/providers`, `GET /api/providers/{id}/contract`, `PUT /api/providers/{id}/contract`
  (If-Match; a new effective-dated version), `GET /api/statements/{id}/settlement` (per-line results),
  `POST /api/statements/{id}/footing-decision`.
- Screens: 10 Providers and contracts.

### 5.6 banking (lane C)
- Tables: `banking.money_account, bank_rule, match_group, match_item`, plus `banking.bank_line` (the bank-side
  working state of a BANK statement line: state, category, lease columns).
- On `banking.process-statement`: balance continuity (opening = previous closing, or the go-live bank balance for the
  first statement after cut-over; a gap raises STATEMENT_GAP), create bank lines, apply ACTIVE bank rules (categorize),
  then `banking.auto-match`.
- Strategies in order, each a `MatchStrategy` in a sealed pipeline: exact reference, normalized reference,
  amount + date tolerance (business days), bounded subset-sum (meet-in-the-middle, candidate cap 24-30, time budget,
  second-solution search: two solutions = ambiguous), fee-netted many-to-many. Candidates are open items of
  REMITTANCE_IN_TRANSIT and PROVIDER_PAYABLE (R1). A RULE proposal with a unique solution inside tolerance and below the
  entity's auto-approve ceiling is approved and posted at once (`BankLineMatched`); others wait in review.
- Review queue lease: `UPDATE match_group SET claimed_by, claim_expires_at ... WHERE id = (SELECT ... FOR UPDATE SKIP
  LOCKED LIMIT 1) RETURNING`; approval goes through the MATCH approval request (`ApprovalSubjectHandler` checks the lease
  and `approved_by <> proposed_by`, also a CHECK on `match_group`). Reversal posts `BankMatchReversed`.
- Bank line: UNMATCHED -> PROPOSED -> MATCHED -> RECONCILED; PROPOSED -> UNMATCHED; MATCHED -> UNMATCHED (reversal);
  UNMATCHED -> CATEGORIZED. Match group: PROPOSED -> APPROVED -> REVERSED; PROPOSED -> REJECTED.
- Endpoints (11): `GET /api/money-accounts`, `GET /api/bank-lines` (cursor), `GET /api/bank-lines/{id}/candidates`,
  `POST /api/match-groups` (manual proposal), `GET /api/match-groups/{id}`, `POST /api/match-groups/claim-next`,
  `POST /api/match-groups/{id}/release`, `POST /api/match-groups/{id}/reverse`, `GET /api/bank-rules`,
  `POST /api/bank-rules` (create DRAFT or a new version), `POST /api/bank-rules/{id}/activate`,
  `GET /api/reconciliation-statement`.
- Screens: 11 Matching workbench (with lane D's connector lines), 12 Money accounts and bank rules, 13 Bank
  reconciliation statement. SSE topic `matching`.

### 5.7 disputes (lane C)
- Tables: `disputes.exception_item, claim, recovery, recovery_allocation` (plus `claim_line` if needed, documented).
- Exceptions (PRODUCT 4.3) deduplicated by evidence key; claimable capped by the liability rule; deadline =
  `platform_add_business_days(provider calendar, trigger_date, window)`. Detectors: DELIVERED_NOT_REMITTED,
  LOST_PARCEL, expiry (OPEN/IN_CLAIM past deadline -> EXPIRED + a WRITE_OFF approval request proposal), claim escalation.
- Claim: DRAFT -> SUBMITTED -> ACKNOWLEDGED -> RESPONDED -> SETTLED -> CLOSED, RESPONDED <-> NEGOTIATING, ESCALATED,
  WITHDRAWN. Exception: OPEN -> IN_CLAIM -> ACCEPTED | REJECTED | PARTIAL -> RECOVERED | WRITE_OFF_REQUESTED ->
  WRITTEN_OFF; OPEN | IN_CLAIM -> EXPIRED -> WRITE_OFF_REQUESTED; OPEN -> DISMISSED.
- Evidence pack: print-styled bilingual HTML (Java renders amounts, AWBs, dates; Latin or Arabic-Indic digits per
  document) and a CSV of cited statement rows, CSV-injection-escaped; both stored as documents; sending queues an EMAIL
  in the outbox with the CSV attached.
- Recoveries: credit note (auto-allocated only when equal to the accepted total), statement adjustment line, bank
  transfer, lump sum (largest remainder, approval). `recovery_allocation` running total never exceeds the claimable
  amount (CHECK, MZ007).
- Endpoints (12): `GET /api/exceptions` (cursor; `expiringWithinBusinessDays` filter), `POST /api/exceptions/{id}/dismiss`,
  `POST /api/exceptions/{id}/write-off-request`, `POST /api/claims`, `GET /api/claims`, `GET /api/claims/{id}`,
  `POST /api/claims/{id}/submit`, `POST /api/claims/{id}/acknowledge`, `POST /api/claims/{id}/recoveries`,
  `POST /api/claims/{id}/lines/{exceptionId}/accept-rejection`, `GET /api/claims/{id}/evidence-pack`,
  `GET /api/claims/{id}/evidence.csv`.
- Screens: 14 Exceptions (with the expiring queue), 15 Claim detail, 16 Evidence pack (print view).

### 5.8 reporting (lane C, built in the integration phase)
- No tables; `reporting.v_*` views over other modules' views; exports are documents with subject key
  `export:{target}:{entityId}:{period}:{version}` and a SHA-256 checksum.
- Endpoints (9): `GET /api/cockpit`, `GET /api/reports/waterfall`, `GET /api/reports/cash-at-courier-aging`,
  `GET /api/reports/statement-of-account`, `GET /api/reports/reconciliation-status`, `POST /api/exports`,
  `GET /api/exports`, `GET /api/exports/{id}` (with the tie-out), `GET /api/journal-feed` (cursor).
- Waterfall bands for a period: COD delivered -> fees -> remitted -> banked -> unexplained, plus exchanges and return
  pickups; the bands sum to the total (tested invariant).
- Generic summarized-journal CSV: one line per (journal date, account, open-item key prefix) per period; Finance-ops
  mode excludes bank-side journals (`BankLineMatched`, `BankLineCategorized`) and OPENING_BALANCE_CLEARING; the tie-out
  compares exported control totals with `ledger.fn_account_balances` movements.
- Screens: 2 Cockpit, 20 Reports hub, 22 Exports and journal feed.

## 6. Seed, generator and the R1 story

### 6.1 The story ("going live today")
Sahra Botanicals (fictional) sells skincare online in Egypt, mostly cash on delivery. It has used **Swift Courier**
for years and added **Nile Express** and the aggregator **ShipHub** (carriers **Lotus Riders** and **Canal Post**) on
1 November 2026, the day it chose as its Mizan cut-over. It is onboarding now: the business date is
**Wednesday 2 December 2026** (two business days after the last seeded month; Egypt's weekend is Friday-Saturday).
November's orders have been synced from the store, Nile Express's and ShipHub's November statements and the second
bank's MT940 are already in, and the go-live files are IMPORTED. The R1 tour finishes the onboarding.

| Item | Value |
|---|---|
| Entity | `EG01` "Sahra Botanicals Egypt (fictional)", FINANCE_OPS, EGP, Africa/Cairo, calendar `EG` |
| Cut-over / opening period | 2026-11-01 / `OPENING` 2026-10-01..2026-10-31 (OPEN until go-live posts, then CLOSED) |
| Regular periods | `2026-11` OPEN, `2026-12` OPEN |
| Business date | 2026-12-02 |
| Store connector | `SHOPIFY_MOCK` "Sahra store (Shopify-shaped mock)"; courier feed `COURIER_FEED_MOCK` |
| Money accounts | `PCB-EGP` "Pyramid Commercial Bank (fictional)" current account (Egyptian-bank XLSX, Arabic narrations); `DTB-EGP` "Delta Trust Bank (fictional)" (MT940) |
| Auto-approve ceiling (MATCH policy) | EGP 500,000.00 |
| Volumes | ~900 November orders (Swift 35%, Nile 40%, ShipHub 25%); ~150 reference-only orders open at cut-over (Swift only); about 6-10k postings after the tour |

| Provider | Kind | Layout | Cadence and remittance |
|---|---|---|---|
| Swift Courier (fictional), `SWIFT` | COURIER | Clean English CSV with a TOTAL footer row | Monthly statement (period = calendar month), remitted to PCB with the statement ref in the narration; contract expected lag 25 BD, grace 3 BD |
| Nile Express (fictional), `NILE` | COURIER | Arabic XLSX, one header row, summary block under the data | Twice weekly (Sun-Tue, Wed-Thu periods); combined transfers to PCB with no reference; lag 4 BD, grace 2 BD |
| ShipHub (fictional), `SHIPHUB` | AGGREGATOR (lines name `LOTUS` or `CANAL`) | English XLSX with a Carrier column | Weekly; remitted to DTB with reference; lag 5 BD, grace 2 BD |

### 6.2 What the seed contains (built through the real services, then frozen and cloned)
1. Platform data (V2 + seed builder): tenant, users and grants, entity, calendar, parties, connectors, approval
   policies, money accounts, contracts and rate cards, ACTIVE templates for every known layout (Swift CSV, Nile XLSX,
   ShipHub XLSX, PCB XLSX, MT940 built-in, Swift response CSV, go-live CSVs), bank rules (bank charges, own transfer
   PCB<->DTB, rent "booked in the system of record").
2. Reference-only orders (dated before cut-over, Swift) through the commerce backfill from the Shopify mock.
3. November webhooks replayed in timestamp order through `WebhookIntake` (signed exactly like HTTP deliveries):
   orders, fulfillments, courier status, COD changes. Includes exchanges, return pickups, partial deliveries, refusals
   with a refusal fee, one cash-collection order.
4. Go-live files uploaded through intake: `opening-tb.csv` (control accounts only: Cash at courier, Remittance in
   transit, Provider payable, the two bank accounts, offset Opening balance clearing) and `opening-items-*.csv` (Swift
   pending COD per AWB for every October delivery and the three older unremitted ones, Swift's September statement in
   transit (paid into PCB on 2 November), bank balances). State: IMPORTED (tie-outs not yet run).
5. Nile Express statements for 1-25 November (7 files) and ShipHub's weekly November statements, uploaded through intake
   and posted by settlement; DTB's November MT940 imported and auto-matched to ShipHub's remittances.
6. Detectors run as of 2026-12-02. Invariants checked; seed state READY; pool clones begin.

### 6.3 Sample files the tour uploads (stored as SAMPLE documents, listed at `GET /api/demo/files`)
| File | Tour step | Content |
|---|---|---|
| `swift-statement-2026-10.csv` | 5 | Swift's October statement: clears pre-go-live AWBs (all present in the go-live pending-COD export), zero UNKNOWN_SHIPMENT; omits the three "delivered not remitted" AWBs (delivered 4-8 Oct) |
| `nile-statement-2026-11-26.xlsx` | 6 | Nile's 26-30 Nov statement in its **new** layout: two-row merged Arabic headers, a summary sheet `ملخص`, Arabic-Indic digits in the amount columns, dates as dd/mm/yyyy text, negatives in parentheses. Planted: one legitimate COD edit, one partial delivery, one refusal fee (no exceptions); one SHORT_COLLECTION; two FEE_OVERCHARGE lines |
| `swift-statement-2026-10-rev2.csv` | 7 | Corrected re-issue of the October statement (same business key): two fee corrections, one AWB added (it was in the pending-COD export), one AWB amount changed |
| `pcb-statement-2026-11.xlsx` | 8 | PCB's November statement (Egyptian-bank style, Arabic narrations, opening balance = cut-over balance): Swift October remittance (exact ref, corrected net); one credit = 3 Nile remittances (unique subset); one credit equal to two Nile statements with identical nets (ambiguous, waits in review); one Nile credit with a typo narration and a value date outside tolerance (the leftover for step 9); bank charges; rent (system of record); own transfer to DTB |
| `swift-claim-response.csv` | 11 | Swift's answer to the claim: two ACCEPTED (full COD), one REJECTED with reason `RTS-CONFIRMED` |

Planted pre-tour exception: one Nile FEE_OVERCHARGE (from a pre-posted November statement) whose claim deadline falls
1-5 business days after 2026-12-02, so it shows in the expiring queue and EXPIRES after "Advance 10 business days".

### 6.4 Generator (`app.mizan.seed.generator`, pure Java, no Spring, no DB)
- `GeneratorConfig` (seed `20261101`, volumes, date range Aug-Nov 2026, held-out flag for R3 evals) ->
  `GeneratedWorld` (parties, products and costs, orders, shipments with COD histories and status timelines, webhook
  events, statements per provider, bank lines, go-live files, labels).
- Writers render each provider layout to bytes deterministically (fixed POI document properties and timestamps, so the
  same seed gives byte-identical files and SHA-256 dedupe is testable).
- `labels.json`: ground truth for every planted anomaly (type, evidence key, AWB, statement, expected amounts), used by
  detector tests now and by R3's evals (with the held-out configuration).
- Self-checks (unit tests): statements foot; nets equal COD minus fees; the subset-sum credit has exactly one solution
  among the candidates in its date window (brute force) and the ambiguous credit exactly two; go-live items tie to the
  opening trial balance; every Nile/ShipHub AWB exists in November's shipments.

## 7. Web (lane D owns the shell, design system and kit)

- Routes: `/` landing (persona picker, "Open the demo"), `/app/*` back office, `/portal/*` placeholder until R2a,
  `/proof` (minimal in R1, complete in R3; see "Proof page" below). Back-office routes (screen numbers from PRODUCT 10.4): `/app` cockpit (2), `/app/approvals` (3),
  `/app/go-live` (4), `/app/orders`, `/app/orders/:id` (5, 6), `/app/imports` (7), `/app/imports/:id/map` (8),
  `/app/statements/:id` (9), `/app/providers` (10), `/app/workbench` (11), `/app/money-accounts` (12),
  `/app/reconciliation` (13), `/app/exceptions` (14), `/app/claims/:id` (15), `/app/claims/:id/evidence` (16, print),
  `/app/accounts` (17), `/app/journals`, `/app/journals/:id` (18), `/app/trial-balance` (19), `/app/reports` (20),
  `/app/posting-rules` (21), `/app/exports` (22), `/app/settings` (23), `/app/users` (24), `/app/audit` (25),
  `/app/integrations` (26).
- Each feature folder `web/src/features/<feature>/` exports `routes.tsx` (route objects), `messages.ts` (i18n catalog
  keys, English) and its pages; the shell's router and nav import every feature's `routes.tsx`, so a lane never edits a
  shared file. Navigation entries carry the permission that shows them.
- API access: `web/src/api/schema.d.ts` generated from `web/src/api/openapi.json` (`npm run gen:api`), and a typed
  fetch wrapper in `web/src/lib/api.ts` (CSRF header, `X-Mizan-Session`, `X-Mizan-Entity`, problem+json errors,
  `If-Match`, `Idempotency-Key`). Server state with TanStack Query; SSE via the ported events client.
- Design: Mizan's own look, finance-grade monochrome (graphite text on off-white paper-free surfaces, hairline
  borders, dense tables), **one money accent** (a deep green used only for money-positive emphasis, primary actions and
  focus), tabular numerals everywhere (`font-variant-numeric: tabular-nums`), Geist for Latin UI, IBM Plex Sans Arabic
  for Arabic data, `dir="auto"` on data cells. Status chips always pair an icon with text. Not the default shadcn look,
  not Sanf's warm paper look.
- Kit (in `web/src/components/kit/`): `DataTable` (virtualized, keyboard navigation, cursor pagination, sticky header,
  column alignment for numbers), `MoneyCell`/`Money` (minor units + currency, screen-reader text with the currency),
  `StatusChip`, `Drawer`, `PageHeader`, `KeyValue`, `EmptyState`, `ProblemAlert`, `ConfirmDialog`, `PrintLayout`
  (lang=en|ar|bilingual), `BusinessDate`, `Cmd-K` palette, and three complex widgets: `SpreadsheetGrid` (mapper:
  cells, merged regions, column selection, header-row picking), `ConnectorLines` (SVG lines between rows of two lists,
  keyboard-accessible), `Waterfall` (bands that sum to the total, reduced-motion aware).
- Header: entity, business date with "Simulated data" badge, persona switcher (same sandbox), "Reset demo", and for
  the admin the "Advance N business days" control.
- Accessibility: WCAG 2.2 AA; axe checks in the tours on the cockpit, workbench, mapper and approvals.
- Test ids: `data-testid` values are kebab-case `<feature>-<element>[-<qualifier>]` (for example `golive-run-tieouts`,
  `workbench-claim-next`, `imports-upload-input`, `approvals-approve-<requestId>` only where a list needs ids). Each
  feature lists the ids the R1 tour needs in `web/src/features/<feature>/TESTIDS.md` with the tour step that uses them.
  The shell's own ids belong to the design lane and keep the names the shell shipped with: `current-persona`,
  `switch-persona-<key>`, `business-date`, `advance-clock` (+ `advance-clock-dialog`, `advance-clock-days`,
  `advance-clock-submit`), `reset-demo` (+ `reset-demo-confirm`), `tenant-badge` ("Simulated data"), `entity-name`,
  `nav-<id>` (docs/spec/design.md). Status chips carry the API code in `data-state`; `Money` carries `data-minor` and
  `data-currency`.

## 8. Tests required for the R1 exit (owner lane in brackets)

- Unit: money and allocation [P]; business-day arithmetic in Java vs SQL on 2 years of dates [P]; posting-rule parsing
  and evaluation per event type [A]; template DSL, CSV/XLSX/MT940 parsers with golden files, Arabic canonicalization
  [B]; rate-card pricing and rounding, COD-change-aware collection check [C]; subset-sum vs brute force on random small
  sets, ambiguity detection, time budget at the cap [C]; claim windows and caps, largest remainder [C]; generator
  self-checks [G]; one state-machine test per state machine replaying the tour's transitions [each lane].
- Model-based ledger tests [A]: 1,000 seeded random sequences (post, reverse, repost by generation, late events into
  closed periods, FX lines with USD and KWD, revaluation + day-1 reversal) against a Java reference ledger; on failure
  the seed is printed.
- Integration (Testcontainers): `RowLevelSecurityIT` (every relation the app role can read, section 2.3, writing
  `rls-coverage.json`), `EntityIsolationIT` and `PrincipalIsolationIT` (staff, portal, system, missing principal) [P];
  `AuthModeIT` (prod: persona routes 404, personas enabled in prod fail startup) and `MetaAiIT` (`off`, and startup
  fails for another mode without a provider) [P]; `RequestThreadsCannotCloneIT` [P]; `ModuleFlagsIT` [P];
  `ApprovalsIT` incl. SoD triggers [P]; `LedgerInvariantsIT` incl. break-the-guard (drop the balance trigger in a scratch
  schema copy and prove `GET /api/invariants` reports the violation) [A]; `ConcurrencyIT` on virtual threads: N parallel
  approvers on one match (exactly one wins), duplicate webhook deliveries in parallel (one business event), parallel
  allocations to one open item (never over-cleared), parallel posting workers (gapless numbers after numbering) [A, B,
  C share one class in `app.mizan.ConcurrencyIT`, written in the integration phase]; per-module ITs [each lane].
- Architecture: `ModularityTest` (`ApplicationModules.verify()`), `SqlContractTest` [P].
- `OpenApiContractIT` writes `web/src/api/openapi.json` [P].
- Web: vitest for the kit and for each feature's logic; Playwright tour `e2e/tours/r1-cod-order-to-cash.spec.ts` with
  axe checks [integration phase].
- `scripts/restore-drill.sh`: `pg_dump` the running stack, restore into a scratch database in the same container, run
  the invariant queries, drop the scratch database [integration phase].
- Day-1 spikes (PRODUCT 11), each a test tagged `spike` writing a stamped artifact to `backend/target/artifacts/`:
  (a) set-based posting, at least 5,000 postings/s with triggers and open items [A]; (b) seed build + clone, clone at
  most 10 s [integration]; (c) the hard layout parses through its mapped template and passes the oracle [B];
  (d) subset-sum at the candidate cap within 200 ms and in agreement with brute force [C]. A missed target is reported
  as measured, never tuned away silently.
- `scripts/proof-artifacts.sh` [integration phase] collects the stamped artifacts (test counts from the Surefire,
  Failsafe, vitest and Playwright reports; `rls-coverage.json`; the spikes; the seed's invariant results) into
  `web/public/proof/proof.json` with a stamp `{commit: git hash or "uncommitted", date, os, cpus, memoryGb, java, node}`.

### 8.1 Proof page, minimal (R1)
- Route `/proof`, public, linked from the landing page. It renders only `proof.json` (no hard-coded number) and the
  visitor's own sandbox invariants when signed in (`GET /api/invariants`, live).
- Sections: invariant gauges (each check with its violation count, green at zero, from the seed artifact and live for
  the sandbox); RLS coverage (relations readable by the app role by kind, covered, exceptions with reasons, uncovered =
  0); test counts (backend unit and integration, web unit, Playwright tours: passed / total, with the stamp); the four
  day-1 spikes (target, measured, pass or miss). Each tile names the artifact file it came from.
- Not in R1: benchmarks beyond the spikes, detector metrics, evals, AI spend and the month-end rush (R3).
- `web/public/proof/proof.json` (written only by `scripts/proof-artifacts.sh`; the web app ships a placeholder whose
  `stamp.generated` is false and renders "No artifacts yet" instead of numbers):

```json
{
  "stamp": {"generated": true, "commit": "uncommitted", "date": "2026-12-14T20:00:00Z", "os": "Windows 11",
            "cpus": 20, "memoryGb": 31.4, "java": "25.0.4", "node": "24.x"},
  "invariants": {"source": "seed tenant, after the build (artifact invariants-seed.json)",
                 "checks": [{"id": "journals_balance", "label": "Every journal balances", "violations": 0}]},
  "rls": {"source": "rls-coverage.json", "readable": {"table": 0, "partition": 0, "view": 0, "matview": 0, "foreign": 0},
          "covered": 0, "exceptions": [{"relation": "public.job", "reason": "cross-tenant queue"}], "uncovered": []},
  "tests": {"backendUnit": {"passed": 0, "total": 0}, "backendIntegration": {"passed": 0, "total": 0},
            "webUnit": {"passed": 0, "total": 0}, "tours": {"passed": 0, "total": 0}},
  "spikes": [{"id": "a", "name": "Set-based posting", "target": ">= 5,000 postings/s", "measured": 0,
              "unit": "postings/s", "pass": true, "artifact": "spike-a-posting.json"}]
}
```

## 9. How the lanes build (agent protocol)

See `docs/spec/lanes.md` for the exact commands. In short: each lane works on its own copy of `backend/` under
`.lanes/<lane>/backend` (so a half-written module never breaks another lane's compile), edits only the paths it owns,
runs its own unit tests and ITs there, and copies its owned paths back when green. Web work happens in place, inside
the lane's own `web/src/features/<feature>/` folders. Shared files (pom, `application.yaml`, platform code, router,
kit) change only in the platform lane, the design lane or the integration phase.

## 10. R1 tour ownership

| Step | Owner lanes |
|---|---|
| 1 AI off (`/api/meta/ai`, no `data-ai-control`), landing, open demo, accountant | D, P |
| 2 go-live tie-outs, submit, approve, opening journal, period closes | A, P (approvals) |
| 3 cockpit = report API | integration (reporting) |
| 4 money journey; exchange and return pickup in the waterfall | B (commerce), integration |
| 5 known layout, auto template, zero UNKNOWN_SHIPMENT, duplicate upload | B (intake), C (settlement) |
| 6 hard layout, mapper, oracle, activate, exceptions | B (intake), D (grid), C (settlement) |
| 7 re-issue diff, only the difference posts | B, C |
| 8 bank XLSX, SSE progress, subset-sum with connector lines, ambiguous case | C (banking), D (lines) |
| 9 manual proposal, approve disabled, FM claims and approves with keyboard | C, P (approvals) |
| 10 claim, caps, evidence pack, CSV safety, outbox, acknowledgement | C (disputes), P (outbox) |
| 11 response file, credit note auto-allocation, accept rejection, CLOSED | C, B (intake) |
| 12 advance 10 BD, exception EXPIRED, write-off proposal | P (clock), C |
| 13 export with tie-out, bank-side excluded | integration (reporting) |
| 14 TB balances, invariants zero, gap dropped exactly, minimal Proof page | A, integration |
| 15 reset demo shows seed values and date | P |

## 11. R2 and R3 (both built)

R2 is specified in `docs/spec/r2-integration.md` (binding cross-spec decisions) and `docs/spec/r2a.md`, `r2b.md`,
`r2c.md`; the decisions taken while building are in `docs/spec/r2-*-notes.md`, the review in
`docs/spec/r2-review-findings.md`, and ADR-016 to ADR-018 record the payment controls, local accounts and settlement
rules. Tours, gate and counts: section 14.

- **R2a** payables (bill, bill_line, payment_run, payment), party_bank_account, e_invoice_document (received), portal
  (`/portal`, audience `portal`, party fence policies), customer_refund, cash box and own riders, card statements,
  payroll import, local auth + TOTP step-up, delegation, reminders, scorecards, leakage report, courier balance tie-out,
  supplier and employee statements of account. Tour `e2e/tours/r2a-pay-and-spend.spec.ts`.
- **R2b** close (close_task, recurring_journal), VAT return (vat_return), fee-invoice tie-out, output-document
  coverage, FX revaluation, inventory true-up, financial statements, Zoho Books export template, daily flash, audit hash
  chain, ruleset editor and simulation. Tour `r2b-tax-and-close.spec.ts`.
- **R2c** KSA entity (Salla-shaped wallet, UBL 2.1, QR), marketplace statement, card gateway payouts, treasury
  forecast (forecast_run), profitability (order_margin), landed cost. Tour `r2c-cash-and-margin.spec.ts`.
- **R3** AI gateway (ai_call, ai_trace_event) per `_shared/AI_GATEWAY_SPEC.md` with modes live/mock/off and the tenant
  flag; feature A (template draft for a never-seen layout) and feature B (leftover match suggestions), both with their
  manual paths; the complete Proof page; AI-off matrix; landing polish. Tour `r3-smart-features-and-proof.spec.ts`.

## 14. Deliberate deviations from PRODUCT.md (kept honest in the README)

Counted at the R3 gate (28 December 2026) from the code: **65 tables** (R3 added the 2 of the `ai` schema), **69 views**,
**159 REST operations** (R3 added 5) plus the same 2 SSE streams, **71 screens** (R3 added `/app/ai`).

Counted at the R2 gate (22 December 2026) from the code: **63 tables** (44 business: ledger 8, posting 1, tax 3, commerce 7,
intake 4, settlement 3, banking 5, disputes 5, payables 4, close 2, treasury 1, profit 1, reporting 0; 19 platform; 0 AI;
R2 added exactly the 12 of PRODUCT 10.2) and **66 contract views**; **154 REST operations** under `/api` plus the same
**2 SSE streams**; **70 screens** from the router (58 in the shell, 5 portal, 3 public, 4 print views).

Counted at the R1 gate (16 December 2026) from the code, not estimated: **51 tables** (33 business, 18 platform, 0 AI;
from `backend/target/artifacts/schema-inventory.json`) and 33 contract views; **102 REST operations** under `/api` plus
**2 SSE streams** (`/api/events`, `/api/meta/sse-check`) from the OpenAPI document; **33 screens** from the router (28
in the shell, 3 public, 2 print views; the portal placeholder and `/dev/skeleton` not counted; the plan said 26).

| PRODUCT.md says | This build does | Why |
|---|---|---|
| R1 seed: 4 months, ~6k orders, ~90 statements, ~40k postings | November posted (~900 orders), Aug-Oct reference-only orders open at cut-over, ~15 statements, about 6-10k postings | The R1 tour starts at go-live (step 2), so nothing before the cut-over can be posted; the generator still renders all four months of files for benchmarks |
| Clone ids remapped with UUIDv5 | `md5(old || target)` cast to uuid (a name-based, UUIDv3-style remap) | Postgres has no built-in SHA-1 uuid function; determinism is what the design needs |
| Table inventory R1 = 45 | 51 counted at the R1 gate (33 business, 18 platform, 0 AI; `schema-inventory.json`). The 50 planned here plus `public.platform_portal_table`, the registry of tables that carry the portal fence (section 2). The 50 planned: adds `settlement.settlement_line` (per-line settlement result), `banking.bank_line` (bank-side working state of a statement line), `disputes.claim_line` (a claim's lines and their responses), `commerce.shipment_line` (delivered quantity per order line) and `public.tenant_clone_step` (the clone registry, ADR-009) | Each per-line result is owned by the module that computes it; storing it in intake's or another module's rows would cross the module boundary (SPEC 4.1). The clone registry lets every module register its own copy steps. R2 adds no table beyond PRODUCT 10.2's twelve |
| `work_item` carries external side effects only | It also carries one wake-up item per tenant for the posting worker (`ledger.post-events`, enqueued once) | Reuses the proven cross-tenant claim of the job queue instead of a second poller that would need cross-tenant reads |
| Endpoint budget R1 about 81 | 102 REST operations plus 2 SSE streams, counted from the OpenAPI file at the R1 gate (16 December 2026) | Kept one endpoint per command; the extra ones are the demo files, the claim lease and the business-event view |
| r2b 3.4: report-line catalog under `app/mizan/reporting/lines` | Classpath `reporting/lines/EG-v1.json` (REP R-D1) | Resources sit by module name like `postingrules/` and `close/templates/`; same content |
| r2a 5.2: a bill's allocated total counts the discount separately | An allocation is gross of its discount; prepayments covering a bill completely are settled only when the bill names them (ADR-018) | The two rules of the spec disagreed; one amount per closed open item |
| r2a 6.1: invitations through the outbox | The outbox stores the mail without the link; the link goes to a server-side spool directory (ADR-017) | Every back-office user reads the outbox |
| Uploads accept GIF and WEBP images | 415 `unsupported_image_type`; JPEG and PNG up to 40 megapixels | Their metadata could not be removed |
| Stack ready in 3 minutes after `down -v` | 4m46s at the R2 gate | The R2 story is seeded through the real API on a shared PC |
| r3 D10: `app.ai.mode` defaults to `auto` | It defaults to `off` everywhere; compose passes `APP_AI_MODE` through (ADR-014) | AI is opt-in, replayed or live |
| SPEC module table: ai owns `pages/ProofPage` | The Proof page stays in `features/proof` (reporting) | `lanes.md` is later |
| PRODUCT 5.2: Proof shows cost per approved suggestion | Cost per correct suggestion in the held-out eval, labelled as standing in for it; missing until a live eval runs | Evals have no human approver |
| PRODUCT 5.3: AI budget per tenant | Budgets are configuration, shown read-only; only the tenant switch is editable | No third AI table |
| PRODUCT 5.1: the template shows its own AI cost | The mapper banner reads it from `GET /api/ai/calls?correlationId=`; the template carries only the correlation id | Intake does not read `ai` tables |
| AI_GATEWAY_SPEC 7: topic `trace.<correlationId>` carrying each event | One declared topic `ai-trace` with correlation id, sequence number and kind; the content is read through the entity-scoped GET (ADR-021) | `EventHub` serves declared topics only, and a topic reaches readers of every entity |
| r3 3.6: a call without a price costs nothing | Its cost is unknown (null), totals over it are unknown, and budgets charge an upper bound (ADR-019) | A missing number must stay missing; a budget must fail closed |
| One lease of 5 minutes for every job | A handler may name its own; AI jobs and the rush do (ADR-020) | A slow model call was started and paid twice |
| r3 4.6: `V49_9` columns | Adds `import_file.ai_draft_provenance` too | Backs `aiDraft.provenance` without reading the `ai` schema |
| r3 6.2: a rule replaces feature B when its coverage is within 0.05 at equal or better precision | Undecided: no live eval has run. Measured rule baseline on held-out: coverage 48/60, precision 48/48. B stays off by default in `application.yaml`; compose turns it on for the badged replay | B must cover more than 51/60 or be more precise |
| r3 8.3, 8.5: scale pack (12 months, 600k orders) and the forecast backtest on it | Not built. Benchmarks run on the demo seed; items whose target needs the scale pack carry no verdict, unmeasured ones read "missing" | Cut for time |
| r3 8.2: rush section `scale` | `profile` and `summary`, always the tour profile (600 orders) | A tour-size run must not read as a scale run |
| r3 12: `deploy/hosted/` | The hosted settings and guards live in the existing `deploy/` files | One deploy folder |
| r2a 6.1: Argon2id password hashes (local auth) | PBKDF2-HMAC-SHA256 with a format prefix (D-PL2) | No new crypto dependency in R2; the prefix lets Argon2id be added later without a rehash migration |

### 6.5 EG business calendar (seed data, every date marked "verify per client")
Weekend Friday and Saturday. Holidays 2026: 01-07, 01-25, 03-20, 03-21, 03-22, 04-12, 04-13, 04-25, 05-01, 05-26,
05-27, 05-28, 05-29, 06-16, 06-30, 07-23, 08-25, 10-06. Holidays 2027: 01-07, 01-25, 03-09, 03-10, 03-11, 04-25,
05-01, 05-02, 05-16, 05-17, 05-18, 05-19, 06-06, 06-30, 07-23, 08-15, 10-06. (Lunar dates are estimates.) The generator
uses the same list, so lags and windows agree with the database's business-day functions.

### 5.5a Provider contract terms (`settlement.provider_contract.terms`, also the generator's `seed/contracts/*.json`)

```json
{
  "currency": "EGP",
  "zones": {"CAIRO": ["Cairo", "Giza"], "ALEX": ["Alexandria"], "DELTA": ["Dakahlia", "Gharbia", "Sharqia", "Qalyubia", "Monufia", "Beheira"], "CANAL": ["Port Said", "Ismailia", "Suez"], "UPPER": ["Minya", "Asyut", "Sohag", "Qena", "Luxor", "Aswan"]},
  "rateCard": [{"zone": "CAIRO", "maxGrams": 1000, "service": "STANDARD", "feeType": "DELIVERY", "amountMinor": 4500}],
  "extraKgMinor": 500,
  "codFee": {"rateBp": 100, "minMinor": 500, "maxMinor": 5000},
  "returnFeeMinor": 2500,
  "refusalFee": {"merchantMinor": 2500, "customerMinor": 5000},
  "vatRateBp": 1400,
  "rounding": {"mode": "HALF_UP", "level": "LINE"},
  "tolerance": {"minor": 100, "bp": 0},
  "payout": {"cadence": "MONTHLY", "minimumMinor": 0},
  "lag": {"expectedBd": 25, "graceBd": 3},
  "claimWindowsBd": {"DELIVERED_NOT_REMITTED": 60, "SHORT_COLLECTION": 20, "FEE_OVERCHARGE": 20, "DUPLICATE_CHARGE": 30, "STATUS_CONFLICT": 20, "WEIGHT_BAND_DISPUTE": 20, "SHORT_REMITTANCE": 20, "LOST_PARCEL": 30, "STATEMENT_DOES_NOT_FOOT": 20},
  "liability": {"DEFAULT": {"rule": "FULL_EXPOSURE"}, "LOST_PARCEL": {"rule": "DECLARED_VALUE_CAPPED", "capMinor": 300000}},
  "responseTimeBd": 10
}
```
`rateCard` rows become `rate_card_line` rows (zone x weight band x service x fee type). An aggregator's contract has no
rate card of its own for carrier lines: each carrier (`LOTUS`, `CANAL`) has its own contract, and the aggregator's
contract adds its `aggregatorFeeMinor` per parcel. Fees on a line = delivery (zone, weight) + COD fee (on collected
COD, clamped) + return/refusal fees where they apply, each with VAT at `vatRateBp`, rounded per `rounding`.
