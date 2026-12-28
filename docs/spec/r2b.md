# R2b contract: tax and close

Status: contract for the R2b build (PRODUCT section 11, milestone R2b). Inputs: `docs/SPEC.md` (v1), `docs/PRODUCT.md`
(v2) sections 2-11, `docs/spec/platform.md`, `docs/spec/ledger.md`, `docs/spec/generator.md`, the ADRs, the landed R1
contracts (`backend/src/main/java/app/mizan/**` API packages, `db/migration`) and `docs/spec/r2-integration.md`, which
decides every question shared with R2a, R2c and R3 and wins over this file where they differ (below PRODUCT, SPEC, the
ADRs and R1). R2b starts when the R1 gate is green.
Everything in SPEC 1.2, 2.x and 4.1 applies unchanged: money is `long` minor units with an ISO currency (DTO fields
`...Minor` plus a `currency` sibling, SPEC 2.1); business dates come from `AppClock.today()` / the bind `:today`;
`JdbcClient` and records, no JPA in modules; problem+json with stable codes; ADR-013 isolation (tenant, entity, portal
fence); other schemas only through `v_*` views and `fn_*` functions; writes into another module only through its Java
API, a job, `BusinessEvents.submit` or a platform SPI. Web requests bind `STAFF` with the JWT `ents` claim and pick an
entity with the `X-Mizan-Entity` header; jobs (`public.work_item`, run by `JobRunner`), schedulers, seed builders and
startup code bind `SYSTEM` with every entity through `EntityScope.runWithAll`. AI is off in R2 (ADR-014). Words in `code` font are
the contract: builders use them as written. Section 14 lists the decisions taken where PRODUCT left room.

Milestone tour: `e2e/tours/r2b-tax-and-close.spec.ts` (PRODUCT's name; SPEC 11's outline name `r2b-close-and-vat` is
superseded).

## 0. Ground rules for this milestone

- **Build independence.** R2b's modules build and test without R2a and R2c: no R2b migration references an R2a or
  R2c SQL object except where section 2.3 says how (one shared tax table), module tests insert upstream rows directly
  (SPEC 4.1), and SQL that reads an R2a view is guarded with `to_regclass(...) is null` -> `NOT_APPLICABLE`. The
  **tour** needs R2a merged (step 3: the card ad charge and the TAX payment; step 7: step-up), so the R2b gate runs
  after the R2a gate.
- **Fresh databases only.** Every gate starts from `down -v`, and Testcontainers starts empty, so R1-module changes are
  plain additive migrations at point versions inside the owning module's range (section 2.5). No backfill is written:
  the R2 seed is rebuilt from scratch by the R2 code.
- **Migration versions** (r2-integration 1). close `V130`-`V131`; tax `V125`-`V127` (R2a `V120`-`V124`, R2c `V128`);
  platform `V164`-`V165` (R2a `V160`-`V163`, R3 `V166`, R2c `V168`-`V169`). Changes to R1 modules are point versions
  `_5` on the last number of the owning module's R1 range: `V19_5` ledger, `V24_5` postingrules, `V39_5` commerce,
  `V49_5` intake, `V89_5` reporting (R2a uses `_3`, R2c `_7`, R3 `_9`, so the milestones' changes to one R1 module
  apply in milestone order). `spring.flyway.out-of-order=false`. Clone ordinals: close `13000` and `13010`; tax
  `12100` (`vat_return`); `12000` (`e_invoice_document`) is R2a's (section 2.3).
- **SQLSTATEs.** R2b's block is `MZ020`-`MZ029` (R2a `MZ010`-`MZ019`, R2c `MZ030`-`MZ039`; section 2.6). The
  database message is never echoed (SPEC 2.5).
- **Clones.** Every new table has a clone step that remaps every uuid column with `remap_id`, including the uuids
  inside jsonb: `close_task.last_check_evidence[*].id`, `close_task.data.snapshotStatementId`,
  `close_task.data.approvalRequestId`, `vat_return.coverage_resolutions[*].resolvedBy`. Recurring-journal lines and
  the return lock snapshot carry account, entity and authority codes, never uuids, so a clone's snapshot hash still
  verifies. New business-event keys carry entity and period codes instead of uuids (R1's clone remaps only keys of
  the form `Type:<uuid>`, `ledger_clone_remap_key`).
- **Portal.** No R2b table is portal-readable. R2a's `V9_3` makes `platform_enable_rls` deny portal principals by
  default and runs before every R2 table, so R2b tables are DENY without any call: R2b makes no
  `platform_enable_portal_fence` call and registers nothing in `platform_portal_table` (r2-integration 4.3).
  `PrincipalIsolationIT` asserts zero rows for a portal session on every R2b relation.
- **Approvals.** Every decision goes through R1's `POST /api/approval-requests/{id}/decisions`; R2b adds no decision
  endpoint. Requests with an amount use `Approvals.open`; requests without one (CLOSE_WAIVER, PERIOD_REOPEN,
  RULESET_ACTIVATION) use `Approvals.openForReview`, which never auto-approves. A maker deciding their own request
  answers 409 `segregation_of_duties` with `rule` `maker_cannot_decide` (R1 `ApprovalService`); other refusals of the
  same person are 409 `segregation_of_duties` with their own `rule`.
- **Problems.** A missing `If-Match` answers 428 `if_match_required`, a stale one 412 `stale_version`.

## 1. Scope

### 1.1 In R2b

| # | Feature | PRODUCT | Owner module |
|---|---|---|---|
| 1 | Period close: close template, close tasks (checklist with BD+n deadlines), 12 auto-checks, procedures (accruals, FX revaluation, inventory true-up), soft close, close, reopen (latest CLOSED only, owner approval with step-up, entity advisory lock), re-close recomputing frozen balances | 3 (module 12), 4.6, 4.7 | close (new), ledger |
| 2 | Late-posting rules for SOFT_CLOSED and REOPENED periods, `original_period_id`, late-postings report | 4.6 | ledger, close |
| 3 | Manual journals (R1's ADJUSTMENT kind) with maker-checker (needed by close and by tour step 6) | 2 (roles), 4.6 | ledger |
| 4 | Recurring journals: rent, subscriptions (any currency), depreciation (Books mode); auto-reversing accruals; expected courier-fee accrual priced from rate cards | 4.6 step 3 | close, settlement |
| 5 | FX revaluation with functional-only REVALUATION lines and day-1 reversal | 4.7 | close, postingrules |
| 6 | Inventory true-up from an imported STOCK_SNAPSHOT, variance under approval | 4.6 step 5 | close, intake, commerce (view) |
| 7 | Tax coding on postings (code, role, evidence key) written by the posting rules | 3 (module 9) | ledger, postingrules |
| 8 | EG VAT return: build, review, lock (snapshot, hash, watermark, settlement journal, TAX payment request), file with a typed reference; drill-down box -> tax code -> posting -> source | 4.6 step 8, 7 | tax |
| 9 | Reverse charge in the return (EG-RC-14 output and input sides) | 3, 4.4 | tax (postings come from R2a) |
| 10 | Withholding settlement per Form 41 quarter through a WHT return and a TAX payment | 4.6 step 9 | tax |
| 11 | Fee-invoice tie-out: provider fee invoice (ETA received document) vs fees on statements, VAT moved from pending to recoverable; FEE_INVOICE_MISMATCH exception | 4.6 step 6 | tax, disputes |
| 12 | Output-document coverage: EG from ETA Sent documents and the e-receipt CSV, KSA from R2c's `commerce.v_issued_document_ref` (r2-integration 4.5); detectors DELIVERED_WITHOUT_DOCUMENT, RETURN_WITHOUT_CREDIT_DOCUMENT, DOCUMENT_WITHOUT_ORDER, AMOUNT_MISMATCH; resolutions; report "VAT return vs authority documents" | 4.6 step 7, 6 | tax, intake |
| 13 | Financial statements for Books mode: P&L and balance sheet with comparatives, cash flow (indirect), print views `lang=en`, `ar` or `bilingual` | 7 | reporting |
| 14 | Zoho Books journal export template behind an export-template SPI | 6, 7 | reporting |
| 15 | Daily finance flash (one typed endpoint, one query per tile) with an email subscription kept as the entity setting `dailyFlash.recipientUserIds` (r2-integration 7.1, b X2; section 14 decision 27) | 7 | reporting, platform |
| 16 | Audit hash chain: asynchronous chainer, column-level grants, set-once trigger, verify endpoint with the unchained tail | 8.3 | platform |
| 17 | Posting-ruleset editor and simulation (TB diff), FM proposes and owner approves (RULESET_ACTIVATION), effective-dated, automatic repost of open periods, closed periods never repost | 3 (module 2), 8.2, 8.5 | postingrules |
| 18 | Books mode for an entity: mode chosen before go-live, full trial balance at go-live, Books-only endpoints | 4.5, 11 | ledger, platform |
| 19 | camt.053 bank statement import (cut-order item 1: cut first) | 6, 11 | intake |
| 20 | Demo scenario seed `month-end` (the R2b tour's preconditions) and generator files | 11, SPEC 6 | seed, generator, platform |

### 1.2 Not in R2b

- Payables, payments, the portal, card statements, step-up TOTP itself, received ETA documents as draft bills,
  supplier and employee statements: R2a. R2b relies on R2a for the TAX payment row, the reverse-charged card line and
  step-up (section 13.3 lists the exact needs).
- KSA (UBL, QR, Salla references and the `commerce.v_issued_document_ref` view that R2b's coverage reads), treasury,
  profitability, landed cost: R2c. A KSA VAT box map: not in R2 (section 11.9).
- Issuing e-invoices or e-receipts, filing a return, any live authority API: never (PRODUCT 6).
- Chart mapping of an old chart at go-live (PRODUCT 4.5 step 2): not built; the full TB is imported in EG chart codes.
- Report builder, budget vs actual, consolidation and eliminations: never.
- Email delivery: the daily flash goes to the simulated outbox only.

### 1.3 Cut order inside R2b (PRODUCT 10.5, first cut first)

camt.053; the cash-flow statement; daily-flash email subscriptions (the flash page stays); the inventory true-up
(the check then reports `NOT_APPLICABLE`); the audit hash chain (append-only stays). Never cut: DB-enforced period
locks, late postings, the VAT return lock with its settlement journal.

## 2. Schemas and tables

Common to every new table: `id uuid primary key` (UUIDv7 from Java), `tenant_id uuid not null references tenant (id)
on delete cascade`, `entity_id uuid not null references legal_entity (id)`, `select platform_enable_rls(...)`,
`select platform_enable_entity_rls(...)` (portal DENY comes from R2a's `V9_3`, section 0). Timestamps
(`created_at`, `*_at`) are set from Java (`AppClock.instant()`), never with `now()` (R2b's choice; SqlContractTest allows a DDL
`default now()` but forbids the clock in SQL bodies); business dates
(`*_on`) come from `:today`. References into another module's schema are plain `uuid` columns (SPEC 1.2 rule 2).
Each module schema gets `grant usage on schema <s> to mizan_app` and its own default privileges (platform.md 2).

### 2.1 Schema `close` (module `app.mizan.close`)

Migrations: `V130__close_schema.sql` (schema, grants, the two tables, triggers, RLS, clone steps),
`V131__close_contract.sql` (views and functions of section 3.3).

**`close.close_task`**: one row per (entity, period, template task).

| Column | Type | Notes |
|---|---|---|
| `period_id` | `uuid not null` | `ledger.v_fiscal_period.id` |
| `period_code` | `text not null` | `'2026-11'` |
| `task_key` | `text not null` | template key, e.g. `check.bank_reconciled`, `procedure.accruals`, `manual.vat_return_locked` |
| `kind` | `text not null` | `CHECK`, `PROCEDURE`, `MANUAL` |
| `check_key` | `text null` | one of section 3.3's check keys, set iff `kind = 'CHECK'` |
| `procedure` | `text null` | `ACCRUALS`, `FX_REVALUATION`, `INVENTORY_TRUE_UP`, set iff `kind = 'PROCEDURE'` |
| `name_en`, `name_ar` | `text not null` | from the template |
| `ordinal` | `int not null` | display order |
| `required` | `boolean not null` | required tasks gate CLOSED |
| `severity` | `text not null` | `BLOCKING`, `INFO` (INFO checks never gate) |
| `due_on` | `date not null` | `platform_add_business_days(entity calendar, period end, dueBd)` |
| `owner_role` | `text not null` | `Role` key, display only |
| `state` | `text not null default 'NOT_STARTED'` | `NOT_STARTED`, `IN_PROGRESS`, `DONE`, `BLOCKED`, `WAIVED` |
| `last_check_status` | `text null` | `PASS`, `FAIL`, `WARN`, `PENDING`, `NOT_APPLICABLE` |
| `last_check_violations` | `bigint null` | |
| `last_check_evidence` | `jsonb null` | at most 50 evidence rows `{kind, id, label, amountMinor?}`; `kind` is `BANK_LINE`, `STATEMENT`, `OPEN_ITEM`, `BUSINESS_EVENT`, `JOURNAL`, `ACCOUNT`, `FINDING`, `FEE_INVOICE`, `APPROVAL`; the web app builds the link from `kind` and `id` |
| `last_checked_at` | `timestamptz null` | |
| `last_checked_by` | `uuid null references app_user (id)` | null = rule (nightly or after a procedure) |
| `data` | `jsonb not null default '{}'` | procedure results; the inventory true-up proposal (section 4.6) |
| `waiver_approval_id` | `uuid null references approval_request (id)` | CLOSE_WAIVER request |
| `waiver_reason`, `blocked_reason`, `note` | `text null` | |
| `completed_by` | `uuid null references app_user (id)` | null with `DONE` = done by rule |
| `completed_at` | `timestamptz null` | |
| `version` | `int not null default 0` | If-Match |
| `created_at` | `timestamptz not null` | |

Constraints: `unique (tenant_id, entity_id, period_id, task_key)`; `close_task_kind_check check ((kind = 'CHECK') =
(check_key is not null) and (kind = 'PROCEDURE') = (procedure is not null))`; `close_task_waiver_check check (state <>
'WAIVED' or (waiver_approval_id is not null and waiver_reason is not null))`; CHECKs on every enum column.
Trigger `close.close_task_guard` (BEFORE UPDATE) raises **MZ024** (`detail` `{"rule": ..., "taskId": ...}`) when: the
transition is not in section 7.2 (`illegal_transition`); the new state is `WAIVED` and the referenced
`approval_request` is not `APPROVED` with `subject_type = 'CLOSE_WAIVER'` and `subject_id = id` (R1's column is `uuid`)
(`waiver_not_approved`); the new state is `DONE` for a CHECK task whose `last_check_status` is not `PASS` or
`NOT_APPLICABLE` (`check_not_passed`). It also raises **MZ001** (`periodId`) for any change while the task's period is
`CLOSED` (read through `ledger.v_fiscal_period`). No DELETE grant. Clone step `13000 clone_close_close_task`
(registered like R1's steps; ids remapped with `remap_id`; `mizan_app` has no EXECUTE on clone functions, only
`mizan_cloner`).

**`close.recurring_journal`**: a template that posts once per period; a change is a new `revision`.

| Column | Type | Notes |
|---|---|---|
| `code` | `text not null` | `RENT-OVERFLOW-STORE` (`^[A-Z0-9-]{3,40}$`) |
| `revision` | `int not null` | 1, 2, ...; a new revision supersedes the ACTIVE one when activated |
| `name_en`, `name_ar` | `text not null` | |
| `kind` | `text not null` | `RECURRING`, `ACCRUAL`, `DEPRECIATION` (DEPRECIATION only for BOOKS entities, checked in the service: 409 `books_mode_required`) |
| `currency` | `char(3) not null` | any supported currency; functional amounts at the occurrence date's rate (`ledger.fx_rate`) |
| `day_of_period` | `smallint not null` | 1..31; occurrence date = `least(period start + day - 1, period end)` |
| `auto_reverse` | `boolean not null` | reversal dated day 1 of the next period |
| `lines` | `jsonb not null` | `[{"accountCode": "6210", "side": "DEBIT", "amountMinor": 4500000, "description": "..."}]`, 2..20 lines; postable, active, non-control accounts of the entity's chart (422 `control_account_not_allowed`, `account_not_postable`) |
| `total_minor` | `bigint not null` | sum of debits = sum of credits |
| `effective_from` | `date not null` | first occurrence period start or later |
| `effective_to` | `date null` | |
| `state` | `text not null default 'DRAFT'` | `DRAFT`, `ACTIVE`, `RETIRED` |
| `supersedes_id` | `uuid null references close.recurring_journal (id)` | |
| `created_by` | `uuid not null references app_user (id)` | maker |
| `activated_by`, `activated_at` | `uuid null references app_user (id)`, `timestamptz null` | checker |
| `retired_by`, `retired_at` | same | |
| `version` | `int not null default 0` | If-Match |
| `created_at` | `timestamptz not null` | |

Constraints: `unique (tenant_id, entity_id, code, revision)`; partial unique `(tenant_id, entity_id, code) where state =
'ACTIVE'`; `recurring_journal_balanced_check check (close.fn_lines_balanced(lines, total_minor))` (IMMUTABLE SQL
function: at least two lines, every `amountMinor > 0`, sides `DEBIT`/`CREDIT`, debits = credits = `total_minor`);
`recurring_journal_no_self_activation check (activated_by is null or activated_by <> created_by)`;
`recurring_journal_active_check check (state = 'DRAFT' or activated_by is not null)`; `check (effective_to is null or
effective_to >= effective_from)`. Trigger `close.recurring_journal_guard` (BEFORE UPDATE) raises **MZ008**
(`rule` `recurring_journal_frozen`) when a non-DRAFT row changes anything except `state` ACTIVE -> RETIRED,
`retired_by`, `retired_at`, `effective_to`, `version`. No DELETE grant. Clone step `13010
clone_close_recurring_journal`.

### 2.2 Schema `tax`, R2b part (module `app.mizan.tax`)

Migrations: `V125__tax_documents_shared.sql` (section 2.3), `V126__tax_vat_return.sql`, `V127__tax_r2b_contract.sql`
(views and functions of section 3.2).

**`tax.vat_return`**: one row per (entity, kind, period). `kind = 'WHT'` rows are withholding returns per Form 41
quarter (the table keeps PRODUCT's name).

| Column | Type | Notes |
|---|---|---|
| `kind` | `text not null` | `VAT`, `WHT` |
| `authority_party_id` | `uuid not null references party (id)` | the TAX_AUTHORITY party (`ETA` in the seed) |
| `period_id` | `uuid not null` | VAT: the month; WHT: the quarter's last month |
| `period_code` | `text not null` | VAT `2026-11`; WHT `2026-Q4` |
| `period_start`, `period_end` | `date not null` | |
| `state` | `text not null default 'DRAFT'` | `DRAFT`, `REVIEWED`, `LOCKED`, `FILED` |
| `prev_return_id` | `uuid null references tax.vat_return (id)` | the previous LOCKED or FILED return of the same entity and kind |
| `box_map` | `text not null` | `EG-VAT-v1` or `EG-WHT-v1` (section 3.2); `NONE` for a KSA coverage-only DRAFT (11.9) |
| `boxes` | `jsonb not null default '[]'` | last build: `[{"box": "O2", "amountMinor": ..., "postings": n}]` |
| `coverage_resolutions` | `jsonb not null default '[]'` | `[{"findingKey", "type", "resolution", "documentRef", "note", "resolvedBy", "resolvedAt"}]` (VAT only) |
| `built_by`, `built_at`, `built_on` | `uuid not null references app_user (id)`, `timestamptz not null`, `date not null` | |
| `reviewed_by`, `reviewed_at` | null until REVIEWED | |
| `locked_by`, `locked_at`, `locked_on` | null until LOCKED | |
| `watermark_seq` | `bigint null` | `ledger.v_journal.entity_seq` high-water mark at LOCK (`ledger.fn_entity_seq_high_water`) |
| `prev_watermark_seq` | `bigint null` | copied from `prev_return_id` at build |
| `prev_period_end` | `date null` | copied from `prev_return_id` at build |
| `snapshot` | `jsonb null` | the immutable lock snapshot (section 4.3) |
| `snapshot_sha256` | `bytea null` | SHA-256 of the canonical snapshot JSON, 32 bytes |
| `net_minor` | `bigint null` | payable (+) or refundable (-) at LOCK |
| `currency` | `char(3) not null` | functional currency |
| `settlement_event_key` | `text null` | `VatReturnLocked:{entityCode}:{periodCode}` or `WhtReturnLocked:{entityCode}:{periodCode}` |
| `payment_open_item_key` | `text null` | `TAX:ETA:2026-11` (VAT payable), `TAXREF:ETA:2026-11` (VAT refundable), `WHT:ETA:2026-Q4` (withholding); null when `net_minor = 0` |
| `due_on` | `date null` | VAT: last day of the following month; WHT: last day of the month after the quarter ("verify per client") |
| `filed_by`, `filed_at`, `filed_on` | null until FILED | |
| `filing_reference` | `text null` | typed by a human, 3..64 characters |
| `version` | `int not null default 0` | If-Match |
| `created_at` | `timestamptz not null` | |

Constraints: `unique (tenant_id, entity_id, kind, period_id)`; `vat_return_lock_check check ((state in ('LOCKED',
'FILED')) = (snapshot is not null and snapshot_sha256 is not null and watermark_seq is not null and locked_by is not
null))`; `vat_return_filed_check check (state <> 'FILED' or (filing_reference is not null and length(btrim(
filing_reference)) between 3 and 64 and filed_by is not null))`; `check (octet_length(snapshot_sha256) = 32)`.
Trigger `tax.vat_return_guard` (BEFORE UPDATE OR DELETE) raises **MZ022** (`{"returnId": ...}`) when the old row is
`FILED`, or when the old row is `LOCKED` and the update is anything but LOCKED -> FILED changing only `state`,
`filed_by`, `filed_at`, `filed_on`, `filing_reference`, `version`. Trigger `tax.vat_return_order` (BEFORE UPDATE OF
state) raises **MZ021** (`{"returnId": ..., "previousReturnId": ...}`) on a move to LOCKED while another return of
the same entity and kind with an earlier `period_end` is DRAFT or REVIEWED. Clone step `12100 clone_tax_vat_return`.

### 2.3 `tax.e_invoice_document` (shared with R2a and R2c)

PRODUCT 10.2 puts this table in R2a, and R2a's contract (docs/spec/r2a.md 2.5) owns its base shape, which already
carries R2b's columns (`source`, `order_reference`, `order_reference_normalized`, `import_statement_id`). R2b stores
issued (SENT) documents in it and reads RECEIVED fee invoices from it. R2b keeps no state on the rows: the fee-invoice
tie-out result lives in the ledger (section 3.2) and coverage resolutions live in `tax.vat_return`. R2b only inserts
SENT rows (`on conflict (tenant_id, entity_id, direction, external_uuid) do nothing`), so R2a's immutability trigger
never blocks it.

R2a's `V120__tax_e_invoice_document.sql` creates the table complete: R2a's base columns plus R2c's (`source_format`,
`type_code`, `invoice_subtype`, `consignment_ref`, `qr_text`, `qr_fields`, `checks`, `evidence_status`,
`sha256_hex`), the keys `e_invoice_document_uuid_key` and `e_invoice_document_ksa_number_key` (both -> 409
`duplicate_document`) and clone step `12000` (r2-integration 4.1). **R2b adds no column.** Values R2b uses:
`direction` `RECEIVED`/`SENT`, `source` `ETA_SYNC`/`RECEIPT_CSV`/`UPLOAD`, `country_pack` `EG`/`KSA`.

`V125__tax_documents_shared.sql` is a lane fallback (r2-integration M5): in one `do` block, when
`to_regclass('tax.e_invoice_document')` is null (a lane building before R2a's code) it creates the table with the
columns below (a subset of R2a's base shape, same names and types), `e_invoice_document_uuid_key unique (tenant_id,
entity_id, direction, external_uuid)`, the index `(tenant_id, entity_id, issued_on)`, `platform_enable_rls`,
`platform_enable_entity_rls`, the grants `select, insert, update (version)` and clone step `12000`. In the merged
build V120 runs first, so the block only adds the index `(tenant_id, entity_id, direction,
order_reference_normalized)` if missing and never registers a second clone step. R2b creates no view on this table
(R2a's `tax.v_e_invoice_document` and `GET /api/e-invoices` are the read paths for other modules and the web): R2b's
code is in the tax module and reads the table directly.

| Column | Type | Notes |
|---|---|---|
| `direction` | `text not null` | `RECEIVED`, `SENT` |
| `country_pack` | `text not null default 'EG'` | |
| `source` | `text not null` | `ETA_SYNC`, `RECEIPT_CSV` (R2b), `UPLOAD` |
| `external_uuid` | `text null` | ETA document uuid or e-receipt uuid (always set for R2b rows) |
| `internal_id` | `text null` | the issuer's number (`SWF-FI-2026-11`, the receipt number) |
| `document_type` | `text not null` | `INVOICE`, `CREDIT_NOTE`, `DEBIT_NOTE`, `RECEIPT`, `RETURN_RECEIPT` |
| `status` | `text null` | `VALID`, `INVALID`, `CANCELLED`, `REJECTED` (R2b rows always set it) |
| `issuer_tax_id`, `issuer_name` | `text not null` | |
| `receiver_tax_id`, `receiver_name` | `text null` | null for B2C receipts |
| `counterparty_party_id` | `uuid null references party (id)` | RECEIVED: the issuer's party, matched on `party.tax_id` |
| `issued_on` | `date not null` | |
| `currency` | `char(3) not null` | |
| `net_minor`, `vat_minor`, `total_minor` | `bigint not null` | `e_invoice_document_totals_check (net_minor + vat_minor = total_minor)` |
| `lines` | `jsonb not null default '[]'` | `[{"description", "netMinor", "vatMinor", "taxCode"}]` (R2a's lines are a superset) |
| `order_reference` | `text null` | SENT: the store order number as printed (`#SB7510`, `SB7510`, `٧٥١٠`) |
| `order_reference_normalized` | `text null` | `ArabicText.normalizeForMatch`, digits to ASCII, `#` and `SB` stripped: `7510` |
| `import_statement_id` | `uuid null` | the intake statement when `source = 'RECEIPT_CSV'` |
| `raw_document_id` | `uuid null references document (id)` | the JSON as received, or the CSV file |
| `version` | `int not null default 0` | |
| `created_at` | `timestamptz not null` | |

These are R2a's names (r2a.md 2.5, r2-integration 4.1); R2b uses no other name for this table.

### 2.4 Platform R2b (`V164__platform_r2b.sql`, `V165__platform_r2b_seed.sql`)

- **Audit chain** (PRODUCT 8.3):
  - `grant update (chain_seq, prev_hash, hash) on audit_event to mizan_app` (UPDATE and DELETE on every other column
    stay revoked).
  - `create unique index audit_event_chain_seq_key on audit_event (tenant_id, chain_seq) where chain_seq is not
    null`; `create index audit_event_unchained_idx on audit_event (tenant_id, id) where chain_seq is null`.
  - `platform_audit_canonical(e audit_event) returns text` (STABLE, SECURITY INVOKER): `concat_ws(E'\x1f',
    e.chain_seq::text, to_char(e.at at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'), e.actor_kind,
    coalesce(e.actor_role, ''), e.action, coalesce(e.subject_type, ''), case when e.subject_id ~*
    '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' then '' else coalesce(e.subject_id, '') end,
    coalesce(e.summary, ''), coalesce(e.data::text, 'null'))`. Tenant-specific ids (`id`, `tenant_id`, `entity_id`,
    `actor_user_id`, uuid subject ids, `correlation_id`, `created_xid`) are left out, so a sandbox clone verifies
    (ADR-009). Column names follow platform.md's `audit_event`; where they differ, the platform lane keeps the same
    rule (every column except ids and xids, in a fixed order).
  - Trigger `platform_audit_event_chain_guard` (BEFORE UPDATE) raises **MZ008** with `rule`:
    `audit_append_only` (any non-chain column differs), `chain_set_once` (old `chain_seq` not null),
    `chain_incomplete` (a chain column left null), `chain_link` (`new.prev_hash` differs from the `hash` of the
    tenant's row with `chain_seq = new.chain_seq - 1`, or from 32 zero bytes when `new.chain_seq = 1`),
    `chain_hash` (`new.hash <> sha256(new.prev_hash || convert_to(platform_audit_canonical(new), 'UTF8'))`).
    The database therefore accepts only a correct chain. Clone inserts are not updates, so the guard never blocks a
    clone.
  - `platform_audit_chain_batch(p_max int) returns int` (plpgsql, SECURITY INVOKER; needs a bound tenant and all
    entities): `pg_try_advisory_xact_lock(hashtextextended('audit-chain:' || tenant, 0))` or return 0; read the
    tenant's last `(chain_seq, hash)`; loop over `select ... where tenant_id = t and chain_seq is null and created_xid
    < pg_snapshot_xmin(pg_current_snapshot()) order by id limit p_max for update`; set seq + 1, prev, hash; return
    the count. Chain order is `chain_seq` (a late-committing row gets a later seq than rows with a larger id).
  - `platform_audit_chain_verify() returns table (chained_count bigint, verified_through_seq bigint,
    first_broken_seq bigint, unchained_count bigint, oldest_unchained_at timestamptz)` (SECURITY DEFINER,
    `set search_path = public, pg_temp`; tenant from `app.tenant_id`, 42501 when unset; reads every entity's rows of
    that tenant, returns aggregates only).
  - `platform_audit_unchained_tenants(p_limit int) returns setof uuid` (SECURITY DEFINER, same rules; ids only) for
    the scheduler, which runs unbound.
  - `create or replace function clone_platform_audit_event(...)`: now also copies `chain_seq`, `prev_hash`, `hash`.
- **Daily-flash recipients** (r2-integration 7.1, b X2): no new column. The subscription is the entity setting
  `legal_entity.settings.dailyFlash.recipientUserIds` (array of `app_user` ids holding `reports:read` on the entity,
  validated in Java, 422 `recipient_not_eligible`), written through R1's `PUT /api/entities/{id}/settings`
  (`admin:settings`). The legal-entity clone already copies `settings`; the cloner remaps the user ids inside it.
  `platform_daily_flash_subscriptions() returns table (tenant_id uuid, entity_id uuid, time_zone text)` (SECURITY
  DEFINER, `set search_path = public, pg_temp`, ids and zones only: entities whose `recipientUserIds` is not empty)
  feeds the flash scheduler, which runs before any tenant is bound.
- **Entity mode lock**: trigger `platform_legal_entity_mode_guard` (BEFORE UPDATE OF mode) raises **MZ008** (`rule`
  `mode_locked_after_go_live`) when `mode` changes while `go_live_state` is not `NOT_STARTED` or `IMPORTED`.
- **Demo scenarios** (needed by the R2b tour; generic for later milestones): `alter table tenant add column scenario
  text not null default 'going-live'` with `check (scenario ~ '^[a-z][a-z0-9-]{2,30}$')`; one SEED tenant per
  scenario; `platform_clone_tenant` copies the seed's `scenario`; `platform_promote_to_seed(target uuid, scenario
  text)` (owner only, SECURITY DEFINER) used by the seed builder to freeze a built scenario.
- `V165` seeds the R2b approval policies of section 6.7 into the `going-live` SEED tenant
  (`00000000-0000-0000-0000-000000000001`; ids `00000000-0000-0000-0006-000000000301`..`305`, entity EG01; R2a uses
  `201`-`208`, R2c `c01`-`c14`), `effective_from 2026-11-01`, proposed by the finance manager and approved by the
  owner. SA01's copies of `301`-`305` (ids `c10`-`c14`, SAR amounts) are R2c's `V169` (r2-integration 2.2): SA01 does
  not exist when `V165` runs. The `month-end` SEED tenant is a clone of `going-live` (section 9), so it inherits them.

### 2.5 R1 tables that change (exact DDL in section 11)

R1's ledger lane already built most of what close needs (docs/spec/ledger.md): `journal.kind` RULE, REVERSAL and
ADJUSTMENT (manual), `late`, `original_period_id`, `ruleset_id`, `ruleset_version`, `number_year`, `number_seq`;
`fiscal_period` status timestamps, `close_count`, `version`; `posting.tax_code`; `period_balance`; the posting
trigger that refuses CLOSED periods and non-ADJUSTMENT journals in SOFT_CLOSED periods (MZ001); the ruleset editor
columns and state machine. R2b adds only:

- `ledger.journal.entity_seq`: the per-entity gapless order of numbering across years (the VAT watermark).
- `ledger.posting.tax_role`, `ledger.posting.tax_key` (R1's `tax_code` now also tags BASE lines).
- `ledger.account.report_line`, `ledger.account.revalue`.
- `posting.posting_ruleset`: `simulated_definition_sha256`, `simulated_period_id`, `simulated_at`, `simulated_by`,
  `proposal_reason`, and a guard trigger (MZ023, MZ008).
- `tax.tax_code`: unchanged (R2a's `V121` adds the WITHHOLDING kind and the WHT codes; section 11.3).
- `intake.import_template.format`, `intake.import_file.format`: union CHECKs with `CAMT053` (R1's kind lists already
  hold `STOCK_SNAPSHOT` and `ISSUED_DOCUMENTS`, and `disputes.exception_item_type_check` already holds
  `FEE_INVOICE_MISMATCH`: no change there).

Period transitions stay in Java with the version compare-and-set (ledger.md 7.4, D10: the clone restores statuses
with a plain update, so no transition trigger is added). No R1 table is dropped or renamed and no R1 column changes
meaning. Union CHECKs follow R2c's rule: drop the constraint by name, re-add the full PRODUCT list under
`<table>_<column>_check`.

### 2.6 New SQLSTATEs (mapped in `platform.web.SqlStateProblems`, 409, members from the `detail` JSON)

R2b uses `MZ021`-`MZ024` of its block `MZ020`-`MZ029`. `MZ020` stays unused: R1's posting trigger already answers a
non-ADJUSTMENT journal in a SOFT_CLOSED period with MZ001.

| SQLSTATE / constraint | `type` | `code` | extra members | Raised by |
|---|---|---|---|---|
| `MZ021` | `/problems/tax-return-out-of-order` | `tax_return_out_of_order` | `returnId`, `previousReturnId` | `tax.vat_return_order`: a return moves to LOCKED while an earlier return of the same entity and kind is DRAFT or REVIEWED |
| `MZ022` | `/problems/tax-return-locked` | `tax_return_locked` | `returnId` | `tax.vat_return_guard` |
| `MZ023` | `/problems/ruleset-effective-date` | `ruleset_effective_date` | `rulesetId`, `rule` (`retroactive`, `overlap`) | `posting.posting_ruleset_guard` |
| `MZ024` | `/problems/close-task-transition-refused` | `close_task_transition_refused` | `taskId`, `rule` | `close.close_task_guard` |
| `close_task_waiver_check` | `/problems/close-task-transition-refused` | `close_task_transition_refused` | `rule` = `waiver_not_approved` | constraint |
| `recurring_journal_no_self_activation` | `/problems/segregation-of-duties` | `segregation_of_duties` | `rule` = `self_activation` | constraint |
| `recurring_journal_balanced_check` | `/problems/invalid-journal-lines` | `invalid_journal_lines` | | constraint |

MZ001 (`period_closed`, member `periodId`) and MZ008 (`immutable`, now passing a `rule` member when the detail has
one) are reused. Period transitions are refused in Java with `DomainException` 409 `/problems/period-transition-refused`,
code `period_transition_refused`, members `periodId` and `rule` (`illegal_transition`, `earlier_period_not_closed`,
`not_latest_closed`, `opening_period`); unmet close readiness is 409 `/problems/close-blocked`, code `close_blocked`,
member `blockers[]`.

## 3. SQL contract

Every view is `WITH (security_invoker = true)` and carries `tenant_id` and `entity_id`; every function is SECURITY
INVOKER unless marked otherwise. Columns are added, never renamed (SPEC 4.4).

### 3.1 Ledger (`V19_5__ledger_r2b.sql`)

Changed views are re-created with `create or replace view`: R1's columns first and unchanged (SqlContractTest compares
the prefix), new columns appended. R2b leaves `ledger.v_posting` alone (R2a appends `party_id` to it); tax reads
tagged postings through the new `ledger.v_tax_posting`.

| Relation | Columns (appended, or the full list for new ones) |
|---|---|
| `ledger.v_journal` (+) | `number_year`, `number_seq`, `entity_seq` (bigint, null until numbered), `original_period_code` |
| `ledger.v_fiscal_period` (+) | `version`, `soft_closed_at`, `reopened_at`, `is_latest_closed` (CLOSED, REGULAR, and no later period of the entity is SOFT_CLOSED, CLOSED or REOPENED) |
| `ledger.v_account` (+) | `report_line` (section 3.4), `revalue` (a monetary item revalued at month end) |
| `ledger.v_tax_posting` (new) | `posting_id, journal_id, journal_number, entity_seq, journal_kind, document_date, period_id, period_code, period_end, account_id, account_code, account_system_key, account_type, txn_currency, txn_amount_minor, functional_amount_minor, open_item_key, tax_code, tax_role, tax_key, source_module, source_type, source_id, business_event_id` for postings whose `tax_role` is set |
| `ledger.fn_period_movements(entity uuid, from_period uuid, to_period uuid)` (new) | `account_id, account_code, debit_minor, credit_minor, net_minor` (functional; postings booked into REGULAR periods whose start lies between the two periods' starts, both included) |
| `ledger.fn_fx_exposure(entity uuid, as_of date)` (new) | `account_id, account_code, account_system_key, txn_currency, txn_balance_minor, functional_balance_minor` for accounts with `revalue` and a transaction currency other than the entity's functional currency, over postings booked into periods ending on or before `as_of` (earlier revaluations and their day-1 reversals net out) |
| `ledger.fn_assert_period_accepts(entity uuid, document_date date)` (new) | the target `period_id` of an ADJUSTMENT (manual) journal: the REGULAR period of the date when it is OPEN, SOFT_CLOSED or REOPENED (row read `for share`, like the posting trigger); raises MZ001 (`periodId`) when it is CLOSED; returns null when no REGULAR period covers the date |
| `ledger.fn_entity_seq_high_water(entity uuid)` (new) | `bigint`: the entity's highest `entity_seq`, 0 when none |

### 3.2 Tax (`V127__tax_r2b_contract.sql`)

**Box maps** are versioned data with a source and a last-verified date. They live in SQL functions, one per map
version, because a locked snapshot names its map and must re-derive identically:
`tax.fn_box_eg_vat_v1(tax_code text, tax_role text, account_system_key text, account_type text) returns text` and
`tax.fn_box_eg_wht_v1(tax_code text, tax_role text, account_system_key text) returns text` (IMMUTABLE CASE
expressions; null = the posting belongs to no box). Labels, order and the `source` / `lastVerified` note live in the
Java resources `tax/boxes/EG-VAT-v1.json` and `tax/boxes/EG-WHT-v1.json`. Mizan's box codes are its own and marked
"verify per client"; they do not claim the authority's form layout. Tax codes are R1's (docs/spec/ledger.md 6) plus
R2a's WHT codes.

| Box (`EG-VAT-v1`) | Label | Postings selected | Sign |
|---|---|---|---|
| `O1` | Taxable supplies, net | `BASE`, code `EG-VAT-14` or `EG-VAT-10-PRO`, account type INCOME (returns reduce it) | credit + |
| `O2` | Output VAT | `TAX`, code `EG-VAT-14` or `EG-VAT-10-PRO`, account `OUTPUT_VAT` (returns reduce it) | credit + |
| `O3` | Exempt supplies | `BASE`, `EG-EXEMPT`, account type INCOME | credit + |
| `RC1` | Services received from abroad (reverse charge), net | `BASE`, `EG-RC-14` | debit + |
| `RC2` | Reverse-charge VAT, output side | `TAX`, `EG-RC-14`, account type LIABILITY (`OUTPUT_VAT_RC`; R1's `REVERSE_CHARGE_VAT` too) | credit + |
| `I1` | Purchases and services with VAT, net (memo) | `BASE`, code `EG-VAT-14`, `EG-VAT-10-PRO`, `EG-VAT-14-IN` or `EG-VAT-14-PEND`, account type not INCOME | debit + |
| `I2` | Recoverable input VAT (evidenced) | `TAX`, code `EG-VAT-14`, `EG-VAT-10-PRO` or `EG-VAT-14-IN`, account `INPUT_VAT` | debit + |
| `I3` | Reverse-charge VAT, input side | `TAX`, `EG-RC-14`, account type ASSET (`INPUT_VAT_RC`) | debit + |
| `N1` | Net VAT payable (+) or refundable (-) | `O2 + RC2 - I2 - I3` (computed) | |
| `M1` | Memo: input VAT pending evidence at period end (not claimed) | balance of `INPUT_VAT_PENDING` at `period_end` (`ledger.fn_account_balances`), not selected postings | |

Only the TAX boxes make N1; O1, O3, RC1 and I1 inform. `EG-WHT-v1`: `W1` (`EG-WHT-1`), `W2` (`EG-WHT-3`), `W3`
(`EG-WHT-5`): `TAX` postings on `WHT_PAYABLE`, credit +; `N1` = their sum.

| Relation | Columns |
|---|---|
| `tax.fn_return_postings(entity uuid, box_map text, period_end date, watermark bigint, prev_period_end date, prev_watermark bigint)` | `posting_id, journal_id, journal_number, entity_seq, document_date, period_code, account_code, account_system_key, tax_code, tax_role, tax_key, box, amount_minor` (signed per the box sign), `source_module, source_type, source_id`. Reads `ledger.v_tax_posting`. Selection: postings whose box is not null, booked into periods ending on or before `period_end`, with `entity_seq <= watermark` (a null watermark means `ledger.fn_entity_seq_high_water(entity)`), and not (`period_end of the posting's period <= prev_period_end` and `entity_seq <= prev_watermark`). Each posting therefore lands in exactly one return; a posting numbered after a lock flows into the next return |
| `tax.v_vat_return` | every column of `tax.vat_return` except `snapshot`, plus `snapshot_sha256_hex` |
| `tax.fn_fee_invoice_tieout(entity uuid, key_month text)` | `provider_party_id, provider_code, key_month, feeinv_key, statements_net_minor` (sum of `BASE` postings with `tax_key = feeinv_key`), `statements_vat_minor` (sum of `TAX` postings on `INPUT_VAT_PENDING` with that key), `pending_vat_minor` (`ledger.v_open_item` balance of the key), `pending_since` (`opened_on`), `document_id, document_internal_id, document_issued_on, document_net_minor, document_vat_minor, difference_net_minor, difference_vat_minor, tolerance_minor` (`settlement.v_contract_terms.tolerance_minor` of the provider), `status`: `MATCHED` when `ledger.v_business_event` holds a POSTED event whose key is `FeeInvoiceEvidenced:{entityCode}:{feeinvKey}` (its payload names the document); else `CANDIDATE` for a VALID RECEIVED `INVOICE` of the provider party issued in `key_month` whose net and VAT differences are both within tolerance (smallest difference first); else `MISMATCH` when such a document exists outside tolerance; else `MISSING`. One row per provider with a FEEINV key of the month or a fee invoice issued in it |
| `tax.fn_output_coverage(entity uuid, period_id uuid, today date)` | `finding_key, type, order_number, awb, shipment_id, document_id, document_ref, ledger_net_minor, ledger_vat_minor, document_net_minor, document_vat_minor, difference_vat_minor, event_date, resolution, reason_code, resolution_note, resolved_by, resolved_at` (section 4.5) |
| `tax.fn_vat_vs_authority(entity uuid, period_id uuid, today date)` | `side` (`SALES`, `RETURNS`), `ledger_vat_minor, documented_vat_minor, difference_minor, explained_minor, not_document_backed_minor, unexplained_minor` |
| `tax.v_cash_expectation` (read by R2c's treasury, r2-integration 4.5) | `tenant_id, entity_id, expectation_key` (`VAT:{entityCode}:{periodCode}`, `WHT:{entityCode}:{periodCode}`; `periodCode` = `yyyy-mm` for EG monthly VAT, `yyyy-Qn` for WHT and for KSA VAT), `category` (`VAT`, `WITHHOLDING`), `direction` (`OUT` payable, `IN` refundable), `due_date` (`due_on`), `amount_minor` (> 0: the open balance of the return's `payment_open_item_key` in `ledger.v_open_item`), `currency`, `counterparty_party_id` (the authority), `reference` = the open-item key (`TAX:ETA:2026-11`, `TAXREF:ETA:2026-11`, `WHT:ETA:2026-Q4`), `label` (`VAT return 2026-11`), `status` (`LOCKED`, `FILED`): LOCKED and FILED returns whose payment item is still open; a paid return disappears. `payables.v_cash_expectation` carries the same `reference` for the TAX payment, and treasury keeps the payables row when both exist. No KSA row in R2 (no KSA return locks, 11.9): treasury uses its own VAT estimate for SA01 (r2c G6 fallback) |

### 3.3 Close (`V131__close_contract.sql`)

| Relation | Columns |
|---|---|
| `close.v_close_task` | every column of `close.close_task` |
| `close.v_recurring_journal` | every column of `close.recurring_journal` |
| `close.v_late_posting` | `journal_id, number, document_date, original_period_id, original_period_code, period_id, period_code, journal_kind, source_module, source_type, source_id, business_event_id, description, amount_minor` (sum of the functional debits), `created_at`; journals with `late = true` (`ledger.v_journal`, `ledger.v_posting`) |

The 12 auto-checks are SQL queries in Java (`close.internal.checks.*`, one `CloseCheck` bean each, each query in one
string so SqlContractTest scans it). Each returns `(status, violations, evidence rows)`; `PENDING` means "procedure
not run yet" and counts neither as pass nor as failure. `pe` = the period's end date; BD counts use the entity
calendar (`platform_business_days_between`).

| `check_key` | Severity | FAIL when (views read) |
|---|---|---|
| `bank_reconciled` | BLOCKING | an ACTIVE money account of kind BANK, CARD or WALLET with `opening_date < pe` has a bank line with `value_date <= pe` in state `UNMATCHED` or `PROPOSED`, or its `last_statement_end_date` is null or before `pe` (`banking.v_money_account`, `banking.v_bank_line`). CASH_BOX accounts are left to R2a's cash count (a CASH_COUNT statement of the cash box, r2-integration 3.2). Evidence: the bank lines (`BANK_LINE`) and the accounts without a statement (`ACCOUNT`) |
| `events_posted` | BLOCKING | a business event with `document_date <= pe` is `PENDING` or `FAILED` (`ledger.v_business_event`) |
| `suspense_zero` | BLOCKING | the `SUSPENSE` balance as of `pe` is not 0 (`ledger.fn_account_balances`, `ledger.v_account`) |
| `no_unverified_statements` | BLOCKING | a courier, aggregator or bank statement with `period_start <= pe` is `UNVERIFIED` (`intake.v_statement`) |
| `cash_at_courier_aged` | BLOCKING | an open `CASH_AT_COURIER` item opened on or before `pe` is older than `settings.close.cashAtCourierThresholdBd` (default 30) BD at `pe` and has no `disputes.v_exception` for its AWB with a claim or a decision (`claim_id` not null, or state in ACCEPTED, REJECTED, PARTIAL, RECOVERED, WRITE_OFF_REQUESTED, WRITTEN_OFF, DISMISSED) (`ledger.v_open_item`, `disputes.v_exception`) |
| `open_items_tie` | BLOCKING | `ledger.fn_invariant_report()` reports violations for `open_items_match_postings` or `open_items_not_crossed` |
| `ap_advances_tie` | BLOCKING | R2a: an approved bill's open amount (`payables.v_bill.total_minor - allocated_minor - settled_externally_minor`) differs from the balance of its `BILL:`/`EMP:` open item (`ledger.v_open_item`); `NOT_APPLICABLE` when `to_regclass('payables.v_bill') is null` |
| `journals_numbered` | BLOCKING | a journal in a period ending on or before `pe` has no number (`ledger.v_journal`); a CHECKS run calls `LedgerNumbering.numberNow` first |
| `fee_vat_pending` | INFO (`WARN`) | lists FEEINV items with `pending_vat_minor <> 0` older than `settings.close.feeVatPendingThresholdBd` (default 10) BD at `pe`, with their tie-out status (`tax.fn_fee_invoice_tieout`) |
| `output_coverage` | BLOCKING | an unresolved finding of `tax.fn_output_coverage` for the period (EG and KSA, PRODUCT 4.6 close readiness; KSA reads `commerce.v_issued_document_ref`, `NOT_APPLICABLE` while that view is absent, section 4.5) |
| `inventory_true_up` | BLOCKING | `PENDING` until the INVENTORY_TRUE_UP procedure ran; FAIL while its approval is pending or rejected; PASS when approved and posted, or when the variance is 0; `NOT_APPLICABLE` when no PUBLISHED STOCK_SNAPSHOT statement has `statement_date = pe` |
| `trial_balance` | BLOCKING | the functional balances as of `pe` do not sum to 0, or a transaction currency does not (`ledger.fn_account_balances`) |

Two MANUAL tasks have rules: `manual.vat_return_locked` becomes DONE by rule when `tax.v_vat_return` has the period's
VAT return LOCKED or FILED (`NOT_APPLICABLE`, DONE at once, for non-EG packs); `manual.late_postings_reviewed` is
marked DONE by a human.

### 3.4 Reporting (`V89_5__reporting_r2b.sql`)

| Relation | Columns |
|---|---|
| `reporting.fn_statement_amounts(entity uuid, statement text, from_period uuid, to_period uuid)` | `report_line, amount_minor`. `PL`: `ledger.fn_period_movements` grouped by `ledger.v_account.report_line` (income credit +, expense debit +); `BS`: `ledger.fn_account_balances(entity, end of to_period)` grouped by report line, plus the line `BS.EQ.CURRENT_EARNINGS` = cumulative P&L since the start of the fiscal year; `CF`: section 4.7 |
| `reporting.v_report_line_account` | `account_id, account_code, name_en, name_ar, report_line` (drill-down from a line to its accounts) |

Report lines are a catalog resource `app/mizan/reporting/lines/EG-v1.json` (`code`, `statement`, `section`,
`ordinal`, `nameEn`, `nameAr`, `sign`). EG-v1 lines: `PL.REV.SALES`, `PL.REV.RETURNS`, `PL.REV.SHIPPING`,
`PL.REV.OTHER`, `PL.COGS`, `PL.OPEX.FULFILMENT` (courier fees), `PL.OPEX.PREMISES`, `PL.OPEX.SOFTWARE`,
`PL.OPEX.DEPRECIATION`, `PL.OPEX.MARKETING` (R2a ad spend), `PL.OPEX.PAYROLL` (R2a), `PL.OPEX.GENERAL` (R2a's other
expenses), `PL.OPEX.LOSSES` (COD losses, shrinkage), `PL.OPEX.BANK`, `PL.FIN.FX`, `BS.CA.CASH`, `BS.CA.COURIER`
(cash at courier, remittances in transit), `BS.CA.INVENTORY`, `BS.CA.TAX` (input VAT, refundable), `BS.CA.OTHER`,
`BS.NCA.EQUIPMENT`, `BS.CL.PAYABLES`, `BS.CL.TAX` (output VAT, VAT payable, WHT), `BS.CL.ACCRUALS`, `BS.CL.DEPOSITS`,
`BS.CL.OTHER`, `BS.EQ.CAPITAL`, `BS.EQ.RETAINED`, `BS.EQ.CURRENT_EARNINGS`, `BS.EQ.CLEARING` (opening balance,
system-of-record clearing and the currency-exchange trading accounts). Every postable EG account maps to exactly one
line (unit test over the chart resource; an account added later without a line is reported under `BS.CA.OTHER`,
`BS.CL.OTHER`, `PL.REV.OTHER` or `PL.OPEX.GENERAL` by type and flagged in the response's `unmappedAccounts`).

### 3.5 Other R1 views and functions (new or changed)

| Relation | Change |
|---|---|
| `commerce.fn_sku_costs_at(entity uuid, as_of date)` (new, `V39_5__commerce_r2b.sql`) | `sku, name_en, name_ar, unit_cost_minor, currency`: per SKU, the row of R1's `commerce.v_product_cost` (already the highest `revision` per `effective_from`) with the greatest `effective_from <= as_of`, ties broken by `id` (`order by effective_from desc, id desc`), joined to `commerce.v_product` for the names. A same-day LANDED row wins because it is the next `revision` and `v_product_cost` keeps the highest one; R2c's `V39_7` leaves this function alone (r2-integration 4.5, r2c G7) |
| `commerce.fn_goods_in_transit(entity uuid, as_of date)` (new, same migration) | `shipment_id, awb, sku, qty, unit_cost_minor, value_minor, reason`: units out of the warehouse but not yet sold or back on its shelf at `as_of`: FORWARD and EXCHANGE outbound lines picked up on or before `as_of` and neither delivered nor returned to the warehouse by then (`IN_TRANSIT`); the refused part of a partial delivery not yet returned (`PARTIAL_REFUSED`); RETURN_PICKUP and exchange-returned lines collected but not yet received (`RETURN_IN_TRANSIT`) |
| `intake.v_statement` | kinds `STOCK_SNAPSHOT`, `ISSUED_DOCUMENTS` appear (no column change) |
| `intake.v_statement_line` | `payload` for the new kinds: STOCK_SNAPSHOT `{"sku", "location", "qtyOnHand"}`; ISSUED_DOCUMENTS `{"receiptUuid", "receiptNumber", "issuedAt", "orderReference", "type" (SALE/RETURN), "netMinor", "vatMinor", "totalMinor", "status"}` |
| `disputes.v_exception` | type `FEE_INVOICE_MISMATCH` appears |
| `posting.v_posting_ruleset` (`V24_5__postingrules_r2b.sql`) | R1's columns, then appended `simulated_definition_sha256, simulated_period_id, simulated_at, simulated_by, proposal_reason` |

## 4. Business events, posting rules and accounts

### 4.1 New accounts (EG chart, `ledger/chart-eg.json`)

The chart is one resource per country pack (`ledger/chart-eg.json`, `ledger/chart-ksa.json`; R1's name pattern
`ledger/chart-<pack>.json`, ledger.md 5.1, r2-integration 5), owned by the LED lane and written once in the contracts
phase with every R1, R2a, R2b and R2c row. `LedgerSetup.installEntity` installs it, so every entity created
after R2 has the rows; the seed is rebuilt from scratch. System keys are the contract; codes are r2-integration 5's.
Parents: the nearest header below the code's hundred or thousand. R2b adds the header **1500** Fixed assets / الأصول
الثابتة (ASSET, D, parent 1000); 2400 Accruals and payroll and 6200 are R2a's headers.

Rows R2b owns:

| Code | `system_key` | Name (en / ar) | Type, side | Parent | Control (key prefix) | `revalue` | `report_line` |
|---|---|---|---|---|---|---|---|
| 1440 | `VAT_REFUNDABLE` | VAT refundable / ضريبة القيمة المضافة المستردة | ASSET, D | 1000 | `TAXREF` | no | `BS.CA.TAX` |
| 1510 | `EQUIPMENT` | Warehouse equipment / معدات المخزن | ASSET, D | 1500 | no | no | `BS.NCA.EQUIPMENT` |
| 1519 | `ACCUMULATED_DEPRECIATION` | Accumulated depreciation / مجمع الإهلاك | ASSET, C | 1500 | no | no | `BS.NCA.EQUIPMENT` |
| 2250 | `VAT_PAYABLE` | VAT payable / ضريبة القيمة المضافة المستحقة السداد | LIABILITY, C | 2000 | `TAX` | no | `BS.CL.TAX` |
| 2270 | `WHT_DUE` | Withholding tax due to the authority / ضريبة الخصم المستحقة للمصلحة | LIABILITY, C | 2000 | `WHT` | no | `BS.CL.TAX` |
| 2410 | `ACCRUED_EXPENSES` | Accrued expenses / مصروفات مستحقة | LIABILITY, C | 2400 | no | yes | `BS.CL.ACCRUALS` |
| 2420 | `ACCRUED_COURIER_FEES` | Accrued courier fees / رسوم شحن مستحقة | LIABILITY, C | 2400 | no | no | `BS.CL.ACCRUALS` |
| 3100 | `SHARE_CAPITAL` | Share capital / رأس المال | EQUITY, C | 3000 | no | no | `BS.EQ.CAPITAL` |
| 3200 | `RETAINED_EARNINGS` | Retained earnings / الأرباح المرحلة | EQUITY, C | 3000 | no | no | `BS.EQ.RETAINED` |
| 6230 | `DEPRECIATION_EXPENSE` | Depreciation / مصروف الإهلاك | EXPENSE, D | 6200 | no | no | `PL.OPEX.DEPRECIATION` |
| 6240 | `INVENTORY_SHRINKAGE` | Inventory shrinkage / عجز المخزون | EXPENSE, D | 6200 | no | no | `PL.OPEX.LOSSES` |

The same rows, report lines and flags go into `ksa.json` (the KSA chart has the EG codes and keys, r2c D4).

Rows R2a owns (it posts to them first) and R2b only gives a report line and `revalue`: 1430 `INPUT_VAT_RC`
(`BS.CA.TAX`, no), 2220 `OUTPUT_VAT_RC` (`BS.CL.TAX`, no), 2260 `WHT_PAYABLE` (`BS.CL.TAX`, no), 6210 `RENT_EXPENSE`
(`PL.OPEX.PREMISES`, no), 6220 `SOFTWARE_SUBSCRIPTIONS` (`PL.OPEX.SOFTWARE`, no). Report lines of every other R1,
R2a and R2c account: section 11.1 (r2-integration G10).

R1 accounts reused: `INPUT_VAT` (1400, recoverable input VAT), `INPUT_VAT_PENDING` (1410), `OUTPUT_VAT` (2200),
`UNREALIZED_FX` (5930, revaluation), `COURIER_FEES_*` (the expected-fee accrual), `INVENTORY`, `SOR_CLEARING`.
R1's `REVERSE_CHARGE_VAT` (2210) stays in the chart; R2a's reverse-charge rule posts to `OUTPUT_VAT_RC` (2220), and
box RC2 counts both accounts. The control prefixes `TAX`, `TAXREF` and `WHT` join `OpenItemKeys` (one file, LED lane;
keys `TAX:{authorityCode}:{periodCode}`, `TAXREF:{authorityCode}:{periodCode}`, `WHT:{authorityCode}:{periodCode}`).

### 4.2 New business events (rows for SPEC 4.3)

All amounts are minor units of the functional currency unless a `currency` member says otherwise. "REVERSE" is R1's
rule action (`reverse`, docs/spec/ledger.md 12.1): the exact reversal of the live journal of `reversesEventKey`, routed
by its own document date. Every key starts with its event type (R1's `BusinessEventTypes.key` convention); keys
carry entity and period codes (section 0, Clones) and are passed to `BusinessEventDraft`'s explicit-key constructor,
except `ManualJournalApproved`, which uses `BusinessEventDraft.of`. Rules are added to the EG system
ruleset resource (section 4.4); `Rule.journalKind` (section 11.2) is `RULE` unless stated.

| Event type (producer) | Event key, document date | Payload members (record in the producer's API package) | Posts |
|---|---|---|---|
| `ManualJournalApproved` (ledger) | `ManualJournalApproved:{approvalRequestId}` (`BusinessEventDraft.of`, source = the approval request), `documentDate` | `approvalRequestId, documentDate, description, currency, lines[{accountCode, side, amountMinor, description?, taxCode?, taxRole?, taxKey?}], makerId, approverId` | rule `manual-journal`, `journalKind` ADJUSTMENT: each line on `{"code": "{accountCode}"}` with its tags; the router accepts OPEN, SOFT_CLOSED and REOPENED periods for ADJUSTMENT journals and never late-routes them (CLOSED: event FAILED `period_closed`, section 11.1) |
| `RecurringJournalPosted` (close) | `RecurringJournalPosted:{entityCode}:{code}:{periodCode}`, `occurrenceDate` | `recurringJournalId, code, revision, kind, periodCode, occurrenceDate, currency, lines[{accountCode, side, amountMinor, description}], autoReverse, reverseOn` | rule `recurring-journal`: each line on `{"code": "{accountCode}"}`; a foreign currency converts at the occurrence date's rate (R1 `FxConverter`), residue to `FX_ROUNDING`; normal routing (late when the period no longer accepts system journals) |
| `RecurringJournalReversed` (close) | `RecurringJournalReversed:{entityCode}:{code}:{periodCode}`, `reverseOn` | `reversesEventKey, reverseOn` | REVERSE |
| `ExpectedFeesAccrued` (settlement) | `ExpectedFeesAccrued:{entityCode}:{providerCode}:{periodCode}`, `asOf` | `providerPartyId, providerCode, periodCode, asOf, parcels, lines[{feeType, amountMinor}], totalMinor` | Dr `COURIER_FEES_{feeType}` per line / Cr `ACCRUED_COURIER_FEES` `totalMinor` {provider}; net of VAT; untagged |
| `ExpectedFeesAccrualReversed` (settlement) | `ExpectedFeesAccrualReversed:{entityCode}:{providerCode}:{periodCode}`, `reverseOn` | `reversesEventKey, reverseOn` | REVERSE |
| `FxRevalued` (close) | `FxRevalued:{entityCode}:{periodCode}`, `asOf` | `periodCode, asOf, rateKind (CLOSING), lines[{accountCode, accountSystemKey, txnCurrency, txnBalanceMinor, bookedFunctionalMinor, rate (decimal string), fxRateId, revaluedFunctionalMinor, differenceMinor}]` | per line two functional-only lines of kind `REVALUATION` in the line's currency (`txn_amount_minor` 0, ADR-002): the account `+differenceMinor` and `UNREALIZED_FX` `-differenceMinor` |
| `FxRevaluationReversed` (close) | `FxRevaluationReversed:{entityCode}:{periodCode}`, `reverseOn` | `reversesEventKey, reverseOn` | REVERSE |
| `InventoryTrueUpApproved` (close) | `InventoryTrueUpApproved:{entityCode}:{periodCode}`, `asOf` | `periodCode, asOf, snapshotStatementId, approvalRequestId, bookValueMinor, countedValueMinor, inTransitValueMinor, varianceMinor, lines[{sku, countedQty, inTransitQty, unitCostMinor, valueMinor, bookQtyUnknown}]` | `varianceMinor < 0`: Dr `INVENTORY_SHRINKAGE` / Cr `INVENTORY`; `> 0`: the opposite |
| `FeeInvoiceEvidenced` (tax) | `FeeInvoiceEvidenced:{entityCode}:{feeinvKey}`, the document's `issuedOn` | `documentId, externalUuid, internalId, providerPartyId, providerCode, feeinvKey, issuedOn, documentNetMinor, documentVatMinor, statementsNetMinor, statementsVatMinor, pendingVatMinor` | Dr `INPUT_VAT` `documentVatMinor` (tags `EG-VAT-14-IN`, TAX, `feeinvKey`) / Cr `INPUT_VAT_PENDING` `pendingVatMinor` [`feeinvKey`] {provider} (tags `EG-VAT-14-PEND`, TAX, `feeinvKey`); the difference (within tolerance) on `COURIER_FEES_OTHER`, untagged |
| `VatReturnLocked` (tax) | `VatReturnLocked:{entityCode}:{periodCode}`, `periodEnd` | `returnId, periodCode, periodEnd, authorityPartyId, authorityCode, lines[{accountCode, box, amountMinor}], netMinor, openItemKey, snapshotSha256Hex` | per (TAX box, account) one line clearing the selected postings: Dr `OUTPUT_VAT` (O2), Dr `OUTPUT_VAT_RC` or `REVERSE_CHARGE_VAT` (RC2), Cr `INPUT_VAT` (I2), Cr `INPUT_VAT_RC` (I3); then Cr `VAT_PAYABLE` `netMinor` [`TAX:{authorityCode}:{periodCode}`] {authority} when positive, or Dr `VAT_REFUNDABLE` `-netMinor` [`TAXREF:{authorityCode}:{periodCode}`] {authority} when negative; zero lines omitted; untagged |
| `WhtReturnLocked` (tax) | `WhtReturnLocked:{entityCode}:{periodCode}`, `periodEnd` | `returnId, periodCode (2026-Q4), periodEnd, authorityPartyId, authorityCode, boxes{W1, W2, W3}, netMinor, openItemKey` | Dr `WHT_PAYABLE` / Cr `WHT_DUE` `netMinor` [`WHT:{authorityCode}:{periodCode}`] {authority}; untagged |

### 4.3 The VAT return lock snapshot

`snapshot` (stored in `tax.vat_return.snapshot`, hashed into `snapshot_sha256`) holds codes, never uuids:

```json
{"schema": "mizan.tax-return-snapshot/1", "kind": "VAT",
 "entity": {"code": "EG01", "taxId": "..."}, "authority": {"code": "ETA"},
 "period": {"code": "2026-11", "start": "2026-11-01", "end": "2026-11-30"},
 "boxMap": {"id": "EG-VAT-v1", "source": "...", "lastVerified": "..."},
 "watermark": {"entitySeq": 0, "prevPeriodCode": null, "prevEntitySeq": null, "prevPeriodEnd": null},
 "boxes": [{"box": "O1", "amountMinor": 0, "postings": 0,
            "byTaxCode": [{"taxCode": "EG-VAT-14", "amountMinor": 0, "postings": 0}]}],
 "netMinor": 0, "currency": "EGP", "paymentOpenItemKey": "TAX:ETA:2026-11",
 "coverage": {"findings": 0, "resolved": 0,
              "resolutions": [{"findingKey": "...", "type": "...", "resolution": "EXPLAINED", "reasonCode": "...",
                               "documentRef": null, "note": "..."}]},
 "feeInvoices": [{"feeinvKey": "FEEINV:SWIFT:2026-11", "status": "MATCHED", "documentInternalId": "SWF-FI-2026-11"}],
 "lockedOn": "2026-12-07"}
```

`entity.taxId` is `legal_entity.settings.taxRegistrationNumber` (R2a). Canonical form: keys sorted at every level, no
insignificant whitespace, integers for money, ISO dates, UTF-8 (Jackson `ORDER_MAP_ENTRIES_BY_KEYS`,
`SORT_PROPERTIES_ALPHABETICALLY`, no indentation); `snapshot_sha256 = SHA-256(canonical bytes)`. Every GET of a locked
return re-canonicalizes the stored snapshot and recomputes `tax.fn_return_postings` with the stored watermark; it
answers `snapshotVerified` and `ledgerTiesOut` (both must be true; the R2 exit criterion "VAT return drill-downs tie
to the ledger" is this test).

LOCK runs in one transaction under `pg_advisory_xact_lock(hashtextextended('tax-return:' || entity_id, 0))`: refuse
unless REVIEWED (409 `illegal_transition`), coverage has no unresolved finding (409 `coverage_unresolved`, member
`findings`) and no earlier return of the kind is DRAFT or REVIEWED (MZ021); call `LedgerNumbering.numberNow(entityId)`
(section 11.1) so the watermark covers every committed journal; read `watermark = ledger.fn_entity_seq_high_water(entity)`;
compute the boxes with that watermark; build and hash the snapshot; update the row to LOCKED; submit
`VatReturnLocked`; when `net_minor > 0` enqueue `payables.request-tax-payment` (section 5); audit `tax.return_locked`.
A WHT return locks the same way with `WhtReturnLocked`.

### 4.4 Tax tags written by the EG system ruleset (R1 ruleset, changed in R2b)

R1's line template already has `taxCode` (written to `ledger.posting.tax_code`). The DSL gains an optional `tax`
member `{"role": "BASE" | "TAX", "key": KeyExpr}` that needs `taxCode` (parser error otherwise; section 11.2). The
EG system ruleset resource `postingrules/eg-system.json` changes in place (still `EG-SYSTEM` version 1, effective
2016-01-01: every environment is seeded fresh; R2a's `r2a.json` and R2c's `r2c.json` load after it in name order,
r2-integration 9; all ruleset resources are LED-owned) and tags:

| Event | Line | `tax_code` | `tax_role` | `tax_key` |
|---|---|---|---|---|
| `OrderDelivered`, `PartialDelivery` | SALES per line; SHIPPING_INCOME | the line's `taxCode`; `shippingTaxCode` | BASE | `SHIPMENT:{awb}` |
| same | OUTPUT_VAT (one line per tax code) | the code | TAX | `SHIPMENT:{awb}` |
| `ExchangeDelivered` | SALES (new lines), SALES_RETURNS (returned lines), OUTPUT_VAT both ways | per line | BASE / TAX | `SHIPMENT:{awb}` |
| `ReturnPickupRefundPaidByCourier` | SALES_RETURNS, OUTPUT_VAT (debit) | per line | BASE / TAX | `SHIPMENT:{awb}` |
| `RefusalFeeCollected` | REFUSAL_FEE_INCOME, OUTPUT_VAT | the payload's `taxCode` | BASE / TAX | `REFUSALFEE:{awb}` (in the return, outside coverage) |
| `RemittanceVerified`, `StatementRevised` | COURIER_FEES_* (every fee type) | `EG-VAT-14-PEND` | BASE | the FEEINV key of the statement's VAT line |
| same | INPUT_VAT_PENDING | `EG-VAT-14-PEND` (R1 already writes it) | TAX | the same FEEINV key |
| `ClaimRecovered` (FEE allocations) | COURIER_FEES_* (credit), INPUT_VAT_PENDING (credit) | `EG-VAT-14-PEND` | BASE / TAX | the FEEINV key of the line |
| new R2b rules | as in section 4.2 | | | |
| R2a's rules | carry the tags of r2a.md 4.3 from the start (R2a's `r2a.json` uses this DSL member; r2-integration 4.4) | | | |
| every other event | (none) | | | |

The month of a FEEINV key is whatever R1 posts (`statementDate|yyyy-MM`, `documentDate|yyyy-MM` for claim
recoveries); R2b never recomputes it: tie-outs group by the key itself and compare it with fee invoices issued in
that month.

### 4.5 Output-document coverage (EG and KSA)

Sources, one `CoverageSource` bean per country pack: **EG** reads `tax.e_invoice_document` rows with `direction =
'SENT'` and `status = 'VALID'` (ETA Sent documents from the mock sync, e-receipts from ISSUED_DOCUMENTS CSVs);
**KSA** reads R2c's `commerce.v_issued_document_ref` (`order_number, document_kind, document_number, document_uuid,
issued_on, total_minor`; r2-integration 4.5, r2c G8), guarded by `to_regclass` (`NOT_APPLICABLE` while absent). KSA
references carry totals only, so KSA `AMOUNT_MISMATCH` compares totals (sale VAT plus its BASE) and KSA has no
`RETURN_WITHOUT_CREDIT_DOCUMENT` source in R2 (no credit reference on Salla orders): that detector is
`NOT_APPLICABLE` for KSA. Ledger side per order: tagged OUTPUT_VAT postings with key `SHIPMENT:{awb}` in the period,
resolved to the order through `commerce.v_shipment` (`awb` -> `order_number`), plus R2a's `RefundApproved` postings
(key `REFUND:{orderId}`, resolved through `commerce.v_order`); a credit to OUTPUT_VAT is a sale, a debit a return. Documents match orders on `order_reference_normalized` = the order
number without `#`/`SB` and with ASCII digits. Tolerance: 100 minor units on VAT.

| Type | Finding key | Raised when |
|---|---|---|
| `DELIVERED_WITHOUT_DOCUMENT` | `DWD:{orderNumber}` (the order number without its leading `#`, as in test ids) | the order has sale VAT in the period and no VALID `INVOICE`/`RECEIPT` for it (any issue date up to `today`) |
| `RETURN_WITHOUT_CREDIT_DOCUMENT` | `RWCD:{orderNumber}:{awb}` | the order has return VAT in the period (shipment `awb`) and no VALID `CREDIT_NOTE`/`RETURN_RECEIPT` for it |
| `DOCUMENT_WITHOUT_ORDER` | `DWO:{externalUuid}` | a VALID SENT document issued in the period matches no order, or an order with no sale VAT ever posted |
| `AMOUNT_MISMATCH` | `AM:{orderNumber}` | the order has sale VAT in the period and documents, and abs(document VAT - sale VAT) > tolerance |

Resolutions (stored in the period's VAT return, created as DRAFT on first use; for KSA a DRAFT with no boxes, which
cannot be reviewed or locked in R2, section 11.9): `LINKED` (a `documentRef` the user
types, an ETA uuid or receipt number not in the import; kept as text), `EXPLAINED` (a reason code `ISSUED_LATE`,
`CREDIT_PENDING`, `TEST_DOCUMENT`, `NOT_REQUIRED`, `OTHER` and a note of 5..500 characters). A resolution never
changes the ledger or a document. "VAT return vs authority documents" (`tax.fn_vat_vs_authority`): ledger `O2` vs
documented VAT (VALID sale documents minus credit documents of the period), with the difference split into explained
findings, refusal-fee VAT (`REFUSALFEE:` keys: not document-backed by design) and unexplained.

### 4.6 Close computations

Procedures run through C2 (section 6.4) by a holder of `close:prepare`; ACCRUALS, FX_REVALUATION and
INVENTORY_TRUE_UP need the period OPEN (409 `period_not_open`). FX_REVALUATION needs the ACCRUALS task DONE or WAIVED
first (409 `procedure_out_of_order`, member `requires`), because accruals may hold foreign-currency balances. Each
procedure is idempotent through its event keys: a second run returns the first run's keys with `alreadyPosted: true`
(the first payload wins, R1's producer-retry rule), so a later correction is a manual ADJUSTMENT journal.

- **Accruals** (`ACCRUALS`): for every ACTIVE recurring journal with `effective_from <= period end` and
  (`effective_to` null or `>= period start`), submit `RecurringJournalPosted` and, when `auto_reverse`,
  `RecurringJournalReversed` with `reverseOn` = the next period's first day; enqueue `settlement.accrue-expected-fees`
  once per provider with a contract (enqueueOnce `fee-accrual:{entityId}:{periodId}:{providerPartyId}`). Expected
  fees: shipments delivered on or before the period end (FORWARD, EXCHANGE, CASH_COLLECTION) whose AWB is on no
  statement line of a statement dated on or before the period end, priced by R1's fee engine (the calculator
  statement verification uses) with the contract in force on the delivery date (an aggregator's lines: the carrier's
  card plus the aggregator fee); VAT excluded. The task becomes DONE by rule when every submitted event is POSTED
  (evaluated on each checklist read and each CHECKS run).
- **FX revaluation** (`FX_REVALUATION`): for each row of `ledger.fn_fx_exposure(entity, period end)`, the `CLOSING`
  rate of `txnCurrency` to the functional currency dated the period end (`ledger.v_fx_rate`; none: 409
  `fx_rate_missing`, members `currency`, `date`); `revaluedFunctionalMinor = round_half_up(txnBalanceMinor x rate x
  10^(functional digits - transaction digits))`; `differenceMinor = revalued - functionalBalance`; zero differences
  are left out; no rows: the task is DONE with "nothing to revalue". Submits `FxRevalued` and `FxRevaluationReversed`
  (`reverseOn` = next period start); DONE by rule when both are POSTED.
- **Inventory true-up** (`INVENTORY_TRUE_UP`, PRODUCT 4.6 step 5): needs a PUBLISHED STOCK_SNAPSHOT statement with
  `statement_date` = the period end (409 `stock_snapshot_missing`; `snapshotStatementId` picks one when several).
  `countedValue = sum(qtyOnHand x unit cost)` with `commerce.fn_sku_costs_at(entity, period end)` (unknown SKUs: 422
  `unknown_sku`, member `skus`); `inTransitValue = sum(value_minor)` of `commerce.fn_goods_in_transit(entity, period
  end)`; `bookValue` = the INVENTORY balance at the period end (`ledger.fn_account_balances`); `variance = counted +
  inTransit - book`. The proposal (lines per SKU with counted and in-transit quantities and values, the three totals,
  the variance) is stored in the task's `data`; an INVENTORY_TRUE_UP approval opens with `amount = abs(variance)` and
  the task goes IN_PROGRESS; approval submits `InventoryTrueUpApproved` (task DONE when POSTED); rejection sets the task
  BLOCKED with the approver's reason. Variance 0: DONE at once, nothing posted. Non-catalog stock bought on bills
  (R2a's INVENTORY lines without a SKU) is part of the variance by construction; the approver sees it in the totals.
- **Soft close, close, reopen**: section 7.1.

### 4.7 Cash-flow statement (indirect method, Books mode)

For a period range: `CF.OP.NET_INCOME` (P&L result), `CF.OP.DEPRECIATION` (+DEPRECIATION_EXPENSE),
`CF.OP.FX_UNREALIZED` (+UNREALIZED_FX), then working-capital changes as minus the change of each asset line and plus
the change of each liability line between the opening and closing balance sheets: `CF.OP.WC.COURIER`
(`BS.CA.COURIER`), `CF.OP.WC.INVENTORY`, `CF.OP.WC.TAX` (`BS.CA.TAX`, `BS.CL.TAX`), `CF.OP.WC.PAYABLES`,
`CF.OP.WC.ACCRUALS`, `CF.OP.WC.DEPOSITS`, `CF.OP.WC.OTHER` (`BS.CA.OTHER`, `BS.CL.OTHER`, `BS.EQ.CLEARING`);
`CF.INV.EQUIPMENT` (minus the change of equipment cost); `CF.FIN.EQUITY` (change of `BS.EQ.CAPITAL` and
`BS.EQ.RETAINED`); `CF.NET`; `CF.CASH.OPENING`, `CF.CASH.CLOSING` (`BS.CA.CASH`: bank and cash-box ledger accounts and
transfers in transit; a card account is a liability under `BS.CL.PAYABLES`). `CF.NET` must equal the change of
`BS.CA.CASH`; the response carries
`unreconciledMinor` (0 expected, asserted by `FinancialStatementsIT`). Revaluation lines move functional amounts only,
so `CF.OP.FX_UNREALIZED` and the working-capital lines cancel them.

### 4.8 The EG close template (`close/templates/EG-v1.json`)

Generated into `close.close_task` for a REGULAR period on the first C1 read (or the first CHECKS run); an entity
override in `settings.closeTemplate` (same JSON) replaces it for periods not yet generated. `dueBd` counts business
days after the period end (`platform_add_business_days`). Owner roles are display only.

| Ordinal | `task_key` | Kind | Name (en / ar) | Required, severity | Due | Owner role |
|---|---|---|---|---|---|---|
| 10 | `check.events_posted` | CHECK | Business events posted / ترحيل جميع الأحداث المالية | yes, BLOCKING | BD+1 | accountant |
| 20 | `check.bank_reconciled` | CHECK | Bank and card accounts reconciled / تسوية حسابات البنوك والبطاقات | yes, BLOCKING | BD+2 | analyst |
| 30 | `check.no_unverified_statements` | CHECK | Statements verified / مراجعة كشوف الحساب | yes, BLOCKING | BD+2 | analyst |
| 40 | `check.cash_at_courier_aged` | CHECK | Aged cash at couriers claimed or decided / متابعة النقدية المتأخرة لدى شركات الشحن | yes, BLOCKING | BD+3 | analyst |
| 50 | `check.suspense_zero` | CHECK | Suspense is zero / تصفية الحساب المعلق | yes, BLOCKING | BD+3 | accountant |
| 60 | `check.open_items_tie` | CHECK | Open items tie to postings / مطابقة البنود المفتوحة للقيود | yes, BLOCKING | BD+3 | accountant |
| 70 | `check.ap_advances_tie` | CHECK | Bills and advances tie to the ledger / مطابقة الفواتير والعهد للدفاتر | yes, BLOCKING | BD+3 | accountant |
| 80 | `procedure.accruals` | PROCEDURE | Accruals and recurring journals / المستحقات والقيود المتكررة | yes, BLOCKING | BD+3 | accountant |
| 90 | `procedure.fx_revaluation` | PROCEDURE | FX revaluation / إعادة تقييم أرصدة العملات الأجنبية | yes, BLOCKING | BD+4 | accountant |
| 100 | `procedure.inventory_true_up` | PROCEDURE | Inventory true-up / تسوية المخزون مع الجرد | yes, BLOCKING | BD+4 | accountant |
| 110 | `check.inventory_true_up` | CHECK | Inventory variance approved / اعتماد فروق الجرد | yes, BLOCKING | BD+4 | finance_manager |
| 120 | `check.fee_vat_pending` | CHECK | Fee VAT pending evidence reviewed / ضريبة رسوم الشحن بانتظار الفواتير | no, INFO | BD+4 | accountant |
| 130 | `check.output_coverage` | CHECK | Output documents cover sales and returns / تغطية مستندات المبيعات والمرتجعات | yes, BLOCKING | BD+4 | accountant |
| 140 | `manual.vat_return_locked` | MANUAL | VAT return locked / إقفال إقرار ضريبة القيمة المضافة | yes, BLOCKING | BD+5 | finance_manager |
| 150 | `check.journals_numbered` | CHECK | Every journal numbered / ترقيم جميع القيود | yes, BLOCKING | BD+5 | accountant |
| 160 | `check.trial_balance` | CHECK | Trial balance balances / توازن ميزان المراجعة | yes, BLOCKING | BD+5 | finance_manager |
| 170 | `manual.late_postings_reviewed` | MANUAL | Late postings booked into this period reviewed / مراجعة القيود المتأخرة المرحلة لهذه الفترة | no, INFO | BD+5 | finance_manager |

`manual.late_postings_reviewed` lists journals booked into this period with `late = true` (they came from earlier
periods), so it is done while this period is still open.

## 5. Jobs (rows for SPEC 4.2)

The payload record lives in the API package of the module that handles the job (the enqueuer depends on it; section
13.5), except `tax.TaxPaymentRequest`, which R2a defines in tax's API package with the members below (r2-integration
4.5). Jobs are `public.work_item` rows run by `JobRunner` under `EntityScope.runWithAll`; every handler is idempotent
(event keys, natural keys or `JobQueue.enqueueOnce(type, dedupeKey, payload)`).

| Job type | Enqueued by | Handled by | Payload (record) |
|---|---|---|---|
| `platform.audit-chain` | platform scheduler every 5 s for each tenant returned by `platform_audit_unchained_tenants(100)` (enqueueOnce key `audit-chain`, tenant-bound); the seed builder | platform chainer: calls `platform_audit_chain_batch(500)` until it returns less than 500 or 2 s pass; re-enqueues itself when rows remain | `platform.AuditChainRun()` |
| `reporting.send-daily-flash` | reporting scheduler (single runner, advisory lock) each minute, for the (tenant, entity) pairs returned by `platform_daily_flash_subscriptions()` (SECURITY DEFINER, ids and time zones only) whose entity-local time is past 08:00 (enqueueOnce `flash:{entityId}:{businessDate}`) | reporting: renders the flash of `businessDate` once and calls `Outbox.queueEmail` (simulated outbox) for each user of the entity setting `dailyFlash.recipientUserIds` who still holds `reports:read` on the entity | `reporting.SendDailyFlash(entityId, businessDate)` |
| `settlement.accrue-expected-fees` | close (ACCRUALS procedure), one per provider | settlement: prices delivered, unremitted parcels (section 4.6), submits `ExpectedFeesAccrued` and `ExpectedFeesAccrualReversed`; nothing to accrue: no event | `settlement.AccrueExpectedFees(entityId, periodId, periodCode, periodEnd, nextPeriodStart, providerPartyId)` |
| `close.process-stock-snapshot` | intake on publish, kind STOCK_SNAPSHOT | close: validates SKUs against `commerce.fn_sku_costs_at` (unknown SKUs are listed on the statement's work item), records the statement id in the period's `procedure.inventory_true_up` task (`data.snapshotStatementId`); posts nothing | `intake.StatementPublished` |
| `tax.process-issued-documents` | intake on publish, kind ISSUED_DOCUMENTS | tax: inserts one `e_invoice_document` row per line (`source = RECEIPT_CSV`, `direction = SENT`, `document_type` RECEIPT or RETURN_RECEIPT), `on conflict do nothing` on the uuid key | `intake.StatementPublished` |
| `tax.sync-eta` (R2a's job, extended) | as R2a 5.1 (manual trigger `POST /api/e-invoices` with `{"action": "SYNC"}`, r2-integration 7.1), plus enqueueOnce `eta-sync:{entityId}:SENT` from the same listener and scheduler | tax: R2a handles `direction = RECEIVED`; R2b adds `SENT` (same paging, rate limiter and windows; stores `connector.config.sentSyncedThrough`; inserts SENT rows with `order_reference` from the document's sales-order reference). After a RECEIVED page that touched an INVOICE of a provider party it enqueues `tax.fee-invoice-tieout` for the document's month. A RECEIVED document whose issuer is a PROVIDER party (courier or aggregator) is a fee invoice: the sync does not enqueue `payables.create-draft-bill` for it (section 13.3) | `tax.SyncEtaDocuments(entityId, direction, fromDate, toDate, continuationToken)` |
| `tax.fee-invoice-tieout` | `tax.sync-eta` (RECEIVED), the tax nightly scheduler for the previous month | tax: evaluates `tax.fn_fee_invoice_tieout`; for each MISMATCH it enqueues `disputes.raise-exceptions` with one FEE_INVOICE_MISMATCH draft (idempotent on the evidence key); it never confirms a match (T6 `FEE_INVOICE_CONFIRM` does) | `tax.FeeInvoiceTieoutRequest(entityId, keyMonth)` |
| `disputes.raise-exceptions` (R1) | now also tax | disputes: new type FEE_INVOICE_MISMATCH, evidence key `FEE_INVOICE_MISMATCH:{providerCode}:{yyyy-mm}`, exposure = document total - statements total (absolute), window `claimWindowsBd.FEE_INVOICE_MISMATCH` (default 20 BD) | `disputes.RaiseExceptions` (R1) |
| `payables.request-tax-payment` | tax at LOCK of a VAT or WHT return with `net_minor > 0` | payables (R2a): a payment of kind TAX, REQUESTED, to the authority party for `openItemKey`, allocation account `accountSystemKey`, due `dueOn`, idempotent on `returnId` | `tax.TaxPaymentRequest(entityId, returnId, returnKind, authorityPartyId, periodCode, openItemKey, accountSystemKey, amountMinor, currency, dueOn)` |
| `postingrules.repost` | postingrules after a RULESET_ACTIVATION approval, one per OPEN regular period whose end is on or after `effective_from` (enqueueOnce `repost:{rulesetId}:{periodId}`) | postingrules: for each POSTED event of the period with `document_date >= effective_from` whose live journal used another ruleset version, R1's repost (docs/spec/ledger.md 9.9) in batches of 200, one transaction per batch; events whose live journal sits in a SOFT_CLOSED, CLOSED or REOPENED period are skipped and counted; audit `postingrules.repost_completed {rulesetId, periodId, reposted, unchanged, skippedClosed, failed}` | `postingrules.RepostPeriod(entityId, rulesetId, periodId)` |
| `close.run-checks` | close's `ClockAdvanceListener` and nightly scheduler, for each entity's earliest non-CLOSED REGULAR period that ended before `today` | close: runs the 12 checks as RULE and updates the CHECK and PROCEDURE tasks | `close.RunChecks(entityId, periodId)` |
| `banking.reconcile-period` | close, after a period moves to CLOSED (also after a re-close) | banking: every MATCHED bank line of the entity with `value_date <= periodEnd` becomes RECONCILED (R1's terminal state, "set when the period closes"); audit `banking.lines_reconciled {periodId, count}` | `banking.ReconcilePeriod(entityId, periodId, periodEnd)` |

Without R2a, `payables.request-tax-payment` has no handler and its `work_item` goes DEAD after its retries; R2b's own
tests assert the `work_item` row, and the tour needs R2a (section 0).

## 6. REST endpoints

Conventions: problem+json; `If-Match` on every command that changes a versioned row (428 `if_match_required` when
missing, 412 `stale_version` when stale); `Idem` = `@Idempotent` (`Idempotency-Key` required, 422
`idempotency_key_reused`); `@RequiresMode(BOOKS)` answers 404 for FINANCE_OPS entities; the entity comes from
`X-Mizan-Entity`; every command audits `module.verb`. Lists of unbounded size use `CursorPage`. Paths and counts follow
r2-integration 7.1: R2b adds **19** endpoints (ledger 1, posting rules 3, tax 6, close 7, reporting 2, platform 0) and
widens R1 endpoints where 6.6 says so. Every approval is decided through R1's
`POST /api/approval-requests/{id}/decisions` (no R2b decision endpoint).

### 6.1 Ledger

| # | Method and path | Permission | Request -> response | Notes and problems |
|---|---|---|---|---|
| L1 | `POST /api/journals` | `journals:create` | `ManualJournalRequest {documentDate, description (5..200), currency, lines[{accountId, side (DEBIT/CREDIT), amountMinor (> 0), description?, taxCode?, taxRole?, taxKey?}] (2..50)}` -> 201 `ManualJournalSubmission {approvalRequestId, state, targetPeriodId, targetPeriodCode, totalMinor, currency}` | Idem. Every manual journal is an ADJUSTMENT journal (R1's kind). Validates: balance per currency (422 `unbalanced_journal_request`), postable, active, non-control accounts of the entity (422 `control_account_not_allowed`, `account_not_postable`), tax tags all or none with a known role and code (422 `invalid_tax_tag`); then `ledger.fn_assert_period_accepts(entity, documentDate)` in the same transaction: MZ001 -> 409 `/problems/period-closed` with `periodId`; no period: 422 `period_not_found`. Opens a MANUAL_JOURNAL approval with `Approvals.open` (subject id = a new UUIDv7, amount = total debits; payload = the lines with account codes); `beforeDecision` asserts the period again (409 `/problems/period-closed`); `onApproved` submits `ManualJournalApproved`. Audit `journal.manual_submitted` |

R1's `GET /api/journals` (which already filters `late`) gains the filter `originalPeriodId` and the field
`originalPeriodCode`: the late-postings report is `GET /api/journals?late=true&originalPeriodId={id}` (no new endpoint).

### 6.2 Posting rules (R1's GETs return the new columns)

| # | Method and path | Permission | Request -> response | Notes and problems |
|---|---|---|---|---|
| P1 | `POST /api/posting-rulesets` | `rules:author` | `{basedOnId, definition?}` -> 201 `PostingRulesetDetail {id, code, versionNo, kind, purpose, state, effectiveFrom, effectiveTo, definition, definitionSha256, basedOnId, simulation, simulatedDefinitionSha256, simulatedPeriodId, simulatedAt, proposalReason, proposedBy, proposedAt, approvalRequestId, approvedBy, approvedAt, version}` | Copies the based-on version's definition (or takes `definition`) into a DRAFT CUSTOM ruleset: code `{entityCode}-CUSTOM` when based on a SYSTEM ruleset, else the based-on code; `version_no` = max + 1 for the code. 409 `ruleset_draft_exists` (one DRAFT or SIMULATED per entity and purpose), 409 `opening_ruleset_read_only` (purpose OPENING), 422 `ruleset_invalid` with `errors[{ruleId, pointer, message}]` (R1's `RulesetParser`). Audit `ruleset.draft_created` |
| P2 | `PUT /api/posting-rulesets/{id}` | `rules:author` | `{definition}` -> `PostingRulesetDetail` | If-Match (`version`). DRAFT or SIMULATED only (SIMULATED returns to DRAFT and its simulation columns are cleared); 409 `ruleset_not_editable`, 422 `ruleset_invalid`. Audit `ruleset.draft_edited` |
| P3 | `POST /api/posting-rulesets/{id}/transitions` | `rules:author` | `{to: "SIMULATED", periodId}` or `{to: "PROPOSED", effectiveFrom, reason (5..500)}` -> `PostingRulesetDetail` (for SIMULATED plus `simulationResult {rulesetId, periodId, periodCode, definitionSha256, events, changedEvents, unchangedEvents, failedEvents[{businessEventId, eventType, eventKey, error}], accounts[{accountId, accountCode, nameEn, nameAr, liveDebitMinor, liveCreditMinor, simulatedDebitMinor, simulatedCreditMinor, differenceMinor}], sample[{businessEventId, eventKey, liveLines[], simulatedLines[]}] (20 max)}`) | If-Match. **SIMULATED**: evaluates the draft over the period's POSTED events in memory (read only; any period, closed ones included); `accounts` is the trial-balance diff; stores `simulation` (the result without `sample`), `simulated_definition_sha256`, `simulated_period_id`, `simulated_at`, `simulated_by`; the state becomes SIMULATED only when `failedEvents` is empty (else it stays DRAFT and the result is still returned). 422 `simulation_too_large` above 20,000 events. Budget 10 s for the demo month. Audit `ruleset.simulated`. **PROPOSED**: needs SIMULATED with `simulated_definition_sha256 = definition_sha256` (409 `simulation_stale`); MZ023 -> 409 `ruleset_effective_date` (`retroactive`: `effectiveFrom` on or before the end of the latest SOFT_CLOSED, CLOSED or REOPENED period; `overlap`: on or before the ACTIVE version's `effective_from`). Stores `proposal_reason`, opens RULESET_ACTIVATION with `Approvals.openForReview` (owner). Audit `ruleset.proposed`. Any other `to`: 409 `illegal_transition` |

### 6.3 Tax

| # | Method and path | Permission | Request -> response | Notes and problems |
|---|---|---|---|---|
| T1 | `GET /api/vat-returns` | `tax:read` | `?kind&state` -> `PageResponse<VatReturnSummary {id, kind, periodCode, periodStart, periodEnd, state, netMinor, currency, dueOn, lockedOn, filedOn, filingReference, version}>` | order `period_end desc` |
| T2 | `POST /api/vat-returns` | `tax:prepare` | `{kind, periodId}` -> 201 (new) or 200 (rebuilt) `VatReturnDetail` | Builds a DRAFT or rebuilds a DRAFT or REVIEWED one (REVIEWED returns to DRAFT). VAT: `periodId` is a month; WHT: the last month of a calendar quarter (422 `not_quarter_end`). 409 `period_not_ended` (period end `>= today`), 409 `tax_return_locked` (MZ022), 409 `previous_return_open` (member `previousReturnId`: an earlier return of the kind exists and is not LOCKED or FILED). A KSA entity gets a DRAFT with no boxes (section 11.9). Audit `tax.return_built` |
| T3 | `GET /api/vat-returns/{id}` | `tax:read` | without `box` -> `VatReturnDetail {..summary, boxMap{id, source, lastVerified}, boxes[{box, labelEn, labelAr, amountMinor, postings, byTaxCode[{taxCode, amountMinor, postings}]}], watermark{entitySeq, prevEntitySeq, prevPeriodEnd}, coverage{findings, unresolved}, feeInvoices[{feeinvKey, providerCode, status}], snapshotSha256Hex, snapshotVerified, ledgerTiesOut, settlementJournalId, paymentOpenItemKey, taxPayment{state, paymentId} or null, builtBy, reviewedBy, lockedBy, filedBy, version}`; with `?box&taxCode&cursor&limit<=200` -> the same detail plus `lines: CursorPage<ReturnLine {postingId, journalId, journalNumber, documentDate, periodCode, accountCode, taxCode, taxRole, taxKey, amountMinor, source{module, type, id, label}}>` | ETag. `taxPayment` reads `payables.v_payment` when it exists (`to_regclass` guard), else null. The `lines` page is the drill-down (r2-integration 7.1 tax #5); a LOCKED return uses its stored watermark. 422 `box_required` when `taxCode` or `cursor` comes without `box` |
| T4 | `POST /api/vat-returns/{id}/transitions` | to DRAFT: `tax:prepare`; REVIEWED, LOCKED, FILED: `tax:lock` | `{to, filingReference?, filedOn?, note?}` -> `VatReturnDetail` | If-Match. LOCK as in section 4.3. 409 `illegal_transition`, 409 `coverage_unresolved` (`findings`), 409 `box_map_missing` (KSA), MZ021 -> 409 `tax_return_out_of_order`, MZ022 -> 409 `tax_return_locked`, 422 `filing_reference_invalid`. Audits `tax.return_reviewed`, `tax.return_locked`, `tax.return_filed`, `tax.return_reopened` |
| T5 | `GET /api/tax-evidence` | `tax:read` | `?view=FEE_INVOICES&keyMonth=2026-11` -> `{view, feeInvoices: List<FeeInvoiceTieout {providerPartyId, providerCode, providerName, keyMonth, feeinvKey, statementsNetMinor, statementsVatMinor, pendingVatMinor, pendingSince, ageBd, document{id, internalId, issuedOn, netMinor, vatMinor} or null, differenceNetMinor, differenceVatMinor, toleranceMinor, status, exceptionId}>}`; `?view=OUTPUT_COVERAGE&periodId` -> `{view, coverage: OutputCoverage {periodId, periodCode, countryPack, findings[{findingKey, type, orderNumber, awb, shipmentId, documentId, documentRef, ledgerNetMinor, ledgerVatMinor, documentNetMinor, documentVatMinor, differenceVatMinor, eventDate, resolution, reasonCode, resolutionNote, resolvedBy, resolvedAt}], counts{total, unresolved, byType}, comparison{ledgerVatMinor, documentedVatMinor, differenceMinor, explainedMinor, notDocumentBackedMinor, unexplainedMinor}, sources{etaSent, receiptCsv, issuedDocumentRefs, lastSyncAt}}}` | r2-integration 7.1 tax #7. Default `keyMonth`: the month before the month of `today`. `comparison` is the report "VAT return vs authority documents". 422 `view_required` |
| T6 | `POST /api/tax-evidence/resolutions` | `tax:prepare` | `{kind: "FEE_INVOICE_CONFIRM", feeinvKey, documentId}` -> `FeeInvoiceTieout`; `{kind: "COVERAGE_RESOLUTION", periodId, findingKey, resolution (LINKED/EXPLAINED), documentRef?, reasonCode?, note}` -> the finding | r2-integration 7.1 tax #8. **FEE_INVOICE_CONFIRM**: needs status CANDIDATE for that document (409 `tieout_not_candidate`, member `status`); submits `FeeInvoiceEvidenced` (key `FeeInvoiceEvidenced:{entityCode}:{feeinvKey}`); repeating it for a MATCHED key returns the match (200). Audit `tax.fee_invoice_matched`. **COVERAGE_RESOLUTION**: creates and builds the period's VAT DRAFT when absent; 404 `finding_not_found`; 409 `tax_return_locked`; 422 validation; upsert per finding key. Audit `tax.coverage_resolved` |

The document list is R2a's `GET /api/e-invoices` (r2-integration 4.2: filters `direction`, `source`, `countryPack`,
`status`, `evidenceStatus`, `issuedFrom/To`, `counterpartyPartyId`, `id`); R2b fills it with `direction=SENT` rows
and counts no endpoint for it. r2b's former `/api/e-invoice-documents` does not exist.

### 6.4 Close

| # | Method and path | Permission | Request -> response | Notes and problems |
|---|---|---|---|---|
| C1 | `GET /api/periods/{periodId}/checklist` | `close:read` | -> `CloseChecklist {period{id, code, start, end, status, version, isLatestClosed, closeCount}, tasks[{id, taskKey, kind, checkKey, procedure, nameEn, nameAr, ordinal, required, severity, dueOn, ownerRole, state, lastCheck{status, violations, evidence[], checkedAt, checkedBy}, data, waiver{approvalRequestId, reason, state}, completedBy, completedAt, version}], readiness{softClose{ready, blockers[]}, close{ready, blockers[]}}, latePostings{count, amountMinor}}` | ETag = period version. Generates the tasks from the template on first read (insert on conflict do nothing). 404 `period_not_found` for the OPENING period |
| C2 | `POST /api/periods/{periodId}/procedures/{procedure}` | `close:prepare` | `procedure` = `CHECKS`, `ACCRUALS`, `FX_REVALUATION`, `INVENTORY_TRUE_UP` (body `{snapshotStatementId?}`) -> `ProcedureResult {procedure, taskId, taskState, summary, eventKeys[], alreadyPosted, approvalRequestId, checks[{checkKey, status, violations, evidence[]}]}` | CHECKS runs in OPEN, SOFT_CLOSED and REOPENED periods; the others need OPEN (409 `period_not_open`, member `status`). 409 `procedure_out_of_order`, 409 `fx_rate_missing`, 409 `stock_snapshot_missing`, 422 `unknown_sku`, 409 `approval_pending`. Audits `close.checks_run`, `close.procedure_run` |
| C3 | `POST /api/close-tasks/{taskId}/transitions` | `close:prepare` | `{to (IN_PROGRESS/DONE/BLOCKED/WAIVED), reason?}` -> `CloseTask`, or 202 `{approvalRequestId}` for WAIVED | If-Match. WAIVED opens CLOSE_WAIVER (`Approvals.openForReview`); the task moves when the owner approves. MZ024 -> 409 `close_task_transition_refused` (`illegal_transition`, `check_not_passed`, `waiver_not_approved`). Audit `close.task_transitioned` |
| C4 | `POST /api/periods/{periodId}/transitions` | SOFT_CLOSED, CLOSED: `close:close`; REOPENED: `periods:reopen` | `{to, reason?}` -> `PeriodTransition {periodId, from, to, status, version, closeCount, balances{recomputed, accounts, debitMinor, creditMinor, frozenAt} or null, approvalRequestId or null}` | If-Match (period version). Section 7.1. 409 `close_blocked` (`blockers[{taskKey, state, lastCheckStatus}]`), 409 `period_transition_refused` (`rule`), 409 `approval_pending`. REOPENED is checked at once (refusals answer 409) and answers 202 with the PERIOD_REOPEN request (`Approvals.openForReview`); the period moves when the owner approves with step-up |
| C5 | `GET /api/recurring-journals` | `close:read` | `?state` -> `PageResponse<RecurringJournal {id, code, revision, nameEn, nameAr, kind, currency, dayOfPeriod, autoReverse, lines[{accountCode, accountName, side, amountMinor, description}], totalMinor, effectiveFrom, effectiveTo, state, createdBy, activatedBy, version}>` | |
| C6 | `POST /api/recurring-journals` | `journals:create` | `{code, nameEn, nameAr, kind, currency, dayOfPeriod, autoReverse, lines[{accountId, side, amountMinor, description}], effectiveFrom, effectiveTo?}` -> 201 `RecurringJournal` | DRAFT; a known `code` makes revision n + 1 (an older DRAFT of the code is RETIRED by rule). 422 `control_account_not_allowed`, `account_not_postable`, `unbalanced_journal_request`; 409 `books_mode_required` (DEPRECIATION on a FINANCE_OPS entity). Audit `recurring.created` |
| C7 | `POST /api/recurring-journals/{id}/transitions` | `journals:approve` | `{to (ACTIVE/RETIRED), effectiveTo?}` -> `RecurringJournal` | If-Match. ACTIVE by someone other than the creator (constraint -> 409 `segregation_of_duties`, rule `self_activation`); activating revision n + 1 retires the ACTIVE one (`effective_to` = the day before the new `effective_from`). Audits `recurring.activated`, `recurring.retired` |

### 6.5 Reporting

| # | Method and path | Permission | Request -> response | Notes |
|---|---|---|---|---|
| R1 | `GET /api/reports/financial-statements` | `reports:read`, BOOKS | `?statement=PL&fromPeriodId&toPeriodId&compare=PRIOR_PERIOD/PRIOR_YEAR/NONE&lang=en/ar/bilingual`; `?statement=BS&periodId&compare&lang`; `?statement=CF&fromPeriodId&toPeriodId&lang` -> `FinancialStatement {statement, entity{code, nameEn, nameAr}, currency, lang, columns[{key, fromPeriodCode, toPeriodCode, frozen}], sections[{code, nameEn, nameAr, lines[{code, nameEn, nameAr, amounts{current, comparative}, accounts}], subtotal{current, comparative}}], totals{netIncome{current, comparative}}, unmappedAccounts[], generatedOn}`; BS adds `balanced`, `openingBalanceClearingMinor`; CF adds `unreconciledMinor` | r2-integration 7.1 reporting #1. `frozen` = every period of the column is CLOSED (frozen balances read). BS: assets = liabilities + equity, asserted; `openingBalanceClearingMinor` is the balance of OPENING_BALANCE_CLEARING (3900) at the period end: not 0 means the go-live trial balance was partial (Books mode expects a full one), and the page says so (section 8). CF: section 4.7. 422 `statement_required` |
| R2 | `GET /api/reports/daily-flash` | `reports:read` | `?date` (default `today`; shows the day before) -> `DailyFlash {entityId, businessDate, reportDate, tiles{deliveredCod{parcels, amountMinor}, rto{parcels}, remittances[{providerCode, expectedMinor, receivedMinor, overdueItems}], moneyAccounts[{code, name, currency, balanceMinor}], paymentsDue{status, count, amountMinor}, chequesDue{status, count, amountMinor}, approvalsWaiting{count, amountMinor}, claimsNearWindow{count, exposureMinor}}, recipients{count, includesMe}}` | one query per tile: `commerce.v_shipment`; `ledger.v_open_item` (`REMIT:`) and `banking.v_match_group`; `ledger.fn_account_balances` with `banking.v_money_account`; `payables.v_payment` (`NOT_APPLICABLE` without R2a); `approval_request`; `disputes.v_exception` (deadline within 5 BD) |

`POST /api/exports` (R1) gains `target = ZOHO_BOOKS_JOURNAL_CSV` (section 11.8) and `scope = SUBLEDGER` (default, R1
behaviour: bank-side journals and OPENING_BALANCE_CLEARING excluded) or `FULL` (every journal; BOOKS entities only,
409 `books_mode_required`). The batch key stays `export:{target}:{entityId}:{period}:{version}`; for a CLOSED period
`{version}` is `c{close_count}` (R2b), so re-exporting a closed period returns the same document (`reused: true`, same
checksum) until a reopen and re-close makes `c2`; other periods keep R1's rule.

### 6.6 Platform (no new endpoint; R1 endpoints widened)

| R1 endpoint | R2b change |
|---|---|
| `GET /api/audit-events` (`audit:read`) | the response gains `chain: AuditChainStatus {chainedCount, verifiedThroughSeq, firstBrokenSeq, intact, unchainedCount, oldestUnchainedAt, lagSeconds, checkedAt}` from `platform_audit_chain_verify()`; `lagSeconds` = real time since the oldest unchained row (0 when none). Replaces b X1 (r2-integration 7.1) |
| `PUT /api/entities/{id}/settings` (`admin:settings`) | accepts `mode` (MZ008 rule `mode_locked_after_go_live` -> 409 `immutable`), `close.cashAtCourierThresholdBd`, `close.feeVatPendingThresholdBd`, `closeTemplate` (override), `exports.zohoBooks.accountMap`, `dailyFlash.recipientUserIds` (2.4; 422 `recipient_not_eligible`; audit `entity.settings_changed`). Replaces b X2 |
| `POST /api/auth/demo-login`, `POST /api/demo/reset` | `{persona, scenario?}` and `{scenario?}`: `going-live` default, `month-end`; 404 `unknown_scenario` |

### 6.7 Permissions, roles and approval subjects

New `Permission` constants (`*` = `isApproval()`; none of them `isMoney()`); `Permission.MODULES` gains `close`. These
rows are r2-integration 6.1's R2b rows; `tax:read` and `tax:prepare` are defined once (R2a creates them, R2b widens
their use).

| Permission | Module | owner | finance_manager | accountant | analyst | treasurer | auditor | admin |
|---|---|---|---|---|---|---|---|---|
| `close:read`, `tax:read` | close, tax | x | x | x | x | x | x | |
| `close:prepare` (checks, procedures, task transitions, waiver requests) | close | | x | x | | | | |
| `close:close` (soft close, close) | close | | x | | | | | |
| `periods:reopen` (request) | close | | x | | | | | |
| `journals:create` (manual journals, recurring templates) | ledger | | x | x | | | | |
| `journals:approve` * | ledger | | x | | | | | |
| `rules:author` | postingrules | | x | | | | | |
| `tax:prepare` (build, tie-out confirm, coverage resolutions) | tax | | x | x | | | | |
| `tax:lock` (review, lock, file) | tax | | x | | | | | |

The owner decides PERIOD_REOPEN, CLOSE_WAIVER, RULESET_ACTIVATION and the second levels through the existing
`approvals:final`. `RolesTest` encodes this table; the admin role still holds no approval permission.

New `ApprovalSubjectTypes` and their seeded policies (`V165`, R1's rules JSON `{"levels": [{"level", "permission",
"maxAmountMinor"?}], "autoApproveCeilingMinor"?}`; no R2b policy sets `autoApproveCeilingMinor`, and requests without
an amount use `Approvals.openForReview`, so nothing here auto-approves; `"stepUp": true` is R2a's optional top-level
member enforced on `POST /api/approval-requests/{id}/decisions`: 403 `step_up_required`, member `maxAgeSeconds` 300,
r2-integration 6.2). SA01 copies are R2c's `c10`-`c14` (SAR amounts, `V169`):

| Subject | Handler module | Amount | Policy (id suffix) |
|---|---|---|---|
| `MANUAL_JOURNAL` | ledger | total debits (`Approvals.open`) | `301`: level 1 `journals:approve` `maxAmountMinor` 25,000,000; level 2 `approvals:final` |
| `INVENTORY_TRUE_UP` | close | abs(variance) (`Approvals.open`) | `302`: level 1 `journals:approve` `maxAmountMinor` 5,000,000; level 2 `approvals:final` |
| `CLOSE_WAIVER` | close | none (`openForReview`) | `303`: level 1 `approvals:final` |
| `PERIOD_REOPEN` | close (calls `ledger.Periods`) | none (`openForReview`) | `304`: level 1 `approvals:final`, `"stepUp": true` |
| `RULESET_ACTIVATION` | postingrules | none (`openForReview`) | `305`: level 1 `approvals:final` |

Each subject has an `ApprovalSubjectHandler` (`defaultPermission`, `beforeDecision`, `onApproved`, `onRejected`);
deciders are checked through `UserGrants`. A maker deciding their own request answers 409 `segregation_of_duties`, `rule`
`maker_cannot_decide` (SPEC 2.5, R1 `ApprovalService`); handlers re-check their own preconditions in
`beforeDecision` (the period is still the latest CLOSED; the ruleset is still PROPOSED with the same definition hash;
the true-up proposal is unchanged).

## 7. State machines

Every transition audits `module.verb` with `{from, to}` and the actor kind; RULE transitions use `Actor.rule()`.

### 7.1 Period (`ledger.fiscal_period`; R1's `PeriodStatus`, docs/spec/ledger.md 8.2)

R1's machine is the contract; R2b implements its R2b rows in `ledger.Periods` (Java API called by close) with the
version compare-and-set and audit. There is no transition trigger (ledger.md 7.4 and D10: the clone restores statuses
with a plain update); the database enforces acceptance through R1's posting trigger (MZ001).

| From -> to | Trigger and actor | Preconditions | Effects | Audit |
|---|---|---|---|---|
| OPEN -> SOFT_CLOSED | C4, `close:close` | every earlier REGULAR period CLOSED (`earlier_period_not_closed`); a CHECKS run inside the command; every PROCEDURE task DONE or WAIVED and every BLOCKING CHECK task PASS, NOT_APPLICABLE or WAIVED (409 `close_blocked`) | RULE and REVERSAL journals dated in it are routed to the next OPEN or REOPENED period with `late = true` (R1 router); ADJUSTMENT journals still post into it; `Periods.ensureThrough(entity, period end + 1 month)` makes sure the next month exists and is OPEN | `period.soft_closed` |
| SOFT_CLOSED -> CLOSED | C4, `close:close` | `LedgerNumbering.numberNow`; a CHECKS run; every required task DONE or WAIVED (409 `close_blocked`); earlier periods CLOSED | R1's `PeriodCloser` (ledger.md 10.2): `period_balance` written, `closed_at/by`, `close_count + 1`; every posting refused (MZ001); `banking.reconcile-period` enqueued | `period.closed {recomputed: false}` |
| CLOSED -> REOPENED | C4 by `periods:reopen` opens PERIOD_REOPEN; the owner's decision with step-up performs it (`onApproved`) | the latest CLOSED period of the entity (`not_latest_closed`, checked first, then `opening_period` for the OPENING period); checked at request time and again in `beforeDecision` | `reopened_at/by`; the period accepts every journal like OPEN (R1: `acceptsEventPostings`); journals routed late from earlier periods may land in it; its frozen `period_balance` rows stay until the re-close rewrites them (reports read live balances for a REOPENED period) | `period.reopen_requested`, `period.reopened` |
| REOPENED -> CLOSED | C4, `close:close` | as SOFT_CLOSED -> CLOSED | `period_balance` deleted and recomputed (R1 10.2); response `balances.recomputed = true`; `close_count` 2 after the first reopen | `period.closed {recomputed: true, previousFrozenAt}` |
| OPEN -> CLOSED | R1 only: the go-live posting closes the OPENING period; C4 refuses it for REGULAR periods | | | |

Any other pair: 409 `period_transition_refused` (`illegal_transition`). Every transition takes
`pg_advisory_xact_lock(hashtextextended('close:' || entity_id, 0))` first, then numbering's exclusive per-entity lock
(`ledger.number-journals:{entityId}`, which waits for in-flight postings), then R1's `FOR UPDATE` on the period row;
the numbering job takes only its own lock, so the order cannot deadlock. The period row's `version` is the If-Match
value. RECONCILED bank lines stay RECONCILED after a reopen; a correction inside a reopened period is an ADJUSTMENT
journal.

### 7.2 Close task (`close.close_task`)

| From -> to | Actor | Rule |
|---|---|---|
| NOT_STARTED -> IN_PROGRESS | `close:prepare` | MANUAL and PROCEDURE tasks |
| NOT_STARTED, IN_PROGRESS, BLOCKED -> DONE | RULE for CHECK (last status PASS or NOT_APPLICABLE) and PROCEDURE (procedure completed, approval granted); `close:prepare` for MANUAL | MZ024 `check_not_passed` |
| NOT_STARTED, IN_PROGRESS -> BLOCKED | RULE (check FAIL, true-up rejected) or `close:prepare` with a reason | |
| BLOCKED -> IN_PROGRESS | `close:prepare` | |
| DONE -> BLOCKED | RULE, when a re-run CHECK fails while the period is not CLOSED | |
| NOT_STARTED, IN_PROGRESS, BLOCKED -> WAIVED | the owner approves CLOSE_WAIVER requested by `close:prepare` (reason 5..500 characters); INFO tasks never need a waiver | MZ024 `waiver_not_approved`; WAIVED is final |

A task of a CLOSED period never changes (MZ001). Audit `close.task_transitioned`.

### 7.3 VAT and WHT return (`tax.vat_return`)

| From -> to | Actor | Rule | Audit |
|---|---|---|---|
| (none) -> DRAFT, DRAFT -> DRAFT (rebuild) | `tax:prepare` (T2), or the first coverage resolution (T6 `COVERAGE_RESOLUTION`) | period ended; previous return of the kind LOCKED or FILED | `tax.return_built` |
| DRAFT -> REVIEWED | `tax:lock` (T4) | a build exists after the latest resolution | `tax.return_reviewed` |
| REVIEWED -> DRAFT | `tax:prepare` (T4 or a rebuild) | | `tax.return_reopened` |
| REVIEWED -> LOCKED | `tax:lock` (T4) | section 4.3 | `tax.return_locked` |
| LOCKED -> FILED | `tax:lock` (T4) | `filingReference` 3..64 characters, `filedOn <= today` | `tax.return_filed` |

LOCKED and FILED rows change in no other way (MZ022). Differences found later flow into the next return.

### 7.4 Recurring journal (`close.recurring_journal`)

DRAFT -> ACTIVE (`journals:approve`, not the creator) -> RETIRED (`journals:approve`, or by rule when revision n+1 is
activated); DRAFT -> RETIRED by rule when a newer DRAFT revision of the code is created. Audits `recurring.created`,
`recurring.activated`, `recurring.retired`.

### 7.5 Posting ruleset (`posting.posting_ruleset`, R1 states)

| From -> to | Actor | Rule | Audit |
|---|---|---|---|
| (none) -> DRAFT | `rules:author` (P1) | one DRAFT or SIMULATED per entity and purpose | `ruleset.draft_created` |
| DRAFT -> DRAFT, SIMULATED -> DRAFT | `rules:author` (P2) | | `ruleset.draft_edited` |
| DRAFT -> SIMULATED | `rules:author` (P3 `to: SIMULATED`) | no failed event | `ruleset.simulated` |
| SIMULATED -> PROPOSED | `rules:author` (P3 `to: PROPOSED`) | simulation of this exact definition; MZ023 | `ruleset.proposed` |
| PROPOSED -> ACTIVE | owner approves RULESET_ACTIVATION | the previous ACTIVE version gets `effective_to = effectiveFrom - 1` and becomes SUPERSEDED (still used for its dates); repost jobs enqueued | `ruleset.activated` |
| PROPOSED -> REJECTED | owner rejects RULESET_ACTIVATION | final; a new draft starts with P1 | `ruleset.rejected` |

The OPENING ruleset never leaves ACTIVE. Trigger `posting.posting_ruleset_guard` (BEFORE UPDATE): MZ023
(`retroactive`, `overlap`, evaluated when the new state is PROPOSED or ACTIVE, reading `ledger.v_fiscal_period`) and
MZ008 (`rule` `ruleset_frozen`: the definition or its hash changes while the old state is not DRAFT or SIMULATED).

### 7.6 Fee-invoice tie-out and coverage findings (derived states)

Tie-out per (provider, key month): MISSING -> CANDIDATE or MISMATCH (data arrives; derived) -> MATCHED (T6 `FEE_INVOICE_CONFIRM`, final).
A corrected invoice arrives as a new document and is evaluated afresh. Coverage finding: UNRESOLVED -> LINKED or
EXPLAINED (T6 `COVERAGE_RESOLUTION`; changeable until the period's return is LOCKED); a finding disappears when its data changes (a receipt
arrives). Audits `tax.fee_invoice_matched`, `tax.fee_invoice_mismatch_raised`, `tax.coverage_resolved`.

## 8. Screens and routes

New feature folders (registered by the WEB-D lane, the only editor of `web/src/app/features.ts` and
`web/src/i18n/catalog.ts`): `features/close` (CLS lane), `features/tax` (TAX lane; it also holds R2a's e-invoice
pages and R2c's KSA evidence at route `e-invoices/ksa`, r2-integration 6.4), `features/statements` (REP lane). New nav
section `close` ("Close and tax", between `ledger` and `reports`; WEB-D), which also lists the KSA e-invoices. Every page follows `docs/spec/design.md` (kit
components, `PageHeader`, `DataTable`, `MoneyCell`, `StatusChip` with `defineStatuses`, `ProblemAlert` for
problem+json, `BusinessDate`, `BidiText`). Test ids below are the ones the tour uses (each feature's `TESTIDS.md`).

| # | Route | Feature | Permission (nav) | Data | Actions | Tour test ids |
|---|---|---|---|---|---|---|
| 35 | `/app/close` -> `/app/close/:periodId` (earliest non-CLOSED regular period) | close | `close:read` | C1: period header with status chip and version; tasks grouped CHECK / PROCEDURE / MANUAL with due dates and owner roles; each check's status, violation count and evidence drawer (links to the bank line, statement, open item, finding); readiness panel; late-postings count | run checks (C2 CHECKS); run a procedure (C2); task transitions and waiver request (C3); soft close, close, request reopen (C4, `ConfirmDialog` with the reason); period picker | `close-period-status`, `close-run-checks`, `close-check-<checkKey>`, `close-check-status-<checkKey>`, `close-check-evidence-<checkKey>`, `close-procedure-accruals`, `close-procedure-fx-revaluation`, `close-procedure-inventory-true-up`, `close-soft-close`, `close-close`, `close-reopen`, `close-balances-recomputed` |
| 35 | `/app/close/:periodId/late-postings` | close | `close:read` | R1's `GET /api/journals?late=true&originalPeriodId=` (section 6.1): number, document date, original period, posted period, source link, amount | open the journal | `close-late-postings`, `close-late-posting-<journalId>` |
| 35 | `/app/recurring-journals` | close | `close:read` | C5 | create (C6, drawer with a lines grid), activate, retire (C7) | `recurring-new`, `recurring-activate-<code>` |
| 33 | `/app/vat-returns` | tax | `tax:read` | T1 list with state chips, due dates | build for a period (T2) | `vat-returns-build`, `vat-returns-period-select` |
| 33 | `/app/vat-returns/:id` (print `/print/vat-returns/:id?lang=`) | tax | `tax:read` | T3: boxes with labels (en/ar), amounts, posting counts, per-tax-code split; watermark; coverage and fee-invoice summary; snapshot hash (`CodeId`), verified badges; settlement journal and TAX payment links | drill-down drawer per box -> tax code -> lines (T3 with `box`) -> source link; review, lock, file with reference (T4) | `vat-return-state`, `vat-return-box-<box>`, `vat-return-box-<box>-<taxCode>`, `vat-return-lines`, `vat-return-line-source-<postingId>`, `vat-return-review`, `vat-return-lock`, `vat-return-file`, `vat-return-filing-reference`, `vat-return-snapshot-hash`, `vat-return-ties-out`, `vat-return-settlement-journal`, `vat-return-tax-payment` |
| 34 | `/app/e-invoices` (R2a's page) | tax | `tax:read` | R2a's `GET /api/e-invoices`; R2b adds the Sent tab and the source filter; "Mock provider" label on ETA data | open the raw document | `einvoices-direction-<direction>` |
| 34 | `/app/e-invoices/tie-out` | tax | `tax:read` | T5 `view=FEE_INVOICES` per provider: statements net/VAT, pending VAT and age, document, differences, status, exception link | confirm a CANDIDATE (T6 `FEE_INVOICE_CONFIRM`) | `tieout-row-<providerCode>`, `tieout-status-<providerCode>`, `tieout-confirm-<providerCode>` |
| 34 | `/app/e-invoices/coverage` | tax | `tax:read` | T5 `view=OUTPUT_COVERAGE`: findings by type, the comparison panel ("VAT return vs authority documents") | resolve (T6 `COVERAGE_RESOLUTION` dialog: LINKED with a reference, or EXPLAINED with a reason code and note) | `coverage-finding-<type>-<orderNumber or externalUuid>`, `coverage-resolve-<same>`, `coverage-comparison`, `coverage-unresolved-count` |
| 36 | `/app/financial-statements` (tabs `pl`, `bs`, `cf`) | statements | `reports:read` (section `reports`) | R1 (`statement=PL|BS|CF`) with a comparative selector; FINANCE_OPS entities see an `EmptyState` "Available in Books mode" (the API answers 404); the balance sheet shows a warning `Callout` when `openingBalanceClearingMinor` is not 0 ("Opening balances were partial: post the missing balances as a manual journal") | open print view; drill a line to its accounts (`reporting.v_report_line_account`) then to GL detail | `statements-tab-<tab>`, `statements-net-income`, `statements-balanced`, `statements-print`, `statements-partial-opening-tb` |
| 36 | `/app/go-live` (R1's page) | `golive` (R1 folder) | R1's | for a BOOKS entity, an info `Callout` above the trial-balance step: "Books mode: upload a full trial balance, balance-sheet accounts and equity included; whatever is missing lands in Opening balance clearing (3900)". Not a tie-out row; nothing blocks | none | `golive-books-full-tb` |
| 36 | `/print/financial-statements/:statement?periodId&fromPeriodId&toPeriodId&compare&lang` (`en`, `ar`, `bilingual`) | statements (`printRoutes`) | `reports:read` | `PrintLayout` with `PrintLanguageSwitch`; Arabic labels right-to-left; tabular numerals | print | `statements-print-title`, kit `print-lang-switch` |
| 20 | `/app/reports/daily-flash` (and a card on `/app/reports`) | reports (R1 folder, R2b adds the page) | `reports:read` | R2 tiles; a "recipients" note (`recipients.count`, `includesMe`) linking admins to the settings page | none | `reports-daily-flash`, `flash-recipients` |
| 21 | `/app/posting-rules/:id/edit` | postingrules (R1 folder) | `rules:read`; editing `rules:author` | definition editor (JSON with schema validation messages and a rule outline), simulation panel (period picker, TB diff table, sample lines), state chip | save (P2), simulate (P3 `to: SIMULATED`), propose with effective date and reason (P3 `to: PROPOSED`), new draft from a version (P1) | `rules-new-draft`, `rules-save`, `rules-simulate`, `rules-diff`, `rules-propose` |
| 18 | `/app/journals` (drawer "New journal") | ledger (R1 folder) | `journals:create` | document date, description, currency, lines grid with account picker and optional tax tags, balance indicator (every manual journal is an ADJUSTMENT journal) | submit (L1); a 409 renders `ProblemAlert` with the period code | `journals-new`, `journal-form-date`, `journal-form-description`, `journal-form-line-<n>-account`, `journal-form-line-<n>-debit`, `journal-form-line-<n>-credit`, `journal-form-submit`, `journal-form-problem` |
| 22 | `/app/exports` | exports (R1 folder) | `exports:run` | target select adds "Zoho Books journal (CSV)", scope select | export; re-export shows "reused" | `exports-target`, `exports-scope`, `exports-run`, `exports-checksum`, `exports-reused` |
| 25 | `/app/audit` (chain panel) | audit (platform folder) | `audit:read` | R1's `GET /api/audit-events` `chain` block (6.6) | verify now (re-fetch) | `audit-chain-verify`, `audit-chain-intact`, `audit-chain-verified-through`, `audit-chain-unchained`, `audit-chain-lag` |
| 23 | `/app/settings` | settings (platform folder) | `admin:settings` | close thresholds, mode (read-only after go-live), daily-flash recipients (user multi-select of holders of `reports:read`) | save (`PUT /api/entities/{id}/settings`) | `settings-close-thresholds`, `settings-daily-flash-recipients` |
| 3 | `/app/approvals` | approvals (platform folder) | `approvals:read` | renders the five new subject types (summary, amount, link: MANUAL_JOURNAL -> `/app/journals?approval=:id`, INVENTORY_TRUE_UP/CLOSE_WAIVER/PERIOD_REOPEN -> `/app/close/:periodId`, RULESET_ACTIVATION -> `/app/posting-rules/:id`) | approve with step-up when the policy says so (R2a dialog) | existing ids |
| 1 | `/` landing, `/login?scenario=` | shell (WEB-D) | public | scenario picker: "Going live today (Egypt and KSA)" (default) and "Month-end close" | passes `scenario` to demo-login | `landing-scenario-going-live`, `landing-scenario-month-end` |

No portal surface: R2b adds nothing to `/portal`.

## 9. Seed additions

### 9.1 Scenarios

| Scenario | SEED tenant | Business date | Built from | Used by |
|---|---|---|---|---|
| `going-live` (default) | `00000000-0000-0000-0000-000000000001` | Wed 2026-12-02 | R1's seed, R2a's steps, R2b's going-live part (only the chart rows of 4.1, report lines and `revalue` flags of 11.1 and the `V165` policies) and R2c's steps including SA01 (r2-integration 6.4) | R1, R2a, R2c and R3 tours |
| `month-end` | `00000000-0000-0000-0000-000000000002` | Mon 2026-12-07 | a clone of `going-live` driven forward by `R2bSeedSteps` (9.2), then `platform_promote_to_seed(id, 'month-end')` | R2b tour |

The landing page and `POST /api/auth/demo-login {persona, scenario}` clone the SEED tenant of the scenario into a new
sandbox; `POST /api/demo/reset {scenario}` resets to it. There are exactly two scenarios (no separate KSA one). Build
order (r2-integration 8.1, one build, one seed version): R1 steps -> R2aSeedSteps -> R2b going-live part ->
R2cSeedSteps -> promote `going-live` -> clone -> R2bSeedSteps -> promote `month-end`. R2b changes nothing in
`going-live` that R1's tour reads (r2-integration 8.2), so the R1 tour (which asserts every go-live tie-out green on
R1's own opening trial balance) is untouched. `SeedTemplateBuilder.isReady()` reports ready only when both SEED
tenants exist, so the sandbox pool and readiness wait for `month-end` too; the pool keeps warm sandboxes per scenario.

### 9.2 Build steps (`app.mizan.seed.R2bSeedSteps`, after the `going-live` promotion)

The builder drives the owners' Java APIs as the named personas with the seed clock (R2a's `SeedClock.at(date)`), binding
`EntityScope.runWithAll` for system work; it acts on EG01 only (SA01 rides along unchanged). It fails the
build, listing the offenders, when an expectation of 9.4 does not hold; it never weakens a check to pass.

1. `platform_clone_tenant` of the `going-live` seed into `...0002`; seed clock 2026-12-02 09:00 Africa/Cairo.
2. Provider tax ids, when null (fictional): SWIFT `310112201`, NILE `310112202`, SHIPHUB `310112203` (the fee-invoice
   match reads the issuer's tax id); close settings `cashAtCourierThresholdBd` 30, `feeVatPendingThresholdBd` 10.
3. Upload `r2b/opening-tb-books.csv` as a new revision of the OPENING_TB statement (state stays IMPORTED); then R1's
   go-live: Nadia runs the tie-outs and submits, Tarek approves; the opening journal posts and OPENING closes.
4. R1 tour steps 5, 6, 7, 8, 10 and 11 through the same APIs and sample files (the known-layout statement, the
   hard-layout statement with its mapped template, the corrected re-issue, the bank XLSX import with auto-match, the
   claim and the courier's response with its credit note); PCB's
   ambiguous line 7 is approved against `NE-20261115`; every other PCB proposal is approved; the proposals on DTB's
   November MT940 (a SEED_UPLOAD of R1) are approved; every UNVERIFIED statement with `period_start <= 2026-11-30` is
   spot-checked and verified by Amir. PCB line 9 (+5,325.24, R1's leftover of step 9) stays UNMATCHED.
5. FX rates (tenant-wide, source `SEED`): USD/EGP SPOT 2026-11-15 49.35 and CLOSING 2026-11-30 49.60 (inserted when
   absent).
6. Recurring journals, created by Nadia on 2026-11-01 and activated by Tarek the same day (`effective_from`
   2026-11-01): `RENT-OVERFLOW-STORE` (ACCRUAL, EGP, day 30, auto-reverse; Dr 6210 / Cr 2410 15,000.00 "Overflow
   storage unit rent, billed quarterly in arrears (fictional)"; the transit-warehouse rent paid on PCB line 2 of 3 Nov is
   already in RENT_EXPENSE through R2a's CODED `RENT` bank rule in BOOKS mode, r2a O1, so it is not journalled again);
   `SUB-CLOUDSHELF`
   (ACCRUAL, USD, day 15, auto-reverse; Dr 6220 / Cr 2410 USD 300.00 "CloudShelf stock app subscription
   (fictional)"); `DEP-WH-EQUIP` (DEPRECIATION, EGP, day 31, no auto-reverse; Dr 6230 / Cr 1519 10,000.00).
   Nothing is posted: the tour's ACCRUALS procedure posts them.
7. The stream `r2b/webhooks-r2b.jsonl` (R1's line format, Shopify and `COURIER_FEED_MOCK` bodies in replay order):
   order `#SB8447` (the next number after R2a's `#SB8446`; created 2026-11-30 08:40, Swift, Cairo, COD), its
   `fulfillments/create`, `shipments/status` IN_TRANSIT (11:00) and OUT_FOR_DELIVERY (14:00) go through R1's intake;
   its DELIVERED status (2026-11-30 18:20) goes through `WebhookIntake.receiveDeferred` (section 11.10) and is stored
   FAILED with error `deferred_by_seed`.
8. Intake (SEED_UPLOAD, published by Nadia on 2026-12-01): `r2b/ereceipts-2026-11.csv` (ISSUED_DOCUMENTS) and
   `r2b/stock-snapshot-2026-11-30.csv` (STOCK_SNAPSHOT, statement date 2026-11-30).
9. ETA mock data `r2b/eta-received-r2b.json` and `r2b/eta-sent-r2b.json` join the mock's dataset; `tax.sync-eta` runs
   for RECEIVED and SENT (through 2026-12-01); `tax.fee-invoice-tieout` for 2026-11 raises the SHIPHUB exception.
10. Dina (admin) sets EG01's `dailyFlash.recipientUserIds` to Laila (`PUT /api/entities/{id}/settings`, 6.6).
11. Seed clock to 2026-12-07 08:00; the posting and numbering workers drain; `platform.audit-chain` runs until no row
    is unchained; `close.run-checks` for 2026-11; the assertions of 9.4; `platform_promote_to_seed`.

### 9.3 Data

| Item | Data |
|---|---|
| Books opening trial balance | `r2b/opening-tb-books.csv` (`account_code,account_name,debit,credit`): R1's rows 1110, 1120, 1200, 1210, 2100 unchanged; no 3900 row; 1300 Inventory debit = 300 units of every catalog SKU at its unit cost; 1510 Equipment debit 360,000.00; 1519 Accumulated depreciation credit 60,000.00 (6 of 36 months); 3100 Share capital credit 500,000.00; 3200 Retained earnings credit = the balancing amount (the generator asserts it is a credit) |
| Fee invoices (RECEIVED, issuer = provider, receiver `200100100`) | SWIFT `SWF-FI-2026-11`, issued 2026-11-30, VALID: net and VAT equal to the BASE and TAX postings of `FEEINV:SWIFT:2026-11` (expected net 10,555.94, VAT 1,477.91; the labels are authoritative); SHIPHUB `SHH-FI-2026-11`, issued 2026-11-30, VALID: its statements' net + 50.00 and VAT + 7.00; NILE: none |
| Issued documents | ETA SENT: one VALID B2B `INVOICE` for the November order with the largest gross (no receipt for it); `r2b/ereceipts-2026-11.csv` (`receipt_uuid,receipt_number,issued_at,order_reference,type,net,vat,total,status`): one VALID SALE receipt per order with November sale VAT and one RETURN receipt per November return, with the ledger's amounts and order references in mixed forms (`#SB7510`, `SB7510`, Arabic-Indic digits), except the planted cases below |
| Stock snapshot | `r2b/stock-snapshot-2026-11-30.csv` (`sku,location,qty_on_hand`, location `TRANSIT-WH`): per SKU, the units whose cost the ledger holds in INVENTORY at 30 Nov, minus the units in transit (`fn_goods_in_transit`), minus the planted shrinkage, plus units physically returned whose refund is not booked (R2a's refund order, returned 29 Nov) |

### 9.4 Planted cases and expected state (`r2b/labels-r2b.json`, asserted by `MonthEndSeedIT`)

| Key | Case | Expected on 2026-12-07 |
|---|---|---|
| `R2B-BANK-1` | PCB line 9 (+5,325.24) unmatched | `bank_reconciled` FAIL, 1 violation |
| `R2B-FEE-1` | NILE's November fee invoice missing | tie-out MISSING; listed by `fee_vat_pending` |
| `R2B-FEE-2` | SHIPHUB's invoice over by 50.00 net and 7.00 VAT (tolerance 1.00) | tie-out MISMATCH; one OPEN FEE_INVOICE_MISMATCH exception, exposure 57.00 |
| `R2B-FEE-3` | SWIFT's invoice equal to its statements | tie-out CANDIDATE (confirmed in tour step 1) |
| `R2B-COV-1` | order SB8240 delivered in November without a receipt | finding `DWD:SB8240` |
| `R2B-COV-2` | order SB7555 returned (shipment `NE7204107999`) without a return receipt | finding `RWCD:SB7555:NE7204107999` |
| `R2B-COV-3` | a receipt for order SB9999, which does not exist | finding `DWO:{receipt uuid}` |
| `R2B-INV-1` | shrinkage SB-SRM-001 6 units and SB-CLN-001 4 units (6 x 132.40 + 4 x 71.40 = 1,080.00) | true-up variance -1,080.00, plus the cost of R2a's unbooked returned unit when R2a's data is present (labels) |
| `R2B-FX-1` | USD 300.00 accrued at 49.35, closing rate 49.60 | revaluation of 2410: -75.00 (loss 75.00 on UNREALIZED_FX) |
| `R2B-LATE-1` | `#SB8447` delivered 30 Nov, webhook deferred | inbox row FAILED; after the replay, a late journal in 2026-12 with original period 2026-11 |

Other checks of 2026-11 on 2026-12-07: `events_posted`, `suspense_zero`, `no_unverified_statements`,
`cash_at_courier_aged`, `open_items_tie`, `ap_advances_tie` (NOT_APPLICABLE without R2a), `journals_numbered` and
`trial_balance` PASS; `fee_vat_pending` WARN (NILE, SHIPHUB, SWIFT); `output_coverage` FAIL (3);
`inventory_true_up` PENDING. Every period: November OPEN, December OPEN; `platform_audit_chain_verify()` reports no
broken link and no unchained row. If R1's data no longer qualifies a named order (SB8240, SB7555, SB9999 absent), the
generator takes the first order in order-number order that qualifies and records it in the labels; the tour reads the
labels.

### 9.5 Generator (`app.mizan.seed.generator.r2b`, lane GEN)

R1 and R2a files stay byte-identical: every R2b file is written under `r2b/`, listed in `r2b/manifest-r2b.json`, and
drawn from new `SplittableRandom` streams split from `GeneratorConfig.seed` with the labels `r2b-coverage`,
`r2b-stock`, `r2b-late`.

| File | Role | Content |
|---|---|---|
| `r2b/opening-tb-books.csv` | SEED_UPLOAD | 9.3 |
| `r2b/webhooks-r2b.jsonl` | SEED_UPLOAD | `#SB8447`: `orders/create`, `fulfillments/create` and its `shipments/status` events; the DELIVERED line carries `"deferred": true` |
| `r2b/eta-received-r2b.json`, `r2b/eta-sent-r2b.json` | DATA | ETA-shaped documents for the ETA mock (9.3) |
| `r2b/ereceipts-2026-11.csv` | SEED_UPLOAD | ISSUED_DOCUMENTS (9.3) |
| `r2b/stock-snapshot-2026-11-30.csv` | SEED_UPLOAD | STOCK_SNAPSHOT (9.3) |
| `r2b/dtb-statement-2026-11.camt053.xml` | DATA (tests only) | DTB's November statement rendered as camt.053.001.08 (same lines and balances as R1's `dtb-statement-2026-11.mt940`), for `Camt053ImportIT` |
| `r2b/labels-r2b.json` | DATA | every expected value of 9.3 and 9.4 and the tour's numbers (fee-invoice amounts, coverage finding keys, variance, revaluation, the late order's AWB) |

## 10. Acceptance tour (`e2e/tours/r2b-tax-and-close.spec.ts`)

Runs on a fresh sandbox of the `month-end` scenario (`openDemo(page, persona, { scenario: 'month-end' })`, section
13.2). Numbers come from `r2b/labels-r2b.json` (served by `GET /api/demo/files/labels-r2b.json`) or the API; the tour
never hard-codes generated amounts. Each step asserts the API state and the visible test ids.

| PRODUCT step | Personas (screen) | Actions | Assertions |
|---|---|---|---|
| 0 | landing | pick `landing-scenario-month-end`, persona Tarek; AI stays off (R1 helper) | `GET /api/auth/me` business date 2026-12-07; November OPEN |
| 1 | Nadia (`/app/e-invoices/tie-out`) | confirm SWIFT (`tieout-confirm-SWIFT`, T6 `FEE_INVOICE_CONFIRM`); open the close page and run CHECKS | `tieout-status-SWIFT` MATCHED; `FeeInvoiceEvidenced:EG01:FEEINV:SWIFT:2026-11` POSTED; the `FEEINV:SWIFT:2026-11` item balance 0; `close-check-status-fee_vat_pending` WARN with NILE (MISSING) in its evidence; SHIPHUB MISMATCH with its exception link |
| 2 | Nadia (`/app/e-invoices/coverage`) | resolve the three findings EXPLAINED (`ISSUED_LATE`, `CREDIT_PENDING`, `TEST_DOCUMENT` with notes) | `coverage-finding-DELIVERED_WITHOUT_DOCUMENT-SB8240` and `coverage-finding-RETURN_WITHOUT_CREDIT_DOCUMENT-SB7555` shown before; `coverage-comparison` renders ledger VAT, documented VAT and the split; `coverage-unresolved-count` 0 |
| 3 | Tarek (`/app/vat-returns`) | build 2026-11 (T2); open RC2 -> `EG-RC-14` -> the line -> its source; review; lock; file with reference `ETA-ACK-2026-11-000123` | RC2 equals R2a's Orbit reverse charge (6,720.00), its line's source is the bill `ORB-2026-11-0063` paid by the card line; after LOCK `vat-return-ties-out` true, `vat-return-snapshot-hash` shown, the `VatReturnLocked:EG01:2026-11` journal posted, `vat-return-tax-payment` REQUESTED (R2a payment of kind TAX for `TAX:ETA:2026-11`); FILED with the reference |
| 4 | Nadia, Amir, Tarek (`/app/close/:periodId`, bank workbench) | Nadia runs CHECKS; Amir proposes the manual match of PCB line 9 (R1 step 9's target), Tarek approves it; Nadia runs CHECKS, ACCRUALS, FX_REVALUATION, INVENTORY_TRUE_UP; Tarek approves the true-up (`/app/approvals`); Tarek soft-closes, then closes | first run `close-check-status-bank_reconciled` FAIL with 1 violation; second run PASS and every BLOCKING check PASS except `inventory_true_up` PENDING; accrual task DONE with the three recurring keys and one fee-accrual key per provider with unremitted parcels; FX line of 2410 -75.00; true-up variance = labels; after approval `check.inventory_true_up` PASS; `close-period-status` SOFT_CLOSED then CLOSED; `close_count` 1 |
| 5 | Dina (R1 webhook inbox), Tarek (`/app/close/:periodId/late-postings`) | Dina replays the FAILED `#SB8447` delivery (`POST /api/webhook-inbox/{id}/replay`); Tarek opens November's late postings | the OrderDelivered journal: `late = true`, period 2026-12, original period 2026-11, document date 2026-11-30; listed as `close-late-posting-<journalId>` |
| 6 | Nadia (`/app/journals`, New journal) | a balanced journal dated 2026-11-20 (Dr 6220 / Cr 2410 100.00) | 409, `type` `/problems/period-closed`, `periodId` = November's id; the body contains no SQL or SQLSTATE text; `journal-form-problem` shows the period code |
| 7 | Tarek, Laila (`/app/close/:periodId`, `/app/approvals`) | Tarek requests a reopen of the OPENING period (C4 through the API: the OPENING period has no checklist page); then of November with a reason (`close-reopen`); Laila approves with step-up (R2a dialog); Tarek closes November again | 409 `period_transition_refused` with `rule` `not_latest_closed`; 202 with a PERIOD_REOPEN request; November REOPENED; re-close answers `balances.recomputed` true and `close_count` 2 (`close-balances-recomputed`) |
| 8 | Tarek (`/app/financial-statements`, `/app/exports`) | open the P&L and balance-sheet print views in `en` and `ar`; export November as `ZOHO_BOOKS_JOURNAL_CSV`, scope FULL; export again | print pages render (`statements-print-title`; `dir="rtl"` for `ar`); `statements-balanced` true; `exports-checksum` shown; the second export answers `reused: true` with the same checksum (`exports-reused`) |
| 9 | Hossam (`/app/audit`) | verify the chain | `audit-chain-intact` true, `audit-chain-verified-through` > 0; eventually (polling `GET /api/audit-events`, `chain.lagSeconds`) `lagSeconds <= 10` |

## 11. Changes in R1 modules (additive; exact DDL)

Each migration is additive and replaces R1 views and functions with `create or replace`, R1's columns first. Clone
functions of changed tables are replaced to copy the new columns (R1's clone completeness test, every column of every
cloned table copied, guards this; when R2a's `_3` migration replaced the same function, R2b's body includes R2a's
columns too, section 13.4).

### 11.1 ledger (`V19_5__ledger_r2b.sql`, lane LED)

```sql
alter table ledger.journal add column entity_seq bigint null;
create unique index journal_entity_seq_key on ledger.journal (entity_id, entity_seq) where entity_seq is not null;
grant update (entity_seq) on ledger.journal to mizan_app;
-- trg_journal_number_guard (R1 7.3) is re-created BEFORE UPDATE OF number, number_year, number_seq, numbered_at,
-- entity_seq: MZ008 when old.number is not null (a journal is numbered exactly once).

alter table ledger.posting
    add column tax_role text null,
    add column tax_key  text null,
    add constraint posting_tax_role_check check (tax_role in ('BASE', 'TAX')),
    add constraint posting_tax_tag_check check ((tax_role is null) = (tax_key is null)
                                                and (tax_role is null or tax_code is not null)),
    add constraint posting_tax_key_check check (tax_key is null or length(tax_key) between 3 and 200);
create index posting_tax_idx on ledger.posting (entity_id, period_id) where tax_role is not null;

alter table ledger.account
    add column report_line text null,
    add column revalue boolean not null default false,
    add constraint account_report_line_check check (report_line is null or report_line ~ '^(PL|BS)\.[A-Z_.]{2,40}$');
grant update (report_line, revalue) on ledger.account to mizan_app;
```

- `ledger.fn_number_journals` (R1 10.1) is replaced: the same statement also sets `entity_seq = (select
  coalesce(max(entity_seq), 0) from ledger.journal where entity_id = p_entity) + row_number() over (order by
  j.created_at, j.id)` across years. The numbering lock and single runner keep it gapless.
- `LedgerNumbering.numberNow(UUID entityId)` (new Java API): takes `ledger.number-journals:{entityId}` exclusively in
  the caller's transaction, calls `fn_number_journals`, audits like the job. Used by close (7.1) and the return lock
  (4.3).
- Views and functions of section 3.1. `fn_invariant_report` gains `entity_seq_gapless` (per entity: `max(entity_seq) -
  count(entity_seq)`, plus 1 when the minimum is not 1) and `frozen_balances_match` (CLOSED periods whose
  `period_balance` differs from the sums of their postings, either side missing).
- `PeriodRouter` (R1 9.5): a rule with `journalKind` ADJUSTMENT posts into the period of its date when that period is
  OPEN, SOFT_CLOSED or REOPENED, is never routed late, and fails `period_closed` when the period is CLOSED.
- `ledger.Periods` (new Java API, the only writer of R2b transitions): `softClose`, `close`, `reopen` (each with the
  expected version, the actor and a reason) and `ensureThrough(entityId, date)` (inserts missing months like the
  router).
- `OpenItemKeys`: control prefixes `TAX` (VAT_PAYABLE), `TAXREF` (VAT_REFUNDABLE), `WHT` (WHT_DUE).
- Chart resources `ledger/chart-eg.json` and `ledger/chart-ksa.json` (R1's names, r2-integration 5): the rows of 4.1; every account gains `reportLine` and `revalue` (r2-integration G10: R2b assigns them for
  every account of the merged chart). R1 rows: 1110, 1120 `BS.CA.CASH` (revalue yes); 1150 `BS.CA.CASH`; 1200, 1210
  `BS.CA.COURIER` (revalue yes); 1300 `BS.CA.INVENTORY`; 1400, 1410 `BS.CA.TAX`; 1900 `BS.CA.OTHER`; 2100
  `BS.CL.PAYABLES` (revalue yes); 2200, 2210 `BS.CL.TAX`; 2300 `BS.CL.DEPOSITS`; 3900, 3910, 3951, 3952
  `BS.EQ.CLEARING`; 4100 `PL.REV.SALES`; 4150 `PL.REV.RETURNS`; 4200 `PL.REV.SHIPPING`; 4300 `PL.REV.OTHER`; 5100
  `PL.COGS`; 5210-5260 `PL.OPEX.FULFILMENT`; 5300 `PL.OPEX.BANK`; 5400 `PL.OPEX.LOSSES`; 5910, 5920, 5930
  `PL.FIN.FX`. R2a rows (by system key): `EMPLOYEE_ADVANCES`, `SUPPLIER_ADVANCES` `BS.CA.OTHER`; `INPUT_VAT_RC`
  `BS.CA.TAX`; `PAYMENTS_IN_TRANSIT`, `ACCOUNTS_PAYABLE` (revalue yes), `EMPLOYEE_PAYABLES` (revalue yes),
  `REFUNDS_PAYABLE` `BS.CL.PAYABLES`; `STORE_CREDIT` `BS.CL.OTHER`; `OUTPUT_VAT_RC`, `WHT_PAYABLE`,
  `SALARY_TAX_PAYABLE` `BS.CL.TAX`; `PAYROLL_PAYABLE`, `SOCIAL_INSURANCE_PAYABLE` `BS.CL.ACCRUALS`; `RENT_EXPENSE`
  `PL.OPEX.PREMISES`; `SOFTWARE_SUBSCRIPTIONS` `PL.OPEX.SOFTWARE`; `SALARIES`, `EMPLOYER_SOCIAL_INSURANCE`
  `PL.OPEX.PAYROLL`; `MARKETING_ADS` `PL.OPEX.MARKETING`; `PACKAGING_SUPPLIES`, `PRINTING`, `TRAVEL_LOCAL`,
  `MEALS`, `OFFICE_SUPPLIES`, `PROFESSIONAL_FEES`, `NON_RECOVERABLE_VAT`, `CASH_OVER_SHORT` `PL.OPEX.GENERAL`;
  `PURCHASE_DISCOUNTS` `PL.REV.OTHER`. R2c rows (r2c.md 2.2, revalue no): 1130 ALX-EGP bank (EG) and KSA's 1110
  NNB-SAR bank `BS.CA.CASH`; `PAYOUT_IN_TRANSIT`, `GATEWAY_CLEARING`, `PLATFORM_WALLET`, `MARKETPLACE_RESERVE`
  `BS.CA.COURIER`; `CHARGEBACKS_IN_DISPUTE` `BS.CA.OTHER`; `CUSTOMER_PREPAYMENTS` `BS.CL.DEPOSITS`;
  `MARKETPLACE_REIMBURSEMENTS` `PL.REV.OTHER`; `PLATFORM_FEES`, `MARKETPLACE_FEES` `PL.OPEX.FULFILMENT`;
  `GATEWAY_FEES`, `CHARGEBACK_FEES` `PL.OPEX.BANK`; `CHARGEBACK_LOSSES` `PL.OPEX.LOSSES`. Headers (1500, 2400,
  5600, 6000, 6200-6500, 7000 and R1's) take no line. Ledger accounts created outside the resource (R2a's cash box
  **1140** CASH-HO and card payable 2160) take `BS.CA.CASH` (BANK, CASH_BOX, WALLET) or `BS.CL.PAYABLES` (CARD) and
  `revalue = true` from the creator (`LedgerAccounts.create` gains both parameters; revalue only acts on a foreign
  transaction currency); any account still without a line is reported by type and listed in the statement's
  `unmappedAccounts`.

### 11.2 postingrules (`V24_5__postingrules_r2b.sql`, lane LED)

```sql
alter table posting.posting_ruleset
    add column simulated_definition_sha256 text null,
    add column simulated_period_id         uuid null,
    add column simulated_at                timestamptz null,
    add column simulated_by                uuid null references app_user (id),
    add column proposal_reason             text null,
    add constraint posting_ruleset_simulated_check check ((simulated_definition_sha256 is null) = (simulated_at is null)),
    add constraint posting_ruleset_reason_check check (proposal_reason is null or length(btrim(proposal_reason)) between 5 and 500);
grant update (simulated_definition_sha256, simulated_period_id, simulated_at, simulated_by, proposal_reason)
    on posting.posting_ruleset to mizan_app;
create trigger posting_ruleset_guard before update on posting.posting_ruleset
    for each row execute function posting.fn_posting_ruleset_guard();   -- MZ023, MZ008 (section 7.5)
-- posting.v_posting_ruleset re-created with the five columns appended; clone_posting_ruleset replaced.
```

- DSL (`postingrules.internal.ast`, R1 12.1-12.2): `LineTemplate` gains `tax {role, key}` (needs `taxCode`);
  `AmountExpr` gains `{"signed": {"amount": AmountExpr, "side": ValueExpr}}` (`Signed`: + for DEBIT, - for CREDIT,
  anything else a parser or evaluation error); `Rule` gains `journalKind` (`RULE` default, `ADJUSTMENT`). Evaluation
  writes `tax_code`, `tax_role`, `tax_key` from the template.
- `postingrules/eg-system.json`: the tags of 4.4 and the rules of 4.2 (`manual-journal`, `recurring-journal`,
  `recurring-reversal`, `fee-accrual`, `fee-accrual-reversal`, `fx-revaluation`, `fx-revaluation-reversal`,
  `inventory-true-up`, `fee-invoice-evidenced`, `vat-return-locked`, `wht-return-locked`; the reversals use R1's
  `reverse` action with `eventKey` `{reversesEventKey}`). `PostingRulesetsIT` keeps checking that every system key
  resolves in `ledger/chart-eg.json`.
- `RulesetSimulator` (P3): evaluates a definition over stored payloads without writing; `RulesetActivation`
  (approval handler of RULESET_ACTIVATION, section 6.7); repost through R1's mechanism (ledger.md 9.9).

### 11.3 tax codes

None. R2a's `V121` adds the WITHHOLDING kind and the EG WHT codes; `ledger.posting.tax_code` is plain text, so R2b's
return functions work on R1 alone (tests insert tagged postings directly).

### 11.4 commerce (`V39_5__commerce_r2b.sql`, lane OPS)

`commerce.fn_sku_costs_at` and `commerce.fn_goods_in_transit` (section 3.5): SQL functions, STABLE, SECURITY INVOKER,
`set search_path = commerce, public, pg_temp`, reading commerce's own tables (RLS applies).

### 11.5 intake (`V49_5__intake_r2b.sql`, lane OPS)

```sql
alter table intake.import_template drop constraint import_template_format_check,
    add constraint import_template_format_check check (format in ('CSV', 'XLSX', 'MT940', 'CAMT053'));
alter table intake.import_file drop constraint import_file_format_check,
    add constraint import_file_format_check check (format in ('CSV', 'XLSX', 'MT940', 'CAMT053'));
```

- Built-in templates: `STOCK_SNAPSHOT_CSV_V1` (`sku,location,qty_on_hand`; integers >= 0; one row per SKU and
  location), `EG_ERECEIPTS_CSV_V1` (9.3 columns; `type` SALE -> `RECEIPT`, RETURN -> `RETURN_RECEIPT`; amounts with
  two decimals; `issued_at` ISO with offset, stored as the Cairo date; rows become SENT documents with `source =
  'RECEIPT_CSV'`), `CAMT053_V1` (BANK kind, format CAMT053, sniffed from the `urn:iso:std:iso:20022:tech:xsd:camt.053`
  namespace: versions `.001.02` and `.001.08`; one statement per `Stmt`; `Bal` with `OPBD`/`CLBD` gives the opening
  and closing balances; each `Ntry` gives a line: `BookgDt`, `ValDt`, signed `Amt` by `CdtDbtInd`, narration from
  `NtryDtls/TxDtls/RmtInf/Ustrd` else `AddtlNtryInf`, reference `AcctSvcrRef`; `Acct/Id` routes it to the money
  account as R1's MT940 account field does; XML parsed with external entities and DTDs disabled).
- Publish routing: STOCK_SNAPSHOT -> `close.process-stock-snapshot`; ISSUED_DOCUMENTS -> `tax.process-issued-documents`.

### 11.6 settlement (lane OPS, Java only)

`ExpectedFeeAccrual` (handler of `settlement.accrue-expected-fees`), using R1's fee engine and contracts; the
`AccrueExpectedFees` record in settlement's API package.

### 11.7 banking (lane OPS, Java only)

`ReconcilePeriodHandler` (MATCHED -> RECONCILED, R1's state); the `ReconcilePeriod` record in banking's API package.

### 11.8 reporting (`V89_5__reporting_r2b.sql`, lane REP)

- Section 3.4's function and view; `FinancialStatements` service (R1), daily flash (R2, `SendDailyFlash`).
- Export template SPI `reporting.ExportTemplate` (`target()`, `supportsScope(scope)`, `header()`, `rows(batch)`,
  `fileName(batch)`); R1's generic CSV becomes the first implementation. `ZOHO_BOOKS_JOURNAL_CSV` writes one line per
  posting of the batch's journals, columns `Journal Date` (yyyy-MM-dd), `Reference Number` (journal number), `Notes`
  (description), `Journal Type` (`both`), `Currency`, `Exchange Rate`, `Account` (`settings.exports.zohoBooks.accountMap`
  by account code, else the English account name), `Description` (memo), `Contact Name` (party name), `Debit`,
  `Credit` (two decimals, transaction currency), UTF-8 with BOM. The column set is marked "verify per client against
  Zoho Books' current manual-journal import template" in the template's comment and the UI.

### 11.9 tax (lane TAX)

R2a's tax module gains R2b's tables, functions, jobs and endpoints (sections 2.2, 2.3, 3.2, 5, 6.3). The box maps
`EG-VAT-v1` and `EG-WHT-v1` only. For an entity whose country pack has no map (KSA in R2; its box numbers are data in
r2c.md 2.2 for a later map) T2 builds a VAT DRAFT with `box_map` `NONE`, no boxes and `net_minor` null, which exists
only to hold the period's coverage resolutions (4.5); a WHT build and every T4 move out of DRAFT answer 409
`box_map_missing`. No KSA return locks in R2, so `tax.v_cash_expectation` has no KSA row.

### 11.10 platform (`V164`, `V165`, lane PLAT)

- `SqlStateProblems`: MZ021-MZ024 and the constraints of 2.6; MZ008 passes `rule` when the detail has it.
- `Permission`: the constants of 6.7 (`isApproval()` for `journals:approve`); `Permission.MODULES` gains `close`;
  `Role` grants as in 6.7; `RolesTest` updated.
- `ApprovalSubjectTypes`: `MANUAL_JOURNAL`, `INVENTORY_TRUE_UP`, `CLOSE_WAIVER`, `PERIOD_REOPEN`, `RULESET_ACTIVATION`.
- Scenarios: `tenant.scenario`, `DemoScenarios` (keys `going-live`, `month-end`), `demo-login` and `reset` with
  `scenario`; `platform_promote_to_seed`.
- `WebhookIntake.receiveDeferred(tenantId, source, headers, body, receivedAt)` (seed builder only; refused outside
  SEED building): stores the inbox row FAILED with `last_error = 'deferred_by_seed'`; R1's replay endpoint processes it.
- Audit chainer (2.4, job `platform.audit-chain`) and the `chain` block of `GET /api/audit-events`; the entity settings
  of 6.6 (incl. `dailyFlash.recipientUserIds`); mode guard; the `@RequiresMode(BOOKS)` annotation on R1 (financial
  statements) and on FULL exports.

## 12. Tests

### 12.1 Unit (no Spring, no database)

- State machines: R1's `PeriodStatusTest` extended with the R2b rows; `CloseTaskTransitionsTest`,
  `VatReturnTransitionsTest`, `RecurringJournalTransitionsTest`, `RulesetStateTest`: every pair of section 7 allowed,
  every other pair refused with its code.
- `SnapshotCanonicalTest` (golden file: key order, integers, dates, stable hash; no uuid in the snapshot);
  `BoxMapTest` (every EG tax code x role x account type -> expected box or none; KSA codes -> none);
  `FxRevaluationMathTest` (HALF_UP, currency digits, sign); `CloseTemplateTest` (EG-v1: 17 tasks, unique ordinals,
  valid check keys); `ReportLineCoverageTest` (every postable account of `ledger/chart-eg.json` and `chart-ksa.json`, R1's, R2a's and
  R2c's rows included, maps to one line); `RulesetParserTest` additions (`tax` needs `taxCode`, `signed`,
  `journalKind`); `Camt053ParserTest` (versions .02 and .08, balances, signs, an XXE payload refused);
  `ZohoExportTemplateTest` (columns, BOM, decimals, account map).

### 12.2 Integration (Testcontainers, module-scoped)

| Test | Proves |
|---|---|
| `R2bMigrationsIT` | every R2b migration applies on R1's schema alone and after R2a's migrations; R1 view column prefixes unchanged |
| `RowLevelSecurityIT`, `PrincipalIsolationIT` (R1, extended) | new tables and views have tenant and entity RLS; a portal session reads zero rows of every R2b relation (DENY by R2a's `V9_3`) |
| `PeriodLifecycleIT` | soft close routes RULE journals late and still takes ADJUSTMENT journals; CLOSED refuses both (MZ001); reopen refusals in order (`not_latest_closed`, `opening_period`); re-close recomputes `period_balance` and `close_count` 2; `frozen_balances_match` holds |
| `ManualJournalIT` | L1 maker-checker; 409 `/problems/period-closed` with `periodId` and no database text; an approved journal posts into a SOFT_CLOSED period and fails `period_closed` once CLOSED |
| `CloseChecksIT` | each of the 12 checks: PASS and FAIL fixtures with the evidence rows |
| `CloseTaskGuardIT`, `RecurringJournalIT` | MZ024 rules, MZ001 on a CLOSED period's task; balanced constraint, self activation, MZ008 frozen rows, USD conversion, auto-reverse on day 1 |
| `VatReturnIT` | build from tagged postings (inserted directly); drill-down sums equal boxes; LOCK snapshot, hash, watermark and settlement journal; MZ022 on LOCKED and FILED; MZ021 order; a journal numbered after the lock lands in the next return exactly once; the TAX payment job row |
| `WhtReturnIT` | WHT postings tagged `EG-WHT-1/3/5`; clock advanced to 2027-01-03; return 2026-Q4; Dr WHT_PAYABLE / Cr WHT_DUE `[WHT:ETA:2026-Q4]` |
| `FeeInvoiceTieoutIT` | MISSING, CANDIDATE, MISMATCH (tolerance boundary 1.00), MATCHED; idempotent exception; reclass journal and tags |
| `OutputCoverageIT` | the four detectors; references with `#`, without `SB`, with Arabic-Indic digits; R2a refund VAT as returns; resolutions; comparison; the KSA source over a stub `commerce.v_issued_document_ref` and its coverage-only DRAFT (T4 409 `box_map_missing`) |
| `FxRevaluationIT` | exposure per account and currency; per-currency balance kept; day-1 reversal nets to zero; missing CLOSING rate 409 |
| `InventoryTrueUpIT`, `ExpectedFeeAccrualIT` | counted + in transit - book; approval, rejection BLOCKED, 422 `unknown_sku`; accrual priced by the fee engine, reversed on day 1 |
| `RulesetSimulationIT` | draft, simulate (TB diff), MZ023 `retroactive` and `overlap`, approve, previous SUPERSEDED, repost of OPEN periods only, CLOSED periods untouched |
| `AuditChainIT` | batches chain in `chain_seq` order; each MZ008 guard rule; verify finds a row altered with triggers disabled (test superuser, `session_replication_role = replica`); a clone verifies; the unchained tail |
| `FinancialStatementsIT` | P&L = movements; balance sheet balanced; cash flow `unreconciledMinor` 0; frozen columns for CLOSED periods |
| `DailyFlashIT`, `ZohoExportIT`, `Camt053ImportIT` | one query per tile; one outbox email per eligible `dailyFlash.recipientUserIds` user; FULL scope and `c{close_count}` reuse; the DTB camt.053 gives the same lines and balances as R1's DTB file |
| `MonthEndSeedIT` | section 9.4 on the built `month-end` seed |
| `SqlContractTest` (R1) | no `now()`/`current_date` in business SQL; views `security_invoker`; SECURITY DEFINER only on the listed platform functions |

### 12.3 Concurrency (`ConcurrencyIT` additions, real threads)

Close against the posting worker on the same period (no posting lands after the close; late ones route); two LOCKs of
one return (one wins, the other 409); two T6 `FEE_INVOICE_CONFIRM` commands for one key (one event); the numbering job against `numberNow`
(no gap, no duplicate `entity_seq`); two reopen requests (one approval).

### 12.4 Budgets and web

VAT build <= 5 s and simulation <= 10 s on the demo month; a CHECKS run <= 5 s; chain lag <= 10 s in the tour; flash
<= 1 s. Web: component tests for the close page, the return drill-down, the coverage dialog and the journal form's
problem rendering; en and ar catalogs complete; the R1 accessibility checks on every new route.

## 13. Lanes

### 13.1 Contracts phase (one phase C for R2a, R2b and R2c; r2-integration 10.1)

The integrator freezes the shared surface once for all three milestones before the module lanes: every migration file
of r2-integration 1.2 with DDL, triggers, views and function signatures (R2b: `V19_5`, `V24_5`, `V39_5`, `V49_5`,
`V89_5`, `V125`-`V127`, `V130`-`V131`, `V164`-`V165`); `SqlStateProblems` entries, `Permission`/`Role`/`MODULES`,
`ApprovalSubjectTypes`; the job payload records of section 5 and the event payload records of section 4.2 in their API
packages; the chart resources and `OpenItemKeys` (LED); OpenAPI for section 6 and regenerated TS types;
`SqlContractTest` owner rows for V100-V169; WEB-D's registrations (nav section `close`, the three feature folders,
the landing scenario picker). Exit: backend compiles, migrations apply fresh, `ApplicationModules.verify()`,
`RowLevelSecurityIT` and `PrincipalIsolationIT` green.

### 13.2 Module lanes (r2-integration 10.2; each lane builds R2a, then R2b, then R2c scope; one owner per path)

| Lane | R2b paths | Builds |
|---|---|---|
| PLAT | platform packages (R2b parts), `V164`, `V165`; web `features/audit`, `settings`, `approvals` | 2.4, 6.6, 6.7 registrations, 11.10 |
| LED | `app.mizan.ledger`, `app.mizan.postingrules` (R2b parts), `V19_5`, `V24_5`, `ledger/chart-*.json`, `postingrules/eg-system.json`, `OpenItemKeys`; web `features/ledger` (journal form), `postingrules`, `golive` (Books callout) | 3.1, 4.1, 4.2 rules, 4.4, 6.1, 6.2, 7.1, 7.5, 11.1, 11.2 |
| CLS | `app.mizan.close` (new), `V130`, `V131`, `close/templates/EG-v1.json`; web `features/close` | 2.1, 3.3, 4.6, 4.8, 6.4, 7.2, 7.4 |
| TAX | `app.mizan.tax` (R2b parts), `V125`-`V127`, `tax/boxes/*.json`; web `features/tax` | 2.2, 2.3, 3.2, 4.3, 4.5, 6.3, 7.3, 7.6, 11.9 |
| REP | `app.mizan.reporting` (R2b parts), `V89_5`, `reporting/lines/EG-v1.json`; web `features/statements`, `reports` (daily flash), `exports` | 3.4, 4.7, 6.5, 11.8 |
| COM | commerce and intake R2b parts, `V39_5`, `V49_5` | 3.5, 11.4, 11.5 |
| OPS | settlement and banking R2b parts (Java only) | 11.6, 11.7 |
| GEN | `app.mizan.seed.generator.r2b`, `r2b/` outputs, `R2bSeedSteps`, `MonthEndSeedIT`, builder registration | 9 |
| WEB-D | shell, kit, router, `features.ts`, `catalog.ts`, nav, landing picker | section 8 registrations |
| E2E | `e2e/tours/r2b-tax-and-close.spec.ts`; `e2e/support`: `openDemo(page, persona, { scenario = 'going-live' })` and R2b test-id maps | section 10 |

Heavy commands (Testcontainers, Spring contexts, Playwright) run only through `bash /d/Freelance/_shared/heavy.sh`.

### 13.3 What R2b needs from R2a (the tour runs after R2a's gate)

1. The reverse-charge posting of `BillApproved` on `INPUT_VAT_RC` / `OUTPUT_VAT_RC` (2220, not 2210) and the Orbit
   card charge of R2a 9.4.
2. `payables.request-tax-payment` handling `tax.TaxPaymentRequest`, which R2a defines in tax's API package with R2b's
   members of section 5, `accountSystemKey` included (r2-integration 4.5; r2a.md 5.1 still lists it without).
3. Step-up on approval decisions whose policy has `"stepUp": true` (PERIOD_REOPEN).
4. `tax.sync-eta` with the SENT direction hook, and no `payables.create-draft-bill` for documents issued by PROVIDER
   parties.
5. `GET /api/e-invoices` returning SENT rows and filtering by `direction` and `source` (r2-integration 4.2); its manual
   sync is `POST /api/e-invoices` `{"action": "SYNC"}`.
6. `LedgerAccounts.create` callers (seed cash box **1140** CASH-HO and card payable 2160) passing `report_line` and
   `revalue`.
7. R2a's rules (`r2a.json`) carrying the tax tags of r2a.md 4.3 from the start, using the DSL `tax` member of 11.2.
8. A CASH_COUNT statement as the cash-box count (no `banking.cash_count` table), which `bank_reconciled` leaves to R2a.

From R2c (r2-integration 4.5): R2b publishes `tax.v_cash_expectation` with the keys of 3.2 and `reference` = the
open-item key (G6); R2c's LANDED rows win same-day ties through R1's `revision` inside `v_product_cost`, so `fn_sku_costs_at` is not re-created (G7);
R2b's KSA `CoverageSource` reads R2c's `commerce.v_issued_document_ref` (G8; `NOT_APPLICABLE` while the view is
absent); R2b assigns report lines to R2c's accounts in the one chart resource (G10, section 11.1); SA01 copies of R2b's
policies are R2c's `c10`-`c14` in `V169`.

### 13.4 Integrator checks

Migration names and order across `_3`, `_5`, `_7`, `_9` (r2-integration 1.2); clone functions copying every
milestone's columns; one chart resource per pack (`ledger/chart-eg.json`, `chart-ksa.json`) with unique codes and system
keys; one ruleset resource set (`eg-system.json`, `r2a.json`, `r2c.json`); one permission table; one e-invoice list
endpoint (`GET /api/e-invoices`); approval policy ids `201`-`208`, `301`-`305`, `c01`-`c14`; SQLSTATE blocks; R2b's 19
endpoints within PRODUCT 10.3; the R1, R2a, R2b and R2c tours green on one seed build.

### 13.5 Java dependencies (rows for SPEC 4.1)

close -> ledger (`Periods`, `LedgerNumbering`, `BusinessEvents`), settlement and banking (job records), platform
(approvals, audit); close reads tax, banking, intake, commerce and disputes views with runtime SQL. tax -> ledger,
platform; payables -> tax (the `TaxPaymentRequest` record). postingrules -> ledger. reporting -> every module's views.
No cycle: tax never calls close; ledger never calls close or tax.

## 14. Decisions

1. **SQLSTATEs.** Block MZ020-MZ029; R2b uses MZ021-MZ024. MZ020 stays unused because R1's posting trigger already
   refuses a non-ADJUSTMENT journal in a SOFT_CLOSED period with MZ001.
2. **Migrations.** `_5` point versions in R1 ranges and the integer slots V125-V127, V130-V131, V164-V165
   (r2-integration 1.2); V125 is a no-op fallback in the merged build; no disputes or intake-kind migration (R1 already lists FEE_INVOICE_MISMATCH, STOCK_SNAPSHOT and ISSUED_DOCUMENTS).
3. **Periods follow R1's machine.** Transitions in `ledger.Periods` with version compare-and-set, no transition
   trigger (R1 D10); REOPENED accepts every journal as R1 defines; SOFT_CLOSED takes ADJUSTMENT journals only. A
   REGULAR period closes in two steps (OPEN -> SOFT_CLOSED -> CLOSED) so the system-journal cut-off happens before the
   final close; R1's OPEN -> CLOSED row stays for the OPENING period at go-live.
4. **Manual journals are ADJUSTMENT journals** (R1's kind; no separate MANUAL kind); they never route late; a CLOSED
   period answers 409 `/problems/period-closed` at request time and again at approval.
5. **Watermark.** A per-entity gapless `entity_seq` across years (R1's `number_seq` restarts each year); LOCK numbers
   pending journals under numbering's lock first, so each posting lands in exactly one return.
6. **Tax tags** are posting columns (`tax_role`, `tax_key`) beside R1's `tax_code`; tax reads them through a new
   `ledger.v_tax_posting` instead of widening `v_posting`, which R2a extends.
7. **Box maps** are versioned SQL functions plus Java label resources; selection by code, role and account (account
   type for reverse charge), so R1's `REVERSE_CHARGE_VAT` and R2a's `OUTPUT_VAT_RC` both count. Box codes are Mizan's,
   marked "verify per client". Only EG maps ship; other packs get 409 `box_map_missing`.
8. **Accounts.** Codes are r2-integration 5's. R1's INPUT_VAT, UNREALIZED_FX and courier fee accounts are reused;
   1430, 2220, 2260, 6210 and 6220 are R2a's rows (first poster) and R2b only sets their report lines; R2b owns 1440,
   1510, 1519, 2250, 2270, 2410, 2420, 3100, 3200, 6230, 6240 and the header 1500; the cash box is 1140 (1130 is R2c's
   ALX bank); expected fees accrue on the courier fee accounts.
9. **Keys and snapshots carry codes, not uuids**, because R1's clone remaps only keys of the form `Type:<uuid>`; the
   lock snapshot's hash therefore verifies in every sandbox.
10. **No tie-out state on documents.** R2a owns `tax.e_invoice_document` and its immutability trigger; MATCHED is
    derived from the posted `FeeInvoiceEvidenced` event, so R2b only inserts SENT rows.
11. **Fee-invoice reclass** is dated the invoice's issue date (input VAT is claimed in the period of the evidence);
    a within-tolerance difference goes to COURIER_FEES_OTHER untagged.
12. **VAT settlement** is a RULE journal dated the period end (late-routed if the period no longer takes system
    journals), untagged so it never enters a later return; a TAX payment is requested only for a payable balance; a
    refundable balance stays a `TAXREF` item.
13. **Withholding** returns are quarterly (Form 41), stored on the quarter's last month with period code `2026-Q4`;
    WHT_PAYABLE moves to the keyed
    WHT_DUE that the TAX payment settles.
14. **FX revaluation** uses the CLOSING rate dated the period end, posts functional-only REVALUATION lines with the
    UNREALIZED_FX offset in the same currency (ADR-002 per-currency balance), revalues only `revalue` accounts, runs
    once per period after the accruals, and reverses on day 1.
15. **Inventory true-up** follows PRODUCT (counted at current cost vs the INVENTORY balance) and adds goods in transit,
    so parcels on the road do not read as shrinkage; non-catalog stock bought on bills stays visible in the variance.
16. **Scenario seed.** Two scenarios only: `month-end` is a second SEED tenant cloned from `going-live` (which holds
    R1, R2a, R2b's chart and policies and R2c with SA01) and driven forward; R2b changes nothing R1's tour reads.
17. **Books full trial balance** is demonstrated in `month-end` only (`opening-tb-books.csv`); Books mode reports a
    partial opening TB through the balance sheet's `openingBalanceClearingMinor` and a non-blocking note on R1's
    go-live screen, not through a blocking "full TB" tie-out, because the R1 tour runs EG01 in Books mode on R1's
    partial TB (with its 3900 row) and asserts every
    tie-out green.
18. **Endpoints.** 19 new (ledger 1, posting rules 3, tax 6, close 7, reporting 2, platform 0), r2-integration 7.1-7.2:
    simulate and propose are one transitions endpoint; the return drill-down is a page inside `GET
    /api/vat-returns/{id}`; fee-invoice tie-outs and output coverage share one evidence list and one typed resolution
    command; the three statements are one endpoint; the audit chain status rides on `GET /api/audit-events`; the
    flash recipients are an entity setting; the late-postings report is R1's journal list; the e-invoice list is R2a's.
    No budget deviation and no SPEC section 14 row.
19. **Close template** EG-v1 has 17 tasks; the late-postings review covers journals booked late into the period, so it
    is done while the period is open; the VAT return lock is required for CLOSED (waivable with the owner's approval).
20. **Provider fee invoices never become draft bills**; they are evidence for statement fees.
21. **`bank_reconciled`** skips cash boxes (R2a's cash count, a CASH_COUNT statement, covers them); `ap_advances_tie` is NOT_APPLICABLE without
    R2a.
22. **Audit chain** hashes a canonical form without tenant-specific ids, so clones verify; the guard trigger lets the
    database accept only a correct chain, written by an asynchronous chainer.
23. **Delayed webhook** is planted with a seed-only `receiveDeferred` hook; R1's replay endpoint does the rest.
24. **Export version** of a CLOSED period is `c{close_count}`, so re-exports are idempotent until a reopen.
25. **Approval policies** use ids `...0006-000000000301`-`305` on EG01 (R2a `201`-`208`, R2c `c01`-`c14`, of which
    `c10`-`c14` are SA01 copies of `301`-`305`). Requests without an amount use `Approvals.openForReview`.
26. **The tour reads generated amounts** from `labels-r2b.json`; the figures in this contract are expectations, the
    labels are authoritative.
27. **Daily-flash subscription** is the entity setting `dailyFlash.recipientUserIds`, managed by an admin through R1's
    settings endpoint (r2-integration 7.1 b X2), not a per-user preference as PRODUCT 7 says: the platform budget has no
    room for a preferences endpoint. Ready-to-paste SPEC section 14 row: | PRODUCT 7: daily-flash email subscription
    stored in user preferences | Entity setting `dailyFlash.recipientUserIds`, edited by an admin in settings | No
    platform endpoint left in PRODUCT 10.3 (r2-integration 7.1) |
28. **Event keys start with the event type** (`ManualJournalApproved:`, `RecurringJournalPosted:`, `FxRevalued:` ...),
    R1's `BusinessEventTypes.key` convention; code-based values keep clones stable.
29. **KSA output coverage** runs in R2b's engine from R2c's `commerce.v_issued_document_ref` and blocks the close like
    EG (PRODUCT 4.6); with no KSA box map in R2, its resolutions live on a coverage-only KSA VAT DRAFT (`box_map`
    `NONE`) that cannot be reviewed or locked, so `tax.v_cash_expectation` has no KSA row and treasury keeps its own
    SA01 VAT estimate. KSA has no return-credit source, so `RETURN_WITHOUT_CREDIT_DOCUMENT` is NOT_APPLICABLE there.
30. **Portal**: no R2b fence call; R2a's deny-by-default `V9_3` covers every R2b table.
31. **Chart resources** keep R1's pattern `ledger/chart-<pack>.json`: `chart-eg.json` (R1's file, extended) and
    `chart-ksa.json` (new) (r2-integration 5, critic pass).
