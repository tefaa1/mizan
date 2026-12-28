# R2a "Pay and spend": contract specification

Status: contract for the R2a build (milestone R2a of PRODUCT section 11). Inputs: `docs/PRODUCT.md` sections 2, 3, 4.1
(refunds, own riders), 4.2 (cash box, cards), 4.3 (leakage), 4.4, 4.7, 6, 7, 8.1, 8.2, 8.8, 8.9, 10 and the R2a tour;
`docs/SPEC.md` (conventions, R1 contract); `docs/spec/platform.md` (what platform P1 delivered); `docs/spec/generator.md`
(the R1 world); ADR-001..015.

Everything in SPEC sections 1.2, 2 and 4.1 applies unchanged: money is `bigint` minor units plus an ISO 4217 code;
business dates come from `AppClock.today()` and reach SQL as the bind parameter `:today` (never `now()` or
`current_date` in business SQL); module code uses `JdbcClient` and records, never JPA; every error is
`application/problem+json` with a stable `code`; every view is `WITH (security_invoker = true)`; a module reads
another module's data only through `v_*` views and `fn_*` functions, never injects another business module's bean,
writes only its own tables, and hands work over through jobs, `BusinessEvents.submit` or platform SPIs. Where this
file says "audited" it means
`AuditLog.record(action, subjectType, subjectId, summary, data)` in the same transaction.

Where PRODUCT left room, the choice is made here and listed in section 14 (Decisions, `D1`...). Numbers in brackets
like `[D7]` point there.

**Alignment.** `docs/spec/r2-integration.md` is the single source of truth for every decision shared with r2b, r2c and
r3 (migration slots, SQLSTATE and id blocks, clone ordinals, the chart, permissions, endpoints, tours, lanes); where it
and this file disagree, it wins (below PRODUCT, SPEC + ADRs and the landed R1 contracts). This file was aligned with it
and with the landed R1 code: R2a adds seven of PRODUCT 10.2's twelve R2 base tables (`public.party_bank_account`,
`commerce.customer_refund`, `payables.bill`, `bill_line`, `payment_run`, `payment`, `tax.e_invoice_document`) and
nothing else, and 29 of the 61 R2 endpoints (section 6.7). Items found during alignment are A1... in section 14.

## 1. Scope

### 1.1 What R2a delivers

| Feature | Owner module(s) | PRODUCT |
|---|---|---|
| Books mode for the seed entity EG01 (payables and portal endpoints are `@RequiresMode(BOOKS)`) | platform (seed), all | 1, 11 |
| Vendors (supplier parties with terms, withholding category, default method) | platform | 4.4 step 1 |
| Vendor and employee bank accounts with dual control, call-back, step-up approval, cooling-off, envelope-encrypted IBANs with blind index | platform (`party_bank_account`) | 4.4, 8.9 |
| Bills: INVOICE, CREDIT_NOTE, DEBIT_NOTE, EXPENSE_CLAIM; manual entry, portal upload, ETA received documents as DRAFT bills; duplicate checks; remembered coding; evidence-dependent input VAT; reverse charge; approval routing by amount band and category | payables, tax | 4.4 steps 2-5 |
| Received ETA e-documents (mock shaped after the ETA Search Documents and document APIs): paged, rate-limited, resumable, idempotent sync | tax | 6, 4.4 |
| Payment runs: proposal rules, approval, pain.001 (XSD-validated), bank CSV, cheque list (post-dated cheques), immutable hashed versioned files, release by a human with step-up and segregation of duties, confirmation by bank match, remittance advice | payables, banking | 4.4 steps 7-9 |
| Payments outside bills: advances, supplier prepayments, customer refunds, tax payments (social insurance, salary tax) | payables | 3 (module 8), 4.4 |
| Egypt withholding at payment and the withholding report | payables, tax, reporting | 4.4 step 9, 7 |
| Employee spend: advances (عهدة), expense claims with receipt photos (re-encoded, metadata stripped), policy checks, line manager first (portal) with the finance manager as fallback, settlement of the advance, remainder returned to the cash box | payables, platform | 4.4 "Employee spend" |
| Cash box (خزينة): cash payments with numbered bilingual vouchers; a count by denomination **is** a CASH_COUNT statement of the cash-box money account (no count table); variance approval | banking, payables, intake | 4.2 |
| Own riders: OWN_RIDERS provider, rider manifest through intake, cash handed in posts Dr Cash box / Cr Cash at courier, numbered receipt voucher | settlement, intake | 4.1 "Own riders" |
| Company card statements (CARD kind): card lines matched to bills (realized FX) or coded directly (reverse charge on foreign services); card balance cleared by the bank debit | banking, intake | 4.2 |
| Customer refunds after delivery (bank transfer in a run, store credit, or back to the original gateway payment), refund approvals, payee details encrypted and decrypted only with `refunds:pay` | commerce, payables | 4.1 "Customer refunds" |
| Payroll journal import (PAYROLL kind) and the tax payments it creates | intake, payables | 4.4 "PayrollImported" |
| Realized FX when a foreign-currency open item is settled (trading-account method) | ledger, postingrules | 4.7 |
| Local auth (`app.auth.mode=prod`): invited users, Argon2id, TOTP, idle timeout, audited logins; step-up (TOTP within 5 minutes) in both modes; demo authenticator panel | platform | 8.9 |
| Portal (`/portal`, audience `portal`): employee and supplier screens 39-42, party fence on every portal-readable table, `portal_deny` on all others | platform, payables, reporting, design | 2, 8.1, 8.8 |
| Delegation (time-boxed role grant with an amount cap); approval reminders and escalation in business days | platform | 2, 8.2 |
| Courier scorecard, leakage report, courier balance tie-out (BALANCE_REPORT kind) | reporting, intake | 4.3 step 8, 7 |
| Statements of account for suppliers and employees (back office and portal); AP aging and cash requirements; advances and cash box report | reporting | 7 |
| Screens 27-32 (back office) and 39-42 (portal) | payables, platform, commerce, reporting, design | 10.4 |

### 1.2 Out of R2a (deferred or out of scope)

- CSV import of bills (manual entry, portal upload and ETA cover capture) [D21]; landed cost, UBL and QR (R2c).
- VAT return, withholding settlement and the Form 41 file, fee-invoice tie-out, ETA *issued* documents and coverage
  (R2b). R2a records withholding at payment and shows the withholding report only.
- Applying a supplier prepayment outside a run, and zero-amount settlements [D17].
- Wallet money accounts and wallet statements (kind WALLET is accepted by the schema; no seed, no screen) (R2c).
- Payroll calculation, per-employee salary files, WPS files (non-goals); the net pay is transferred outside Mizan and
  cleared by the bank match.
- SSE in the portal (the portal re-fetches on focus); cheque amounts in words; the full trial balance and chart mapping
  for Books-mode go-live (R2b).
- Real bank or ETA connections: both are in-process mocks (`/mock/**`, profile `mocks`), labeled "Mock provider".

### 1.3 The R2a story ("going live today", continued)

The business date stays **Wednesday 2 December 2026**. From R2 the seed's entity EG01 runs in **Books mode** (PRODUCT
11). Sahra Botanicals keeps its suppliers, staff spend, refunds and payroll journal in Mizan from the November cut-over:
November's supplier and expense-claim bills were approved in November and paid by one payment run released on Monday
30 November (value date 1 December) from Delta Trust Bank (`DTB-EGP`). Own-rider deliveries started on Tuesday
1 December, so the head-office cash box opened that day with the riders' cash. The company card (`CARD-EGP`) carries
November's foreign ad spend. Everything R1 seeded is unchanged, and the go-live is still IMPORTED (the R1 tour posts
it), so the R1 tour still runs on the R2a seed. Section 9 lists the seed; section 10 maps the tour.

## 2. Schemas and tables

### 2.1 Migration files

Version numbers follow r2-integration.md 1 (rules M1-M5, map 1.2): a change inside an R1 module uses a point version on
the **last number of that module's range** with the milestone suffix `_3` (R2b `_5`, R2c `_7`, R3 `_9`); a second
R2a file of one module is `V19_3_1__...`. R2a's own slots are payables `V100`-`V103` (`V104`-`V119` free), tax
`V120`-`V121` (`V122`-`V124` R2a reserve), platform `V160`-`V162` (`V163` R2a reserve). Databases are always built fresh
(every gate starts from an empty volume, Testcontainers starts empty, the R2 seed is rebuilt by the R2 code), so Flyway
keeps `outOfOrder=false` in every profile and no R2a migration backfills data [D2]. On a fresh database a point version
runs right after the R1 files of its range, so it may only use objects of its own schema, of `public` created by
`V1`-`V9_3`, and of lower versions; it never reads a payables, tax-R2 or platform-R2 object.

| File | Owner | Content |
|---|---|---|
| `V9_3__platform_r2a_portal.sql` | platform | upgrades R1's portal registry and fence (`V8`): deny-by-default `platform_enable_rls`, fence `include_team`, REFERENCE mode, `platform_portal_party_ids`, the four columns the fence reads (`approval_request.party_id`, `approval_decision.party_id`, `document.party_id`, `idempotency_key.user_id`), registration of the platform tables (section 2.3). Runs before every module migration |
| `V19_3__ledger_r2a.sql` | ledger | `posting.party_id` (and `posting.document_date` if R1 lacks it), `open_item.functional_balance_minor`, `v_posting` and `v_open_item` re-created with the new columns appended, `ledger.fn_party_statement`, fence on `posting` and `open_item`, REFERENCE on `account` |
| `V24_3__postingrules_r2a.sql` | postingrules | only when R1 installs the EG system ruleset by migration (section 2.9) |
| `V39_3__commerce_r2a.sql` | commerce | `commerce.customer_refund`, guard, `commerce.v_customer_refund`, clone step 3950 |
| `V49_3__intake_r2a.sql` | intake | oracle method `COMPUTED` added to the three `oracle_method` CHECKs; built-in templates need no DDL. The statement and template `kind` CHECKs already hold PRODUCT's full 15-kind list in R1 (`V40`), so nothing is widened |
| `V59_3__settlement_r2a.sql` | settlement | `provider_contract.kind` CHECK rewritten to PRODUCT's full list (COURIER, AGGREGATOR, OWN_RIDERS, PLATFORM_WALLET, MARKETPLACE, GATEWAY; r2c D13); `v_contract_terms` gains `settle_to_money_account_code` (appended) |
| `V69_3__banking_r2a.sql` | banking | `money_account` columns incl. `cash_balance_minor` and its CHECK (kinds already BANK, CASH_BOX, WALLET, CARD in R1), `bank_line` and `bank_rule` category CODED (+ CARD_SETTLEMENT, CASH_WITHDRAWAL) and coding, views incl. `banking.v_cash_count` over intake's statements. **No count table, no clone step** |
| `V89_3__reporting_r2a.sql` | reporting | `v_courier_scorecard`, `v_leakage`, `v_courier_balance_tieout` and its line function (read R1 views only) |
| `V100__payables_schema.sql` | payables | schema, grants, the four tables of section 2.4 (allocations are a JSON column of `payment`), fences |
| `V101__payables_guards.sql` | payables | state-machine, SoD, totals, immutability and allocation triggers |
| `V102__payables_views.sql` | payables | views of section 3 incl. `v_payment_allocation` over the JSON and `v_cash_expectation` |
| `V103__payables_clone.sql` | payables | clone steps 10000-10030 |
| `V120__tax_e_invoice_document.sql` | tax | `tax.e_invoice_document` complete (base columns and every R2c column of r2-integration 4.1), guard, `tax.v_e_invoice_document`, clone step 12000 |
| `V121__tax_r2a_codes.sql` | tax | `tax_code.kind` adds WITHHOLDING; `EG-WHT-1`, `EG-WHT-3`, `EG-WHT-5`, `EG-OUT-OF-SCOPE`; REFERENCE on `tax_code` |
| `V160__platform_r2a_auth.sql` | platform | local-auth and step-up columns, approvals (line manager, category, RETURN, VERIFY evidence, reminders), delegation, `public.v_approval_decision`, document kinds, connector kind ETA_MOCK, login functions. **No `balance_guard` table** |
| `V161__platform_r2a_bank_accounts.sql` | platform | `public.party_bank_account`, guard, fence, clone step **195** |
| `V162__platform_r2a_seed.sql` | platform | personas 11-12 and their grants, the delegation grant, R2a parties and their payables settings, approval policies `...0006-000000000201`-`208`, EG01 to BOOKS with its R2a settings, the ETA connector |

### 2.2 Platform (`public`)

**`app_user` (V160, additive).** Local accounts exist only in `prod` auth mode; personas never get a password.

| Column | Type | Notes |
|---|---|---|
| `password_hash` | `text null` | Argon2id PHC string (`$argon2id$v=19$m=19456,t=2,p=1$...`) |
| `password_set_at` | `timestamptz null` | |
| `invite_token_hash` | `bytea null` | SHA-256 of the one-time invitation token; cleared on acceptance |
| `invite_expires_at` | `timestamptz null` | 72 hours after the invitation |
| `totp_secret_ciphertext` | `bytea null` | AES-GCM envelope (R1 helper, `MIZAN_DATA_KEY`); 20 random bytes in prod, a fixed demo secret per persona in demo [D12] |
| `totp_key_id` | `text null` | key id of the envelope |
| `totp_enrolled_at` | `timestamptz null` | |
| `totp_last_step` | `bigint null` | last accepted 30-second step; a code of the same or an earlier step is refused (replay) |
| `failed_logins` | `int not null default 0` | reset on success |
| `locked_until` | `timestamptz null` | 15 minutes after the 5th consecutive failure |
| `last_login_at` | `timestamptz null` | |

`create unique index app_user_login_email on app_user (lower(email)) where password_hash is not null` (one login per
address across tenants). `platform_find_login(p_email text)` (SECURITY DEFINER, `set search_path = public, pg_temp`)
returns `(user_id, tenant_id, app, password_hash, totp_enrolled boolean, active, locked_until)` for an active user of a
`REAL` tenant only; `platform_record_login(p_user uuid, p_success boolean)` updates `failed_logins`, `locked_until`
and `last_login_at` (also SECURITY DEFINER, same tenant-kind check). Both are granted to `mizan_app` only.

**`party_bank_account` (V161, new).** Tenant-wide like `party`.

| Column | Type | Constraint |
|---|---|---|
| `id` | `uuid` | pk |
| `tenant_id` | `uuid not null` | FK `tenant`, cascade |
| `party_id` | `uuid not null` | FK `party`; party kind SUPPLIER or EMPLOYEE (trigger, MZ010-style `invalid_party_kind` is a 422 from the service; the trigger raises P0001) |
| `currency` | `char(3) not null` | |
| `bank_name` | `text not null` | |
| `bic` | `text null` | `^[A-Z]{6}[A-Z0-9]{2}([A-Z0-9]{3})?$` |
| `account_holder_name` | `text not null` | |
| `iban_ciphertext` | `bytea not null` | AES-GCM envelope of the canonical IBAN (no spaces, upper case) |
| `iban_key_id` | `text not null` | |
| `iban_hmac` | `bytea not null` | HMAC-SHA-256 blind index of the canonical IBAN (R1's blind-index helper, as for customer data) |
| `iban_last4` | `text not null` | `^[0-9A-Z]{4}$` |
| `state` | `text not null` | REQUESTED, VERIFIED, APPROVED, COOLING_OFF, ACTIVE, RETIRED, REJECTED |
| `origin` | `text not null` | PORTAL, BACKOFFICE, OPENING |
| `requested_by` | `uuid not null` | FK `app_user` |
| `requested_at` | `timestamptz not null` | |
| `verified_by`, `verified_at` | `uuid null`, `timestamptz null` | FK `app_user`; copied from the level-1 (VERIFY) decision of the BANK_ACCOUNT approval |
| `callback` | `jsonb null` | the VERIFY decision's evidence `{"callBackNumber": "+20 2 2345 6789", "calledAt": "2026-12-02T10:40:00+02:00", "numberSource": "VENDOR_MASTER", "contactName": "...", "note": "..."}`; the number must equal the vendor master's `callbackPhone`, never one from the request |
| `letter_document_id` | `uuid null` | FK `document` (the bank letter, a multipart part of the request command) |
| `approval_request_id` | `uuid null` | FK `approval_request`; the BANK_ACCOUNT request opened with the request (level 1 VERIFY, level 2 owner) |
| `approved_by`, `approved_at` | `uuid null`, `timestamptz null` | |
| `cooling_off_until` | `date null` | business date from which the account may become ACTIVE |
| `activated_on`, `retired_on` | `date null` | business dates |
| `rejected_by`, `rejection_reason` | `uuid null`, `text null` | |
| `replaces_account_id` | `uuid null` | FK `party_bank_account` (the ACTIVE account it will retire) |
| `version` | `int not null default 0` | |
| `created_at` | `timestamptz not null default now()` | |

Constraints: `party_bank_account_verifier_check CHECK (verified_by is null or verified_by <> requested_by)`,
`party_bank_account_approver_check CHECK (approved_by is null or (approved_by <> requested_by and approved_by <>
verified_by))`; partial unique indexes `party_bank_account_one_active (tenant_id, party_id, currency) where state =
'ACTIVE'` and `party_bank_account_one_pending (tenant_id, party_id) where state in ('REQUESTED','VERIFIED','APPROVED',
'COOLING_OFF')`; index on `(tenant_id, iban_hmac)`. Trigger `party_bank_account_guard` (BEFORE UPDATE): only the
transitions of section 7.4 (MZ010), and the IBAN columns, `party_id`, `currency` and `requested_by` never change
(MZ008). RLS: `platform_enable_rls`, then `platform_enable_portal_fence('party_bank_account', 'party_id', null, false)`
(own party only, never the line manager's team). Clone step `195` (platform range 0-999, after `document` 190 because of the letter FK). View `public.v_party_bank_account` (security
invoker; `id, party_id, currency, bank_name, bic, iban_last4, state, origin, cooling_off_until, activated_on,
retired_on, replaces_account_id`, never ciphertext) is what payables SQL and triggers read.

**Other platform columns (additive; `V9_3` adds the four the portal fence reads, `V160` the rest).**

| Table | Change | Why |
|---|---|---|
| `approval_request` | `party_id uuid null` (the subject's party: the employee for claims and advances, the vendor for bills and bank accounts), `line_manager_user_id uuid null`, `category text null`, `reminders_sent int not null default 0`, `last_reminded_on date null`, `escalated_on date null`; `state` adds `RETURNED` | line-manager level, category routing, reminders, portal fence |
| `approval_policy` | rules JSON (no DDL): a level may carry `"kind": "LINE_MANAGER"` (with `fallbackPermission`) or `"kind": "VERIFY"` (with `evidence: ["callBackNumber", "calledAt"]`); policy members `categories`, `reminders`, `stepUp` | approval routing (section 7.6) |
| `approval_decision` | `party_id uuid null` (copied from the request by the guard trigger); `evidence jsonb null` (VERIFY levels; required there, `approval_decision_evidence_check` by trigger); `decision` adds `RETURN` | portal fence; return for information; call-back evidence |
| `role_grant` | `delegate_of_user_id uuid null` FK `app_user`, `note text null`; R1's `amount_cap_minor` (present since V1, unused in R1) now applies to every money command the grant authorizes; `CHECK (delegate_of_user_id is null or (delegate_of_user_id <> user_id and valid_to is not null and valid_to <= valid_from + 31))` (`role_grant_delegation_check`) | delegation |
| `document` | `party_id uuid null` FK `party`; `kind` CHECK = R1's list (UPLOAD, EVIDENCE_PACK, EVIDENCE_CSV, EMAIL, EXPORT, PRINT, SAMPLE) + `RECEIPT`, `INVOICE`, `PAYMENT_FILE` | portal fence; receipts, supplier invoices and bank letters, payment files |
| `idempotency_key` | `user_id uuid null`; the stored scope of a portal request is `METHOD route user:{userId}` | portal fence |
| `connector` | `kind` CHECK = R1's list (SHOPIFY_MOCK, COURIER_FEED_MOCK, FX_MOCK) + `ETA_MOCK` (R2c rewrites it in `V168` as a pattern) | ETA sync |

**Balance guards (platform API, no table)** [D10]: `platform.BalanceGuards.move(entityId, key, deltaMinor, currency,
reference)` (platform is injectable everywhere, SPEC 4.1) dispatches by key prefix to the platform SPI
`BalanceGuardProvider` (`prefix()`, `move(...)`, `balance(entityId, key)`), implemented by banking for `CASHBOX:{code}`
(the only prefix in R2). Banking's provider runs `update banking.money_account set cash_balance_minor =
cash_balance_minor + :delta ... returning cash_balance_minor` on the CASH_BOX account in the caller's transaction (row
lock); the CHECK `money_account_cash_non_negative` refuses a negative balance (409 `insufficient_cash`, section 2.10).
Every move is audited `balanceguard.moved {key, deltaMinor, reference}`. Readers use
`banking.v_money_account.cash_balance_minor`. A module that moves cash (payables, settlement, banking) never calls
banking's bean: it calls the platform API, which reaches banking through the SPI (r2-integration 3.2).

`party.settings` gains the typed section `payables` (validated by `PartySettings.Payables` on write):
`{"paymentTermsDays": 7, "termsBasis": "CALENDAR", "defaultMethod": "TRANSFER" | "CHEQUE", "chequeDate": "DUE_DATE" |
"VALUE_DATE", "whtTaxCode": "EG-WHT-1" | "EG-WHT-3" | "EG-WHT-5" | null, "priority": 1-9 (1 first), "defaultAccountCode":
"6410", "defaultTaxCode": "EG-VAT-14", "currency": "EGP", "resident": true, "etaRegistered": true, "onHold": false,
"holdReason": null, "callbackPhone": "+20 2 2345 6789", "category": "PACKAGING"}`. `legal_entity.settings` gains
`payables`, `expensePolicy`, `commerce.returnWindowDays` and `taxRegistrationNumber` (section 9.2).

### 2.3 Portal isolation (`V9_3`)

R1's `V8__platform_review_hardening.sql` (platform.md 1, 3) lands the portal plumbing R2a builds on: the helpers
`platform_principal_kind()`, `platform_portal_party_id()`, `platform_portal_user_id()`, the owner-only registry
`platform_portal_table` and `platform_enable_portal_fence(regclass, party_column, user_column)`; `PrincipalIsolationIT`
fails when a registered table lacks its fence. `V9_3` keeps that entry point and its three-argument call form, adds a
fourth argument `include_team boolean default false`, adds the registry columns `mode text not null default 'FENCE'`
and `include_team boolean not null default false` (R1's registry is keyed by `schema_name`, `table_name`; [N1] is
settled: V8 landed with exactly these names), replaces R1's `platform_portal_table_column_check` with
`mode = 'REFERENCE' or party_column is not null or user_column is not null` (a REFERENCE row has no column), and adds
two siblings. This is the one portal mechanism of R2 (r2-integration 4.3): r2b and r2c make no
`platform_enable_portal_fence(t, null, null)` calls, because `V9_3` runs before every module migration (section 2.1)
and their tables are DENY already.

- `platform_portal_party_ids(p_include_team boolean) returns uuid[]` (STABLE, SECURITY DEFINER, `set search_path =
  public, pg_temp`): `platform_portal_party_id()` plus, when `p_include_team`, the ids of `EMPLOYEE` parties whose
  `manager_user_id = platform_portal_user_id()`; only rows of `app.tenant_id`; `'{}'` when a setting is missing. It must
  be DEFINER because `party` itself is fenced (a policy that reads its own table through RLS recurses).
- **Fence** (RESTRICTIVE policy `portal_fence`, FOR ALL, USING and WITH CHECK):
  `platform_principal_kind() in ('staff', 'system') or (platform_principal_kind() = 'portal' and (<party_column> = any
  ((select platform_portal_party_ids(<team>))::uuid[]) or <user_column> = platform_portal_user_id()))`. A null column is
  left out of the OR. `platform_enable_portal_fence(tbl, party_column, user_column, include_team boolean default
  false)` creates the policy, drops `portal_deny`, and registers mode `FENCE`.
- **Reference**: `platform_enable_portal_reference(tbl)` registers mode `REFERENCE`, drops `portal_deny`, and adds the
  RESTRICTIVE policies `portal_ref_insert`, `portal_ref_update`, `portal_ref_delete` that refuse a `portal` principal;
  a portal session may SELECT every row its tenant and entity policies allow.
- **Deny by default**: RESTRICTIVE policy `portal_deny` (FOR ALL) `platform_principal_kind() <> 'portal'`. `V9_3` adds
  it to every existing table with `tenant_isolation` that is not registered and redefines `platform_enable_rls` to add
  it to every later table; the two functions above drop it when they register.

| Table | Mode | Party column | User column | Team | Registered by |
|---|---|---|---|---|---|
| `public.party` | FENCE | `id` | `user_id` | yes | `V9_3` |
| `public.app_user` | FENCE | | `id` | | `V9_3` |
| `public.document` | FENCE | `party_id` | `created_by` | yes | `V9_3` |
| `public.idempotency_key` | FENCE | | `user_id` | | `V9_3` |
| `public.audit_event` | FENCE | | `actor_user_id` | | `V9_3` |
| `public.approval_request` | FENCE | `party_id` | | yes | `V9_3` |
| `public.approval_decision` | FENCE | `party_id` | `decided_by` | yes | `V9_3` |
| `public.legal_entity`, `public.business_calendar`, `public.approval_policy` | REFERENCE | | | | `V9_3` |
| `public.party_bank_account` | FENCE | `party_id` | | no | `V161` |
| `ledger.posting`, `ledger.open_item` | FENCE | `party_id` | | yes | `V19_3` |
| `ledger.account` | REFERENCE | | | | `V19_3` |
| `tax.tax_code` | REFERENCE | | | | `V121` |
| `payables.bill`, `payables.bill_line`, `payables.payment` | FENCE | `party_id` | | yes | `V100` |
| every other table with `tenant_isolation` (every R2b, R2c and R3 table included) | DENY | | | | `platform_enable_rls` |

r2-integration 4.3 names the business tables (bills, payments, bank accounts, approvals, documents, tax codes); the
platform rows above that it does not list (`party`, `app_user`, `idempotency_key`, `audit_event`, the REFERENCE
platform tables) and the ledger rows are what the portal endpoints need to work under RLS (own profile, idempotent
portal POSTs, own audit trail, entity name, the statement of account through `fn_party_statement`) [A3].

`public.tenant` and `public.work_item` stay the RowLevelSecurityIT exceptions. A portal request binds through
`EntityScope.runAsPortal(tenant, entityIds, partyId, userId, work)` (R1 platform API): `PrincipalKind.PORTAL`, the
tenant's entities as scope, `app.party_id` = the session's party and `app.user_id` = the user (section 6.1). A line
manager therefore sees the advances, claims, receipts, approval requests and AP or advance postings of their direct
reports, never their bank accounts, and nothing in any DENY table.

### 2.4 Payables (`payables`, V100-V103)

V100 creates the schema with `grant usage on schema payables to mizan_app` and `alter default privileges in schema
payables grant select, insert, update, delete on tables to mizan_app`. Every table has `tenant_id uuid not null
references tenant(id) on delete cascade` and `entity_id uuid not null references legal_entity(id)`, then
`platform_enable_rls`, `platform_enable_entity_rls`, and (where marked) `platform_enable_portal_fence(..., 'party_id',
null, true)` (team: a line manager sees the direct reports' rows). Foreign keys between payables tables are NO ACTION. Document numbers are `{PREFIX}-{entityCode}-{yyyy}-{seq:6}`
(prefixes BILL, CN, DN, CLM, RUN, PAY, ADV), assigned at creation as max + 1 per (entity, prefix, year) under
`pg_advisory_xact_lock(hashtext('payables.number:' || entity_id || ':' || prefix || ':' || yyyy))`, backed by
`UNIQUE (tenant_id, entity_id, number)`; they never change (MZ008) [D16].

**`payables.bill`** (fenced). One row per supplier invoice, credit note, debit note or expense claim.

| Column | Type | Rule |
|---|---|---|
| `id` | `uuid` pk | |
| `number` | `text not null` | BILL / CN / DN / CLM prefix by kind |
| `kind` | `text not null` | INVOICE, CREDIT_NOTE, DEBIT_NOTE, EXPENSE_CLAIM |
| `state` | `text not null` | DRAFT, SUBMITTED, MANAGER_APPROVED, RETURNED_FOR_INFO, REJECTED, APPROVED, SCHEDULED, PARTIALLY_PAID, PAID, VOIDED |
| `party_id` | `uuid null` FK `party` | null only while DRAFT or VOIDED (an ETA document whose issuer is unknown): `bill_party_check` |
| `party_kind` | `text null` | SUPPLIER or EMPLOYEE; EXPENSE_CLAIM requires EMPLOYEE (`bill_claim_party_check`) |
| `vendor_invoice_number`, `vendor_invoice_number_norm` | `text null` | norm = upper case, spaces, `-`, `/`, `_` removed, leading zeros of each digit run removed |
| `issuer_tax_id`, `issuer_name` | `text null` | from the e-document |
| `bill_date`, `received_on`, `due_date` | `date not null` | `due_date >= bill_date` |
| `currency` | `char(3) not null` | the party's currency; ledger converts at the bill date (R1 model) |
| `category` | `text not null` | PACKAGING, INVENTORY, MARKETING, PRINTING, TRAVEL, MEALS, OFFICE, SOFTWARE, PROFESSIONAL_SERVICES, RENT, UTILITIES, OTHER |
| `description` | `text not null default ''` | |
| `net_minor`, `vat_minor`, `rc_vat_minor`, `total_minor` | `bigint not null default 0`, all `>= 0` | `total_minor = net_minor + vat_minor` (CHECK `bill_totals_check`); header equals the sum of lines from SUBMITTED on (MZ011) |
| `allocated_minor`, `cleared_minor`, `settled_externally_minor` | `bigint not null default 0` | maintained by triggers (below); `allocated_minor + settled_externally_minor <= total_minor` (MZ009) |
| `wht_tax_code` | `text null` | copied from the vendor at submit |
| `early_discount_minor`, `early_discount_until` | `bigint not null default 0`, `date null` | from vendor terms (for example 2% within 10 days) |
| `source` | `text not null` | CHECK = the full list MANUAL, ETA, UBL, PORTAL, PAYROLL (r2-integration 4.5 G1); R2a writes MANUAL, ETA (sync drafts) and PORTAL (supplier uploads and employee claims); UBL is R2c's upload, PAYROLL is reserved |
| `e_invoice_document_id` | `uuid null` | `tax.e_invoice_document.id` (no cross-schema FK) |
| `evidence_status` | `text not null` | VALID, INVALID, CANCELLED, MISSING, NOT_REQUIRED |
| `advance_payment_id` | `uuid null` FK `payment` | an expense claim against an advance |
| `related_bill_id` | `uuid null` FK `bill` | a credit or debit note's original invoice |
| `on_hold`, `hold_reason` | `boolean not null default false`, `text null` | a held bill is never proposed |
| `consignment_ref` | `text null` | R2c landed cost (copied by `payables.create-draft-bill` from a UBL document's `consignmentRef`, G1/G2); shown on the bill form for KSA entities |
| `duplicate_suspects` | `jsonb not null default '[]'` | `[{billId, number, reason: SAME_NUMBER_OTHER_KIND, SAME_AMOUNT_NEAR_DATE or SAME_RECEIPT_IMAGE}]`, recomputed at submit and on staff reads |
| `policy_flags` | `jsonb not null default '[]'` | `[{code, lineNo, detail}]` (claims) |
| `created_by` | `uuid not null` FK `app_user` | the system user for ETA drafts |
| `submitted_by`, `submitted_at` | `uuid null`, `timestamptz null` | the maker of the approval request |
| `approval_request_id` | `uuid null` | no FK: SPEC 1.2 allows cross-schema FKs only to `tenant`, `legal_entity`, `party`, `app_user`, `document` |
| `approved_on`, `final_approver_id` | `date null`, `uuid null` | |
| `return_note`, `rejection_reason` | `text null` | |
| `voided_on`, `voided_by`, `void_reason` | `date null`, `uuid null`, `text null` | |
| `scheduled_run_id` | `uuid null` FK `payment_run` | |
| `paid_on` | `date null` | |
| `version`, `created_at` | `int not null default 0`, `timestamptz not null default now()` | |

Indexes and keys: `bill_vendor_number_unique UNIQUE (tenant_id, entity_id, party_id, kind, vendor_invoice_number_norm)
WHERE state <> 'VOIDED' AND vendor_invoice_number_norm IS NOT NULL`; `(tenant_id, entity_id, state, due_date)`;
`(tenant_id, party_id, state)`; `UNIQUE (tenant_id, e_invoice_document_id) WHERE e_invoice_document_id IS NOT NULL`.

**`payables.bill_line`** (fenced).

| Column | Type | Rule |
|---|---|---|
| `id` | `uuid` pk | |
| `bill_id` | `uuid not null` FK `bill` | `UNIQUE (bill_id, line_no)` |
| `party_id` | `uuid null` | equal to the bill's (trigger `bill_line_party_sync`) |
| `line_no` | `int not null` | from 1 |
| `description`, `item_code` | `text not null`, `text null` | |
| `quantity` | `numeric(18,3) not null default 1` | `> 0` |
| `unit_price_minor` | `bigint null` | |
| `net_minor` | `bigint not null` | `>= 0` |
| `tax_code` | `text not null` | a `tax.tax_code.code` (EG-VAT-14, EG-VAT-10-PRO, EG-EXEMPT, EG-RC-14, EG-OUT-OF-SCOPE) |
| `vat_rate_bp`, `vat_minor`, `rc_vat_minor` | `int not null`, `bigint not null`, `bigint not null default 0` | `vat_minor = HALF_UP(net_minor * vat_rate_bp / 10000)` unless the document states another rounding (ETA lines carry their own amounts; a difference of more than 1 minor unit per line is a 422) |
| `vat_treatment` | `text not null` | RECOVERABLE, PENDING_EVIDENCE, NON_RECOVERABLE, REVERSE_CHARGE, NONE; `bill_line_rc_check`: REVERSE_CHARGE has `vat_minor = 0`, others have `rc_vat_minor = 0` |
| `account_id`, `account_code` | `uuid null`, `text null` | a postable ledger account; required from SUBMITTED |
| `cost_center` | `text null` | from `legal_entity.settings.dimensions.costCenters` |
| `suggested_account_id`, `suggestion_source` | `uuid null`, `text null` | REMEMBERED, VENDOR_DEFAULT, CATEGORY_DEFAULT |
| `expense_category` | `text null` | claims: TRAVEL, MEALS, MARKETING, OFFICE, PACKAGING, OTHER |
| `receipt_document_id` | `uuid null` FK `document` | claims; RECEIPT documents |
| `sku`, `cost_component` | `text null`, `text null` | R2c landed cost: catalog SKU and GOODS, FREIGHT, CUSTOMS, CLEARANCE, OTHER; `payables.create-draft-bill` copies them (and `taxCode`) from UBL lines (G1); from ETA it fills `sku` when the `itemCode` is a catalog SKU, else null |

**`payables.payment_run`** (DENY: never portal-readable).

| Column | Type | Rule |
|---|---|---|
| `id`, `number` | `uuid` pk, `text not null` | RUN prefix |
| `state` | `text not null` | DRAFT, PROPOSED, APPROVED, FILE_GENERATED, RELEASED, CONFIRMED, PARTIALLY_FAILED, CANCELLED |
| `money_account_id` | `uuid not null` | `banking.money_account.id`, kind BANK |
| `currency` | `char(3) not null` | the money account's |
| `proposed_on`, `value_date` | `date not null` | `value_date >= proposed_on` |
| `horizon_business_days`, `horizon_date` | `int not null` (0..30), `date not null` | |
| `floor_minor`, `projected_balance_minor` | `bigint not null` | at proposal (section 5.3 of the proposal rules) |
| `total_minor`, `transfer_total_minor`, `cheque_total_minor`, `payment_count` | `bigint`/`int not null default 0` | `total = transfer + cheque` |
| `proposal` | `jsonb not null default '{}'` | `{included: [paymentId], skipped: [{partyId, reason, billIds, amountMinor}], deferredByFloor: [...], nothingToPay: [...]}`; reasons `PENDING_BANK_CHANGE`, `NO_ACTIVE_BANK_ACCOUNT`, `ON_HOLD`, `FLOOR`, `NET_NOT_POSITIVE` |
| `prepared_by` | `uuid not null` FK `app_user` | |
| `submitted_at`, `approval_request_id`, `approved_at` | | |
| `files` | `jsonb not null default '[]'` | `[{version, format: PAIN_001, BANK_CSV or CHEQUE_LIST, documentId, sha256Hex, generatedBy, generatedAt, voidedBy, voidedAt}]` |
| `file_version` | `int not null default 0` | |
| `released_by`, `released_at`, `released_on`, `released_file_sha256` | `uuid null`, `timestamptz null`, `date null`, `text null` | |
| `confirmed_on`, `cancelled_by`, `cancel_reason` | | |
| `version`, `created_at` | | |

`payment_run_releaser_check CHECK (released_by is null or released_by <> prepared_by)` (mapped to MZ004 rule
`releaser_prepared_run`); trigger `payment_run_release_guard` (BEFORE UPDATE OF `released_by`) raises MZ004 rule
`releaser_approved_run` when `released_by` decided any level of `approval_request_id` (reads `public.v_approval_decision`, a security-invoker view `V160` adds with `request_id, level, decided_by,
decision, decided_at`; modules never read a platform base table).

**`payables.payment`** (fenced). Every outgoing payment: run payments, advances, prepayments, refunds, tax payments.

| Column | Type | Rule |
|---|---|---|
| `id`, `number` | `uuid` pk, `text not null` | ADV prefix for advances, PAY for the rest |
| `kind` | `text not null` | BILL, ADVANCE, PREPAYMENT, REFUND, TAX |
| `method` | `text not null` | TRANSFER, CHEQUE, CASH |
| `state` | `text not null` | REQUESTED, APPROVED, SCHEDULED, SENT, PRESENTED, CLEARED, FAILED, BOUNCED, CANCELLED |
| `party_id` | `uuid null` FK `party` | the payee; null only for REFUND (`payment_party_check`) |
| `refund_id` | `uuid null` | `commerce.customer_refund.id`; `(kind = 'REFUND') = (refund_id is not null)` |
| `run_id` | `uuid null` FK `payment_run` | |
| `money_account_id` | `uuid null` | required from SCHEDULED (TRANSFER, CHEQUE) or SENT (CASH: a CASH_BOX account) |
| `party_bank_account_id` | `uuid null` (no FK, as above) | required for TRANSFER to a party from SCHEDULED; must be ACTIVE in `public.v_party_bank_account` when the payment becomes SENT (trigger `payment_bank_account_guard`, MZ012) |
| `currency` | `char(3) not null` | the currency of the items paid [D18] |
| `gross_minor`, `discount_minor`, `wht_minor`, `amount_minor` | `bigint not null` | `amount = gross - discount - wht`, `amount > 0`, all others `>= 0` (`payment_amount_check`) |
| `purpose`, `needed_by` | `text null`, `date null` | required for ADVANCE and PREPAYMENT |
| `cheque_number`, `cheque_date` | `text null`, `date null` | required for CHEQUE from SENT; `UNIQUE (tenant_id, money_account_id, cheque_number)` |
| `end_to_end_id` | `text null` | the payment number, for TRANSFER |
| `requested_by` | `uuid not null` FK `app_user` | the maker |
| `approval_request_id`, `approved_on` | | payments outside bills |
| `released_on`, `sent_at`, `presented_on`, `cleared_on`, `failed_on`, `failure_reason` | | business dates; `sent_at` wall clock |
| `match_group_id` | `uuid null` | `banking.match_group.id` that cleared it |
| `allocations` | `jsonb not null default '[]'` | what the payment settles [D15]: `[{billId, openItemKey, accountKey, amountMinor, discountMinor, whtMinor, whtBaseMinor, whtTaxCode}]` (below) |
| `advance_settled_minor`, `advance_returned_minor` | `bigint not null default 0` | ADVANCE only; `settled + returned <= amount` |
| `version`, `created_at` | | |

`payment_one_open_advance UNIQUE (tenant_id, entity_id, party_id, lower(purpose)) WHERE kind = 'ADVANCE' AND state NOT
IN ('CANCELLED', 'FAILED', 'BOUNCED') AND advance_settled_minor + advance_returned_minor < amount_minor` (PRODUCT: one
open advance per purpose).

**`payables.payment.allocations`** [D15] (a typed JSON column, not a table: PRODUCT 10.2's reuse rule, r2-integration
3.2). One element per open item the payment settles:

| Member | Type | Rule |
|---|---|---|
| `billId` | uuid or null | null for ADVANCE, PREPAYMENT, REFUND and TAX self-allocations |
| `openItemKey` | string | `BILL:{billId}`, `EMP:{billId}`, `ADV:{paymentId}`, `SUPADV:{paymentId}`, `REFUND:{orderId}`, `PAYROLL:{yyyy-mm}`, `SI:{yyyy-mm}`, `SALTAX:{yyyy-mm}`, and R2b's `TAX:...`/`WHT:...` keys; unique within the array |
| `accountKey` | string | system key of the account (section 4.1) |
| `amountMinor` | integer | in the payment's currency; signed: positive pays a liability, negative nets a credit note or a supplier advance; `<> 0` |
| `discountMinor`, `whtMinor`, `whtBaseMinor`, `whtTaxCode` | integer, integer, integer, string or null | per bill; WHT only on positive allocations |

Trigger `payment_allocations_check` (BEFORE INSERT OR UPDATE OF `allocations`, `state` on `payment`) validates the
shape (members and types; MZ011 `document_totals_mismatch` otherwise), that `sum(amountMinor) = gross_minor`,
`sum(discountMinor) = discount_minor` and `sum(whtMinor) = wht_minor`, locks the named bills `FOR UPDATE` in id order,
and recomputes for each of them `allocated_minor` = sum of `abs(amountMinor)` (gross of the discount, ADR-018) over payments in
SCHEDULED, SENT, PRESENTED, CLEARED and `cleared_minor` over CLEARED payments; it raises MZ009
`allocation_exceeds_open_amount` when `allocated_minor + settled_externally_minor > total_minor`. A GIN index on
`allocations jsonb_path_ops` serves the bill lookups. `payables.v_payment_allocation` (section 3) exposes the array as
rows through `jsonb_to_recordset`, with the columns the separate table would have had.

**Guards (V101).** `bill_state_guard`, `payment_state_guard`, `payment_run_state_guard` (BEFORE UPDATE OF `state`)
allow exactly the transitions of section 7 and raise MZ010 otherwise. `bill_immutable_guard`: from SUBMITTED on, lines
and money columns change only through the voiding path (MZ008); `bill_totals_guard` (constraint trigger, DEFERRABLE
INITIALLY DEFERRED) raises MZ011 when a SUBMITTED or later bill's header differs from the sum of its lines. Clone steps
(V103, r2-integration 2.3): `10000` bill (with `scheduled_run_id` and `advance_payment_id` nulled), `10010` bill_line,
`10020` payment_run, `10030` payment (ids inside `allocations` remapped with `remap_id`; the same function then
restores the bills' back-links `scheduled_run_id` and `advance_payment_id`); the clone functions disable nothing and
insert in that order.

### 2.5 Tax (`tax`, `V120`-`V121`)

**`tax.e_invoice_document`** is R2a's table (PRODUCT 10.2), created **complete** by `V120` with one column list for
R2a, R2b and R2c (r2-integration 4.1): the base columns below plus the R2c columns at the end of the table. R2b's
`V125` and R2c's `V128` keep their `create table if not exists` fallbacks, which are no-ops in the merged build and
never register a second clone step (M5); R2b adds no column, R2c adds only indexes (`e_invoice_document_ksa_number_key`
and its evidence indexes). One name per concept (mapping in [D24]). RLS: `platform_enable_rls`,
`platform_enable_entity_rls`; DENY for portal. Clone step `12000 clone_tax_e_invoice_document` (one function that
copies every column of the list).

| Column | Type | Rule |
|---|---|---|
| `id` | `uuid` pk | |
| `tenant_id`, `entity_id` | `uuid not null` | FKs `tenant` (cascade), `legal_entity` |
| `direction` | `text not null` | RECEIVED, SENT (ETA's words); R2a writes RECEIVED |
| `country_pack` | `text not null default 'EG'` | EG, KSA |
| `source` | `text not null` | ETA_SYNC, RECEIPT_CSV, UPLOAD (CHECK, full list); R2a writes ETA_SYNC |
| `external_uuid` | `text null` | the authority's document UUID (ETA `uuid`); null only for KSA QR-only rows |
| `submission_uuid`, `long_id` | `text null` | ETA `submissionUUID`, `longId` |
| `internal_id` | `text null` | the issuer's document number (ETA `internalID`) |
| `document_type` | `text not null` | INVOICE, CREDIT_NOTE, DEBIT_NOTE, RECEIPT, RETURN_RECEIPT (ETA `I`, `C`, `D`) |
| `type_version` | `text null` | ETA `1.0` |
| `status` | `text null` | VALID, INVALID, CANCELLED, REJECTED; `e_invoice_document_status_check`: not null when `source = 'ETA_SYNC'`. A document still `Submitted` at the authority is not stored yet (the next sync's overlap reads it again) |
| `issuer_tax_id`, `issuer_name` | `text not null` | |
| `receiver_tax_id`, `receiver_name` | `text null` | |
| `counterparty_party_id` | `uuid null` FK `party` | RECEIVED: the SUPPLIER party whose `tax_id` = `issuer_tax_id` |
| `issued_on` | `date not null` | ETA `dateTimeIssued` in Africa/Cairo |
| `received_at` | `timestamptz null` | ETA `dateTimeReceived` |
| `currency` | `char(3) not null` | |
| `net_minor`, `vat_minor`, `total_minor` | `bigint not null` | `e_invoice_document_totals_check (net_minor + vat_minor = total_minor)`; VAT = the T1 tax total |
| `lines` | `jsonb not null default '[]'` | `[{lineNo, description, itemCode, unitType, quantity, unitPriceMinor, discountMinor, netMinor, vatRateBp, vatMinor, taxCode}]` (a superset of r2b's `{description, netMinor, vatMinor, taxCode}`) |
| `payload` | `jsonb not null default '{}'` | RECEIVED: the canonical `tax.ReceivedDocument` record (r2c section 3.4); R2a's ETA parser produces it |
| `referenced_uuids` | `jsonb not null default '[]'` | UUIDs a credit or debit note corrects (ETA `references`) |
| `order_reference`, `order_reference_normalized`, `import_statement_id` | `text null`, `text null`, `uuid null` | R2b (SENT documents); R2a leaves them null |
| `raw_document_id` | `uuid null` FK `document` | the full JSON as an UPLOAD document (`subject_key = eta:{uuid}`) |
| `bill_id` | `uuid null` | the payables bill drafted from it; set only through `ReceivedDocuments.linkBill` (no cross-schema FK) |
| `status_checked_at` | `timestamptz null` | last time a sync saw the document |
| `created_by` | `uuid null` FK `app_user` | the system user for syncs |
| `version`, `created_at` | `int not null default 0`, `timestamptz not null default now()` | |
| `source_format` | `text not null default 'ETA_JSON'` | R2c: ETA_JSON, UBL_2_1, QR_TLV, RECEIPT_CSV |
| `type_code`, `invoice_subtype` | `text null` | R2c: UBL `InvoiceTypeCode` and its `name` |
| `consignment_ref` | `text null` | R2c: `^CN-[A-Z]{2}-\d{4}-\d{3}$` |
| `qr_text`, `qr_fields` | `text null`, `jsonb null` | R2c: Base64 TLV and its decoded tags |
| `checks` | `jsonb not null default '[]'` | R2c: `[{code, outcome, expected, actual}]` |
| `evidence_status` | `text null` | R2c: VALID, VALID_WITH_WARNINGS, MISMATCH, INVALID; null for EG rows |
| `sha256_hex` | `text null` | R2c: dedupe per entity |

Keys: `e_invoice_document_uuid_key UNIQUE (tenant_id, entity_id, direction, external_uuid)` (a re-sync is a no-op);
indexes `(tenant_id, entity_id, issued_on)` and `(tenant_id, entity_id, counterparty_party_id, internal_id)`. Trigger
`e_invoice_document_immutable` (BEFORE UPDATE OR DELETE) raises MZ008 when a base column other than `status`,
`status_checked_at`, `counterparty_party_id` (null to a value only), `bill_id` and `version` changes, or on DELETE;
it checks base columns only (not the R2c columns). Both unique keys map to 409 `duplicate_document` (section 2.10).

`V121`: `tax_code.kind` CHECK adds `WITHHOLDING` (union list); rows `EG-OUT-OF-SCOPE` (EXEMPT, 0 bp: a receipt without
a tax invoice, nothing reclaimable), `EG-WHT-1` (WITHHOLDING, 100 bp, "Supplies and contracting"), `EG-WHT-3` (300 bp,
"Services"), `EG-WHT-5` (500 bp, "Commissions and professional fees"), each with `source` "Income tax law, withholding
under the advance payment system [T17]" and the note "verify per client", inserted `on conflict do nothing` (R2b's WHT boxes W1-W3 read
these three codes [N5]). The threshold below which nothing is withheld is entity data:
`legal_entity.settings.payables.whtMinBaseMinor` (seed 30000 = EGP 300.00, "verify per client") [D19].
`platform_enable_portal_reference('tax.tax_code')`.
### 2.6 Commerce (`commerce.customer_refund`, `V39_3`)

| Column | Type | Rule |
|---|---|---|
| `id`, `number` | `uuid` pk, `text not null` | `RFD-{entityCode}-{yyyy}-{seq:6}` |
| `tenant_id`, `entity_id` | | RLS tenant + entity; DENY for portal |
| `order_id` | `uuid not null` FK `commerce.sales_order` | |
| `shipment_id` | `uuid not null` FK `commerce.shipment` | the delivered FORWARD shipment |
| `source` | `text not null` | STORE_WEBHOOK, FINANCE |
| `connector_id`, `external_refund_id` | `uuid null`, `text null` | `customer_refund_external_key UNIQUE (tenant_id, connector_id, external_refund_id)` |
| `reason` | `text not null` | RETURNED_GOODS, DAMAGED, WRONG_ITEM, GOODWILL |
| `method` | `text null` | CHECK `TRANSFER, STORE_CREDIT, ORIGINAL_PAYMENT` (full list, r2-integration 4.5 G4); required to submit; COURIER_CASH is refused (`use_return_pickup`) [D22]; ORIGINAL_PAYMENT (a prepaid order refunded through its gateway) makes no payment |
| `gateway_provider_code`, `gateway_refund_ref` | `text null`, `text null` | required for ORIGINAL_PAYMENT (`customer_refund_gateway_check`): the gateway provider's code and its refund transaction reference |
| `state` | `text not null` | REQUESTED, APPROVED, PAID, STORE_CREDIT, CANCELLED |
| `requested_on`, `returned_on` | `date not null`, `date null` | `returned_on` required when a line restocks |
| `outside_return_window` | `boolean not null` | `returned_on - delivered_on > legal_entity.settings.commerce.returnWindowDays` (EG 14, "verify"); a flag for the approver, not a block |
| `lines` | `jsonb not null` | `[{orderLineId, sku, qty, grossMinor, netMinor, vatMinor, taxCode, restock, costMinor}]` (`costMinor` = delivery-date cost x qty) |
| `shipping_refund_gross_minor`, `shipping_refund_net_minor`, `shipping_refund_vat_minor` | `bigint not null default 0` | |
| `total_minor`, `currency` | `bigint not null`, `char(3)` | `total = sum(lines.grossMinor) + shipping_refund_gross_minor`, `> 0` |
| `payee_kind` | `text null` | BANK_ACCOUNT, WALLET |
| `payee_name_ciphertext`, `payee_account_ciphertext`, `payee_key_id`, `payee_hmac`, `payee_last4`, `payee_bank_name`, `payee_bic` | | AES-GCM envelope and blind index; required for TRANSFER |
| `requested_by`, `submitted_by`, `approval_request_id`, `approved_on` | | `requested_by` is the system user for webhook refunds |
| `payment_id`, `payment_state`, `paid_on` | `uuid null`, `text null`, `date null` | mirrored from payables by job |
| `cancel_reason`, `version`, `created_at` | | |

Trigger `customer_refund_state_guard` (section 7.5, MZ010). Clone step `3950` (before payables: payments reference
refunds). R2a adds the ORIGINAL_PAYMENT value and its rule (section 4.2) but seeds no such case.

### 2.7 Banking (`V69_3`)

| Table | Change |
|---|---|
| `banking.money_account` | `kind` already allows BANK, CASH_BOX, WALLET, CARD (R1 `V60`). New columns: `iban text null` (the company's own account; not personal data), `bic text null`, `file_format text null` (PAIN_001 or BANK_CSV; BANK only), `payment_floor_minor bigint not null default 0`, `first_cheque_number bigint null` (BANK accounts that issue cheques), `custodian_user_id uuid null` FK `app_user` (required for CASH_BOX: `money_account_custodian_check`), `settled_by_money_account_id uuid null` FK `money_account` (CARD: the bank account that pays the card), `cash_balance_minor bigint not null default 0` with `CONSTRAINT money_account_cash_non_negative CHECK (kind <> 'CASH_BOX' or cash_balance_minor >= 0)` (set to the opening balance when a CASH_BOX account is created) |
| `banking.bank_line` | `category` CHECK = R1's list (BANK_CHARGES, OWN_TRANSFER, SYSTEM_OF_RECORD) + `CODED`, `CARD_SETTLEMENT`, `CASH_WITHDRAWAL`; new `coding jsonb null` (CODED: `{lines: [{accountKey or accountId, netMinor, vatMinor, taxCode, vatTreatment, costCenter}], partyId, note}`), `original_amount_minor bigint null`, `original_currency char(3) null` (card lines charged in a foreign currency) |
| `banking.bank_rule` | action `category` CHECK gains the same three values, with `coding jsonb` (CODED, one line, amount `"ALL"`); `money_account_id` may name a CARD account |
| (no table) | a cash count is a CASH_COUNT statement of the cash-box money account (PRODUCT 10.2; r2-integration 3.2): see below and section 2.8. View `banking.v_cash_count` (section 3) |

**Cash balance [D10].** A module never calls another module's bean (SPEC 4.1), yet a cash payout must be refused at
once when the box does not hold the money. The balance therefore lives on the cash box itself
(`money_account.cash_balance_minor`) and every module that moves cash calls the platform API
`platform.BalanceGuards.move(entityId, "CASHBOX:{code}", deltaMinor, currency, reference)` in its own transaction;
platform dispatches to banking's `BalanceGuardProvider` (section 2.2). Movers: payables (cash payouts and returned
remainders), settlement (own-rider cash handed in), banking itself (approved count variances, cash withdrawals from
the bank). The CHECK refuses the second of two payouts that together exceed the box (409 `insufficient_cash`, section
2.10). The box's ledger account (EG **1140**, r2-integration 5) is a plain postable asset account;
`v_money_account.cash_balance_minor` shows the column and `CashBoxTieIT` compares it with the ledger balance once the
posting inbox is empty.

**Cash counts [A5].** The treasurer's count form (screen 30) posts R1's `POST /api/import-files` (kind CASH_COUNT,
multipart, `Idempotency-Key`) with a generated CSV `money_account,counted_at,denomination_minor,quantity`, read by the
built-in ACTIVE template `CASH_COUNT_CSV` (installed per entity by intake; oracle `COMPUTED`). Intake numbers the
statement (`statement_ref` = `CNT-{entityCode}-{yyyy}-{seq:6}`, D16 scheme), keeps the denominations as lines and the
counted total in `computed_totals.countedMinor`, publishes it and routes it to `banking.process-statement`. Banking
locks the cash-box row (`FOR UPDATE`), reads `book` = `cash_balance_minor`, computes `variance = counted - book`, and
either records nothing more (BALANCED) or opens a CASH_VARIANCE approval with `subject_id` = the statement id, amount =
`abs(variance)` and payload `{moneyAccountId, statementRef, countedMinor, bookMinor, varianceMinor}`. Book and variance
of a variance count therefore live in the approval's payload; a balanced count has book = counted and variance 0;
audit `cash.counted` carries all three either way. Denominations: EGP 20000, 10000, 5000, 2000, 1000, 500, 100, 50, 25
minor units (422 `invalid_denomination` from the template's row check).

Bank-line candidates (R1: `REMIT:` and `PROVIDER_AP:` open items) add the open items of `PAYMENTS_IN_TRANSIT`
(`PAY:`), `PAYROLL_PAYABLE` (`PAYROLL:`), `SOCIAL_INSURANCE_PAYABLE` (`SI:`), `SALARY_TAX_PAYABLE` (`SALTAX:`),
`ACCOUNTS_PAYABLE` (`BILL:`), `EMPLOYEE_PAYABLES` (`EMP:`) and `EMPLOYEE_ADVANCES` (`ADV:`); for a CARD account also
`ACCOUNTS_PAYABLE` items in any currency. Banking finds them through `ledger.v_open_item` only: it never reads a
payables view, so the dependency stays payables -> banking (section 13.4).

### 2.8 Intake (`V49_3`), settlement (`V59_3`)

- Intake's statement kinds already include CASH_COUNT, CARD, PAYROLL and BALANCE_REPORT (R1 `V40` holds PRODUCT's full
  15-kind list); `V49_3` adds the oracle method `COMPUTED` (internal statements whose declared total is the sum of their
  lines). Canonical line records (payload JSON of `statement_line`): `CardLine(txnDate, postingDate, merchant,
  reference, amountMinor signed, originalAmountMinor, originalCurrency)`, `PayrollLine(costCenter, headcount,
  grossMinor, employeeSiMinor, employerSiMinor, salaryTaxMinor, netMinor)`, `BalanceReportLine(awb, orderNumber,
  status, amountMinor)`, `CashCountLine(denominationMinor, quantity, amountMinor)`. Own-rider manifests are REMITTANCE
  statements of an OWN_RIDERS provider and use the existing remittance line. Built-in templates (installed by intake
  for every entity, ACTIVE): `CASH_COUNT_CSV`; the seed adds the file-specific ones of section 9.2.
- On publish intake routes: CARD and CASH_COUNT to `banking.process-statement`; PAYROLL to `payables.process-payroll`;
  BALANCE_REPORT to nothing (reporting reads it; the statement stays PUBLISHED); REMITTANCE of any provider kind to
  `settlement.process-statement` (unchanged).
- No internal-statement job: R2a needs none now that a count is an uploaded statement (r2-integration 9 still lists
  `intake.record-internal-statement`; no R2 spec uses it) [A5].
- Settlement: `provider_contract.kind` CHECK = PRODUCT's full list (adds OWN_RIDERS); the terms JSON adds
  `"settleToMoneyAccountCode": "CASH-HO"` (OWN_RIDERS only, required); `settlement.v_contract_terms` adds
  `settle_to_money_account_code`. Fees of an own-riders contract are zero (empty rate card).

### 2.9 Ledger (`V19_3`) and posting rules

- `ledger.posting.party_id uuid null` (index `(tenant_id, party_id, open_item_key) where party_id is not null`): the
  posting statement fills it from the rule line's party (new AST `PartyExpr`: `payload.<member>`; null by default). If
  R1's `posting` does not carry `document_date`, `V19_3` adds it (copied from the journal) because the portal statement may
  not read `journal`.
- `ledger.open_item.functional_balance_minor bigint not null default 0`, maintained by the same statement as
  `balance_minor` (no backfill: databases are fresh [D2]). `v_open_item` adds `functional_balance_minor`; `v_posting` adds
  `party_id`.
- **Realized FX** [D18]. A rule line may declare its functional amount as `CARRYING`: the posting service locks the
  open items it settles (keys sorted, `FOR UPDATE`) and sets functional = the item's `functional_balance_minor` when the
  line clears the item's whole `balance_minor`, otherwise `HALF_EVEN(functional_balance * txn / balance)`. The rule
  then adds the trading-account legs (`CURRENCY_EXCHANGE_{itemCurrency}` and `CURRENCY_EXCHANGE_{functional}`) and one
  REALIZED_FX line (functional currency, debit for a loss, credit for a gain) for the difference between the carrying
  amount and the functional value of the money leg. PRODUCT 4.7's example is the expected output for a USD 1,000.00
  item carried at EGP 48,000.00 and settled by EGP 49,000.00.
- `ledger.fn_party_statement(p_party uuid, p_from date, p_to date, p_prefixes text[])` (SECURITY INVOKER, reads only
  `posting`, `open_item` and `account`): `returns table(entity_id uuid, row_kind text /* OPENING | MOVEMENT */,
  document_date date, posting_id uuid, open_item_key text, key_prefix text, account_code text, txn_currency char(3),
  debit_minor bigint, credit_minor bigint)`; one OPENING row per currency (sum before `p_from`) and every movement in
  `[p_from, p_to]` ordered by `document_date, posting_id`.
- Chart additions (section 4.1) go into the one EG chart resource the LED lane owns, R1's `ledger/chart-eg.json`
  (ledger.md 5.1; r2-integration 5 now uses the same name, see [A4]), written once in the contracts phase with
  every R2 row; `LedgerSetup.installEntity` installs them for every EG entity with `on conflict (tenant_id, entity_id,
  system_key) do nothing`.
- The R2a rules of section 4.2 ship as the system ruleset resource `postingrules/r2a.json`, loaded after R1's
  `postingrules/eg-system.json` in name order into the EG system ruleset (r2-integration 9; r2b 4.4), with every R1
  rule unchanged and the tax tags of section 4.3 from the start. R1 installs the system ruleset from resources, so
  `V24_3__postingrules_r2a.sql` is not created (it would exist only if R1 installed it by migration) [D3].

### 2.10 New SQLSTATEs and constraint mappings

R2a owns MZ010-MZ019 (r2-integration 2.1; R1 uses MZ001-MZ009); MZ013-MZ019 stay reserved for findings during the
build, and R2b starts at MZ020 [N2].
`SqlStateProblems` moves from `Map.of` (ten entries at most) to `Map.ofEntries`.

| SQLSTATE / constraint | HTTP | `type` | `code` | extra members |
|---|---|---|---|---|
| `MZ010` | 409 | `/problems/invalid-transition` | `invalid_transition` | `subjectType`, `from`, `to` |
| `MZ011` | 409 | `/problems/document-totals-mismatch` | `document_totals_mismatch` | `documentId` |
| `MZ012` | 409 | `/problems/bank-account-not-active` | `bank_account_not_active` | `partyId` |
| `bill_vendor_number_unique` | 409 | `/problems/duplicate-bill` | `duplicate_bill` | (the service pre-check adds `existingBillId`) |
| `party_bank_account_one_pending` | 409 | `/problems/bank-change-pending` | `bank_change_pending` | |
| `party_bank_account_one_active` | 409 | `/problems/invalid-transition` | `invalid_transition` | |
| `payment_one_open_advance` | 409 | `/problems/open-advance-exists` | `open_advance_exists` | |
| `party_bank_account_verifier_check` | 409 | `/problems/segregation-of-duties` | `segregation_of_duties` | `rule` = `bank_change_self_verification` |
| `party_bank_account_approver_check` | 409 | `/problems/segregation-of-duties` | `segregation_of_duties` | `rule` = `bank_change_self_approval` |
| `payment_run_releaser_check` | 409 | `/problems/segregation-of-duties` | `segregation_of_duties` | `rule` = `releaser_prepared_run` |
| `role_grant_delegation_check` | 422 | `/problems/invalid-delegation` | `invalid_delegation` | |
| `money_account_cash_non_negative` | 409 | `/problems/insufficient-balance` | `insufficient_cash` | `guardKey` (`CASHBOX:{code}`) |
| `e_invoice_document_uuid_key` (and R2c's `e_invoice_document_ksa_number_key`) | 409 | `/problems/duplicate-document` | `duplicate_document` | |
| `customer_refund_external_key` (`UNIQUE (tenant_id, connector_id, external_refund_id)`) | 409 | `/problems/duplicate` | `duplicate` | (a webhook replay is absorbed by the processor before this) |

Triggers also raise MZ004 (R1's `segregation_of_duties`) with `rule` = `releaser_approved_run` (payment run) and MZ009
(allocations above a bill's total). Every trigger passes its members as `detail = json_build_object(...)::text` (SPEC 3.2).

## 3. SQL contract (new and extended views and functions)

Every view is `WITH (security_invoker = true)` and carries `tenant_id` and `entity_id` (except where the base table is
tenant-wide), so RLS, the entity policy and the portal fence apply through it. Every `fn_*` is `security invoker`,
`stable`. Columns may be appended later, never renamed or dropped within a release; an R1 view that gains columns is
re-created with the new columns at the end (SqlContractTest compares the R1 prefix).

| View / function | Columns (beyond tenant/entity) | Reads |
|---|---|---|
| `payables.v_bill` | `id, number, kind, state, party_id, party_kind, supplier_party_id` (= `party_id` when `party_kind = 'SUPPLIER'`), `vendor_invoice_number, bill_date, received_on, due_date, currency, category, net_minor, vat_minor, rc_vat_minor, total_minor, allocated_minor, cleared_minor, settled_externally_minor, open_minor` (= total - cleared - settled_externally), `wht_tax_code, source, e_invoice_document_id, evidence_status, consignment_ref, advance_payment_id, related_bill_id, on_hold, approved_on, paid_on, voided_on, scheduled_run_id, open_item_key` (`BILL:{id}`, `EMP:{id}` for EXPENSE_CLAIM), `created_at` | `payables.bill` |
| `payables.v_bill_line` | `id, bill_id, line_no, description, item_code, sku, quantity, unit_price_minor, net_minor, vat_rate_bp, vat_minor, rc_vat_minor, tax_code, vat_treatment, account_id, account_code, cost_center, expense_category, cost_component, receipt_document_id, party_id` | `payables.bill_line` |
| `payables.v_payment` | `id, number, kind, method, state, party_id, refund_id, run_id, run_number, money_account_id, currency, gross_minor, discount_minor, wht_minor, amount_minor, purpose, needed_by, cheque_number, cheque_date, end_to_end_id, released_on, presented_on, cleared_on, failed_on, match_group_id, in_transit_key` (from SENT: `PAY:{runNumber}:{number}` for a transfer in a run, `PAY:{number}` for a transfer outside a run, `PAY:CHQ:{moneyAccountCode}:{chequeNumber}` for a cheque; null for cash), `advance_key` (`ADV:{id}` for ADVANCE, `SUPADV:{id}` for PREPAYMENT), `advance_open_minor` (amount - settled - returned for ADVANCE and PREPAYMENT, else 0) | `payables.payment`, `payables.payment_run` |
| `payables.v_payment_allocation` | `payment_id, bill_id, open_item_key, account_key, currency` (the payment's), `amount_minor, discount_minor, wht_minor, wht_base_minor, wht_tax_code, party_id, payment_state`: one row per element of `payment.allocations` (`jsonb_to_recordset`) | `payables.payment` |
| `payables.v_payment_run` | `id, number, state, money_account_id, currency, proposed_on, value_date, total_minor, transfer_total_minor, cheque_total_minor, payment_count, prepared_by, approved_at, released_by, released_on, confirmed_on, file_version, current_file_document_id, current_file_sha256` | `payables.payment_run` |
| `payables.v_ap_open` | `source_kind` (BILL, PAYMENT), `source_id, number, kind, party_id, currency, due_date, open_minor` (signed: credit notes and supplier advances negative), `state, on_hold` for APPROVED, SCHEDULED and PARTIALLY_PAID bills and for APPROVED or SCHEDULED payments outside bills (due = `needed_by`, else the run's value date) | `payables.bill`, `payables.payment`, `payables.payment_run` |
| `payables.v_cash_expectation` | the treasury contract of r2c section 3.1: `expectation_key, category, direction, due_date, amount_minor, currency, counterparty_party_id, reference, status`. Rows: APPROVED bills in no run (`BILL:{billId}`, SUPPLIER_BILL, or OTHER for EXPENSE_CLAIM; amount = open minus the expected withholding; APPROVED); runs APPROVED, FILE_GENERATED or RELEASED with uncleared transfers (`RUN:{runId}`, PAYMENT_RUN, value date, sum of uncleared transfers; SCHEDULED before release, ISSUED after); cheques SENT and not CLEARED (`CHEQUE:{paymentId}`, CHEQUE, cheque date, ISSUED); payroll net pay still open (`PAYROLL:{entityCode}:{yyyy-mm}`, PAYROLL, the pay date, APPROVED); payments outside runs APPROVED or SCHEDULED (`PAY:{paymentId}`, PAYROLL for TAX payments of social insurance and salary tax, OTHER otherwise; `needed_by`). All rows `direction = 'OUT'`. `reference` = the open-item key the row settles (`BILL:...`, `EMP:...`, `PAYROLL:...`, `SI:...`, `SALTAX:...`, R2b's `TAX:...`/`WHT:...` for TAX payments), so treasury keeps the payables row when `tax.v_cash_expectation` has the same key (r2-integration 4.5) | `payables.*`, `ledger.v_open_item` |
| `tax.v_e_invoice_document` | every column of section 2.5 (R2c columns included) except `payload` | `tax.e_invoice_document` |
| `public.v_approval_request`, `public.v_approval_decision` (V160) | request: `id, subject_type, subject_id, maker_id, state, current_level, required_levels, amount_minor, currency, party_id, category, payload`; decision: `request_id, level, decided_by, decision, decided_at, evidence` | `approval_request`, `approval_decision` |
| `commerce.v_customer_refund` | `id, number, order_id, order_number, shipment_id, source, state, method, reason, requested_on, returned_on, outside_return_window, total_minor, currency, payee_kind, payee_last4, payee_bank_name, payee_bic, payee_name_ciphertext, payee_account_ciphertext, payee_key_id, approved_on, payment_id, payment_state, paid_on` (ciphertext only; payables decrypts with the R1 envelope helper when it builds a file) | `commerce.customer_refund`, `commerce.sales_order` |
| `banking.v_money_account` (+) | appends `iban, bic, file_format, payment_floor_minor, first_cheque_number, custodian_user_id, settled_by_money_account_id, cash_balance_minor` (the column; null for other kinds than CASH_BOX) | `banking.money_account` |
| `banking.v_bank_line` (+) | appends `original_amount_minor, original_currency, coding` | |
| `banking.v_cash_count` | `statement_id, number` (`statement_ref`), `money_account_id, counted_at, counted_on, counted_minor, book_minor, variance_minor, state` (BALANCED when no CASH_VARIANCE request exists, else VARIANCE_PENDING, VARIANCE_APPROVED, VARIANCE_REJECTED from the request state), `approval_request_id, counted_by` (the uploader) | `intake.v_statement` (kind CASH_COUNT), `banking.money_account`, `public.v_approval_request` |
| `settlement.v_contract_terms` (+) | appends `settle_to_money_account_code` | |
| `ledger.v_posting` (+) | appends `party_id` (R2b appends its tax tags after it) | |
| `ledger.v_open_item` (+) | appends `functional_balance_minor` | |
| `ledger.fn_party_statement(p_party uuid, p_from date, p_to date, p_prefixes text[])` | `entity_id, row_kind` (OPENING, MOVEMENT), `document_date, posting_id, open_item_key, key_prefix, account_code, txn_currency, debit_minor, credit_minor`: one OPENING row per (entity, currency) with the sum before `p_from`, then every posting of the party in `[p_from, p_to]` whose key prefix is in `p_prefixes`, ordered by `document_date, posting_id`. Reads only fenced or REFERENCE tables, so a portal session gets only its own party | `ledger.posting`, `ledger.open_item`, `ledger.account` |
| `reporting.v_courier_scorecard` | `provider_party_id, provider_code, period` (yyyy-mm of delivery), `parcels_shipped, parcels_delivered, parcels_returned, rto_k, rto_n, fees_minor, fee_per_parcel_minor, lines_audited, lines_overcharged, lag_p50_bd, lag_p90_bd, lag_sample_size, claimable_minor, recovered_minor, currency` (lag = business days from delivery to the statement date of the line that settled the AWB, entity calendar; `percentile_disc`) | `commerce.v_shipment`, `settlement.v_settlement_line`, `intake.v_statement`, `disputes.v_exception` |
| `reporting.v_leakage` | `provider_party_id, provider_code, period` (yyyy-mm of the trigger date), `exception_count, exposure_minor, claimable_minor, claimed_minor, expired_minor, recovered_minor, written_off_minor, currency` | `disputes.v_exception`, `disputes.v_claim` |
| `reporting.v_courier_balance_tieout` | `statement_id, provider_party_id, provider_code, as_of_date` (the BALANCE_REPORT's period end), `reported_minor` (sum of its lines), `book_minor` (CASH_AT_COURIER items of the provider's AWBs from postings dated on or before `as_of_date`), `difference_minor, tolerance_minor` (contract), `flagged` (abs(difference) > tolerance), `awb_differences` | `intake.v_statement`, `intake.v_statement_line`, `ledger.v_posting`, `ledger.v_open_item`, `commerce.v_shipment`, `settlement.v_contract_terms` |
| `reporting.fn_courier_balance_tieout_lines(p_statement uuid)` | `awb, shipment_id, order_number, reported_minor, book_minor, difference_minor, reason` (MISSING_IN_REPORT, MISSING_IN_BOOKS, AMOUNT) | same |

Runtime SQL in Java (not migrations) follows the dependency rows of section 13.4: payables reads
`banking.v_money_account`, `banking.v_bank_line` and `intake.v_statement` (the floor), `commerce.v_customer_refund`,
`tax.v_e_invoice_document`, `ledger.v_open_item` and `ledger.v_account`; banking reads only ledger and intake views
(R1) to find payment items; reporting reads every view above.

## 4. Business events, posting rules and accounts

### 4.1 New accounts (EG chart resource)

System keys are the contract. Codes follow the one chart of r2-integration 5 (checked against R1's `SystemAccounts`
and ledger.md 5.1): the rows below are R2a's, including the five R2a posts to first (1430, 2220, 2260, 6210, 6220;
R2b only sets their `report_line`). Every R2 row is written once into the chart resource in the contracts phase by
the LED lane. Account types and normal sides follow R1 (`type`, `normal_side`, `is_control`, control key
prefixes). Header rows (no key, not postable) owned by R2a: **2400** Accruals and payroll / المستحقات والرواتب,
**6000** Operating expenses / المصروفات التشغيلية, **6200** Premises and subscriptions / الإيجارات والاشتراكات,
**6300** Staff costs / تكاليف العاملين, **6400** Selling and administrative supplies / مصروفات بيعية وإدارية, **6500**
Other operating costs / مصروفات تشغيلية أخرى, **7000** Other income / إيرادات أخرى; a postable row's parent is the
nearest header below its code.

| Code | `system_key` | Name (en / ar) | Type, side | Control (key prefix) |
|---|---|---|---|---|
| 1250 | `EMPLOYEE_ADVANCES` | Employee advances / عهد الموظفين | ASSET, D | `ADV:` |
| 1260 | `SUPPLIER_ADVANCES` | Supplier prepayments / دفعات مقدمة للموردين | ASSET, D | `SUPADV:` |
| 1430 | `INPUT_VAT_RC` | Input VAT, reverse charge / ضريبة المدخلات - التكليف العكسي | ASSET, D | no |
| 2050 | `PAYMENTS_IN_TRANSIT` | Payments in transit / مدفوعات تحت التسوية | LIABILITY, C | `PAY:` |
| 2110 | `ACCOUNTS_PAYABLE` | Suppliers / الموردون | LIABILITY, C | `BILL:` |
| 2120 | `EMPLOYEE_PAYABLES` | Employee reimbursements payable / مستحقات الموظفين | LIABILITY, C | `EMP:` |
| 2130 | `REFUNDS_PAYABLE` | Customer refunds payable / مردودات مستحقة للعملاء | LIABILITY, C | `REFUND:` |
| 2140 | `STORE_CREDIT` | Store credit issued / أرصدة دائنة للعملاء | LIABILITY, C | no |
| 2220 | `OUTPUT_VAT_RC` | Output VAT, reverse charge / ضريبة المخرجات - التكليف العكسي (2210 stays R1's `REVERSE_CHARGE_VAT`) | LIABILITY, C | no |
| 2260 | `WHT_PAYABLE` | Withholding tax payable / ضريبة الخصم والإضافة المستحقة | LIABILITY, C | no (tax-tagged) |
| 2430 | `PAYROLL_PAYABLE` | Net salaries payable / صافي الرواتب المستحقة | LIABILITY, C | `PAYROLL:` |
| 2440 | `SOCIAL_INSURANCE_PAYABLE` | Social insurance payable / التأمينات الاجتماعية المستحقة | LIABILITY, C | `SI:` |
| 2450 | `SALARY_TAX_PAYABLE` | Salary tax payable / ضريبة كسب العمل المستحقة | LIABILITY, C | `SALTAX:` |
| 6210 | `RENT_EXPENSE` | Rent / الإيجار | EXPENSE, D | no |
| 6220 | `SOFTWARE_SUBSCRIPTIONS` | Software subscriptions / اشتراكات البرمجيات | EXPENSE, D | no |
| 6310 | `SALARIES` | Salaries and wages / الرواتب والأجور | EXPENSE, D | no |
| 6320 | `EMPLOYER_SOCIAL_INSURANCE` | Employer social insurance / حصة الشركة في التأمينات | EXPENSE, D | no |
| 6410 | `PACKAGING_SUPPLIES` | Packaging materials / مواد التعبئة والتغليف | EXPENSE, D | no |
| 6420 | `MARKETING_ADS` | Advertising and promotion / الإعلان والترويج | EXPENSE, D | no |
| 6430 | `PRINTING` | Printing / الطباعة | EXPENSE, D | no |
| 6440 | `TRAVEL_LOCAL` | Local transport / الانتقالات | EXPENSE, D | no |
| 6450 | `MEALS` | Meals and hospitality / الضيافة | EXPENSE, D | no |
| 6460 | `OFFICE_SUPPLIES` | Office supplies / أدوات مكتبية | EXPENSE, D | no |
| 6470 | `PROFESSIONAL_FEES` | Professional fees / أتعاب مهنية | EXPENSE, D | no |
| 6510 | `NON_RECOVERABLE_VAT` | VAT not recoverable / ضريبة قيمة مضافة غير قابلة للخصم | EXPENSE, D | no |
| 6520 | `CASH_OVER_SHORT` | Cash over and short / عجز وزيادة الخزينة | EXPENSE, D | no |
| 7130 | `PURCHASE_DISCOUNTS` | Purchase discounts received / خصم مكتسب | INCOME, C | no |

R1 keys reused: `BANK` (pseudo key: the money account's ledger account from the payload's `ledgerAccountId`),
`INPUT_VAT`, `INPUT_VAT_PENDING` (gains the key prefix `EVID:` next to `FEEINV:`), `OUTPUT_VAT`, `SALES`,
`SALES_RETURNS`, `SHIPPING_INCOME`, `INVENTORY`, `COGS`, `CASH_AT_COURIER`, `BANK_CHARGES`, `SUSPENSE`, `REALIZED_FX`
(5920), `CURRENCY_EXCHANGE_EGP` (3951) and `CURRENCY_EXCHANGE_USD` (3952); R2c's `GATEWAY_CLEARING` (1230) for
ORIGINAL_PAYMENT refunds. Money-account ledger accounts carry no system key: the seed builder creates **`1140`** "Cash box,
head office / خزينة المركز الرئيسي" (ASSET, D) for `CASH-HO` (1130 is R2c's ALX-EGP bank account, r2-integration 5) and `2160` "Company card payable / مستحقات البطاقة
الائتمانية" (LIABILITY, C) for `CARD-EGP`. Vendor defaults point at these keys (section 9.2); the bill's account
suggestion order is REMEMBERED (the account last used for this vendor and item code or description), then
VENDOR_DEFAULT, then CATEGORY_DEFAULT (`legal_entity.settings.payables.categoryAccounts`).

### 4.2 New and extended business events (rows for SPEC 4.3)

Amounts are minor units of the event's `currency` (functional currency unless stated). "REVERSE" = the exact reversal
of the live journal of the named event key, dated the event's document date (R1 generation rules). Tax tags in
section 4.3. `[K]` = open-item key, `{party}` = the line's `party_id` (section 2.9). Keys of the form `{type}:{sourceId}`
are built by `BusinessEventDraft.of(...)`; the three keys with a second part (`BillEvidenceReceived`,
`BillEvidenceCancelled`, `AdvanceReturned`) use the canonical constructor with the explicit key. Open-item keys are built
only by `ledger.OpenItemKeys` (R2a adds the builders of 4.1's prefixes).

| Event (emitter) | Key, document date | Payload (record in the emitter's API package) | Postings |
|---|---|---|---|
| `BillApproved` (payables) | `BillApproved:{billId}`, `billDate` | `billId, number, kind (INVOICE, DEBIT_NOTE, EXPENSE_CLAIM), partyId, vendorInvoiceNumber, billDate, dueDate, currency, apAccountKey (ACCOUNTS_PAYABLE or EMPLOYEE_PAYABLES), openItemKey (BILL:{billId} or EMP:{billId}), totalMinor, payableMinor (= total - advanceSettlement.amountMinor), lines[{lineNo, accountId, netMinor, vatMinor, rcVatMinor, taxCode, vatTreatment, costCenter}], advanceSettlement {advancePaymentId, advanceKey, amountMinor} or null` | Dr each line's account `netMinor`; VAT by treatment: RECOVERABLE Dr INPUT_VAT, PENDING_EVIDENCE Dr INPUT_VAT_PENDING [`EVID:{billId}`], NON_RECOVERABLE Dr NON_RECOVERABLE_VAT, REVERSE_CHARGE Dr INPUT_VAT_RC / Cr OUTPUT_VAT_RC `rcVatMinor` (functional, at the bill-date rate), NONE nothing; Cr `apAccountKey` `payableMinor` [`openItemKey`] {party}; Cr EMPLOYEE_ADVANCES `advanceSettlement.amountMinor` [`advanceKey`] {party} |
| `CreditNoteApproved` (payables) | `CreditNoteApproved:{billId}`, `billDate` | as BillApproved with kind CREDIT_NOTE and `relatedBillId` | Dr ACCOUNTS_PAYABLE `totalMinor` [`BILL:{billId}`, a debit-side item] {party} / Cr each line's account `netMinor`; Cr INPUT_VAT or INPUT_VAT_PENDING [`EVID:{billId}`] by treatment |
| `BillVoided` (payables) | `BillVoided:{billId}`, `voidedOn` | `billId, number, reversesEventKey, voidedOn, reason` | REVERSE `reversesEventKey` (only when nothing is allocated, section 7.1) |
| `BillEvidenceReceived` (payables) | `BillEvidenceReceived:{billId}:{documentId}`, the document's `issuedOn` | `billId, documentId, externalUuid, issuedOn, lines[{taxCode, vatMinor}]` | Dr INPUT_VAT / Cr INPUT_VAT_PENDING [`EVID:{billId}`] per tax code |
| `BillEvidenceCancelled` (payables) | `BillEvidenceCancelled:{billId}:{documentId}`, the business date the sync saw CANCELLED | same | Dr INPUT_VAT_PENDING [`EVID:{billId}`] / Cr INPUT_VAT |
| `PaymentReleased` (payables) | `PaymentReleased:{paymentId}`, `releasedOn` | `paymentId, number, kind, method, partyId, runId, runNumber, currency, grossMinor, discountMinor, whtMinor, amountMinor, moneyAccountId, ledgerAccountId, inTransitKey (null for CASH), releasedOn, allocations (the payment's JSON column) [{openItemKey, accountKey, currency, amountMinor (signed: + settles a liability, - nets a debit-side item), discountMinor, whtMinor, whtBaseMinor, whtTaxCode, billId}], advanceKey (ADV:{id} or SUPADV:{id}) or null` | per allocation: Dr `accountKey` `amountMinor` [`openItemKey`] {party} (Cr when negative); Cr PURCHASE_DISCOUNTS `discountMinor`; Cr WHT_PAYABLE `whtMinor`; ADVANCE Dr EMPLOYEE_ADVANCES, PREPAYMENT Dr SUPPLIER_ADVANCES `amountMinor` [`advanceKey`] {party}; then Cr PAYMENTS_IN_TRANSIT `amountMinor` [`inTransitKey`] {party} for TRANSFER and CHEQUE, or Cr BANK (the cash box) for CASH |
| `PaymentFailed` (payables) | `PaymentFailed:{paymentId}`, `failedOn` | `paymentId, number, reason (REJECTED_BY_BANK, BOUNCED, CANCELLED_BEFORE_DEBIT), failedOn` | REVERSE `PaymentReleased:{paymentId}` |
| `AdvanceReturned` (payables) | `AdvanceReturned:{paymentId}:{voucherNumber}`, `returnedOn` | `paymentId, partyId, amountMinor, moneyAccountId, ledgerAccountId, voucherNumber, returnedOn` | Dr BANK (the cash box) / Cr EMPLOYEE_ADVANCES [`ADV:{paymentId}`] {party} |
| `PayrollImported` (payables) | `PayrollImported:{statementId}`, `periodEnd` | `statementId, periodCode, periodEnd, payDate, currency, grossMinor, employeeSiMinor, employerSiMinor, salaryTaxMinor, netMinor, costCenters[{costCenter, grossMinor, employerSiMinor}]` (validated: gross + employerSi = net + employeeSi + employerSi + salaryTax) | Dr SALARIES `grossMinor` and Dr EMPLOYER_SOCIAL_INSURANCE `employerSiMinor` (one line per cost center) / Cr PAYROLL_PAYABLE `netMinor` [`PAYROLL:{periodCode}`], Cr SOCIAL_INSURANCE_PAYABLE `employeeSi + employerSi` [`SI:{periodCode}`], Cr SALARY_TAX_PAYABLE `salaryTaxMinor` [`SALTAX:{periodCode}`] |
| `PayrollSuperseded` (payables) | `PayrollSuperseded:{statementId}`, business date | `statementId, supersededByStatementId, periodCode` | REVERSE `PayrollImported:{statementId}` (refused 409 `payroll_paid` once any of the three keys has a payment allocation) |
| `RefundApproved` (commerce) | `RefundApproved:{refundId}`, `approvedOn` | `refundId, number, orderId, orderNumber, shipmentId, method (TRANSFER, STORE_CREDIT, ORIGINAL_PAYMENT), creditAccountKey (REFUNDS_PAYABLE, STORE_CREDIT or GATEWAY_CLEARING), openItemKey (REFUND:{orderId}; PSPTX:{providerCode}:{refundTransactionRef} for ORIGINAL_PAYMENT; null for STORE_CREDIT), totalMinor, lines[{sku, qty, netMinor, vatMinor, taxCode, restock, costMinor}], shippingNetMinor, shippingVatMinor` | Dr SALES_RETURNS lines net, Dr SHIPPING_INCOME `shippingNetMinor`, Dr OUTPUT_VAT lines and shipping VAT / Cr `creditAccountKey` `totalMinor` [`openItemKey`] (REFUNDS_PAYABLE `[REFUND:{orderId}]`; GATEWAY_CLEARING `[PSPTX:...]`, the item R2c's payout statement clears, r2-integration 4.5 G4); restocked lines Dr INVENTORY / Cr COGS `costMinor` |
| `RefundCancelled` (commerce) | `RefundCancelled:{refundId}`, business date | `refundId, reversesEventKey, reason` | REVERSE `RefundApproved:{refundId}` |
| `CashCountVarianceApproved` (banking) | `CashCountVarianceApproved:{statementId}`, `countedOn` | `statementId, number (statement_ref), moneyAccountId, ledgerAccountId, countedOn, varianceMinor (signed)` | over: Dr BANK / Cr CASH_OVER_SHORT; short: Dr CASH_OVER_SHORT / Cr BANK |
| `RemittanceVerified` (settlement, extended) | unchanged | adds `settlementTarget {kind: MONEY_ACCOUNT, moneyAccountId, ledgerAccountId, receiptNumber}` or null (R1 producers send null) | OWN_RIDERS: Dr BANK (the cash box) net instead of REMITTANCE_IN_TRANSIT; everything else unchanged |
| `BankLineMatched` (banking, extended) | unchanged | allocations add `currency` (the item's) and `txnAmountMinor` (in the item's currency) for items in another currency than the line | for such an allocation: Dr the item's account `txnAmountMinor` in its currency at CARRYING functional [K], trading legs, REALIZED_FX for the difference (section 2.9); others unchanged |
| `BankLineCategorized` (banking, extended) | unchanged | categories add CODED (`coding`), CARD_SETTLEMENT (`cardMoneyAccountId`, `cardLedgerAccountId`), CASH_WITHDRAWAL (`cashMoneyAccountId`, `cashLedgerAccountId`) | CODED: Dr each coding line's account net, VAT by treatment as in BillApproved / Cr BANK (reversed for money in); CARD_SETTLEMENT: Dr the card account / Cr BANK; CASH_WITHDRAWAL: Dr the cash box account / Cr BANK |

**Realized FX, worked (PRODUCT 4.7, tour data).** The Orbit Ads bill (USD 1,000.00, 6 November, rate 48.00) posts Dr
MARKETING_ADS USD 1,000.00 (EGP 48,000.00) / Cr ACCOUNTS_PAYABLE USD 1,000.00 [`BILL:{orbitBillId}`] and the reverse
charge Dr INPUT_VAT_RC / Cr OUTPUT_VAT_RC EGP 6,720.00. The card line of 6 November (EGP -49,000.00, original USD
1,000.00) matched to it posts: Dr ACCOUNTS_PAYABLE USD 1,000.00 (functional 48,000.00, CARRYING) / Cr
CURRENCY_EXCHANGE_USD USD 1,000.00 (48,000.00); Dr CURRENCY_EXCHANGE_EGP EGP 48,000.00; Dr REALIZED_FX EGP 1,000.00 /
Cr card account 2160 EGP 49,000.00. Each currency balances, the trading accounts net to zero, and the loss is 1,000.00.

### 4.3 Tax tags (for R2b's VAT and WHT returns)

R1's postings already carry `tax_code`; R2b's `V19_5` adds `tax_role` and `tax_key` and the DSL member `tax`
`{role, key}` (r2b 4.4). All of these land in the one contracts phase, so R2a's `r2a.json` carries the tags below from
the start (r2-integration 4.4) and R2b's VAT and WHT returns read them through `ledger.v_tax_posting` [N4].

| Event | Line | `tax_code` | `tax_role` | `tax_key` |
|---|---|---|---|---|
| `BillApproved`, `CreditNoteApproved` | each expense, asset or inventory line | the line's tax code | BASE | `BILL:{billId}` |
| same | INPUT_VAT, INPUT_VAT_PENDING, NON_RECOVERABLE_VAT | the line's code | TAX | `BILL:{billId}` |
| same | INPUT_VAT_RC, OUTPUT_VAT_RC | `EG-RC-14` | TAX | `BILL:{billId}` |
| `BillEvidenceReceived`, `BillEvidenceCancelled` | INPUT_VAT | the code | TAX | `BILL:{billId}` |
| `BankLineCategorized` CODED | coding lines and their VAT lines | per line | BASE / TAX | `BANKLINE:{lineId}` |
| `PaymentReleased` | WHT_PAYABLE | `whtTaxCode` | TAX | `BILL:{billId}` (per allocation) |
| `RefundApproved` | SALES_RETURNS, SHIPPING_INCOME / OUTPUT_VAT | per line; `EG-VAT-14` | BASE / TAX | `REFUND:{orderId}` |

## 5. Jobs (rows for SPEC 4.2) and engines

### 5.1 Jobs

Every handler is idempotent (event keys, natural keys or `enqueueOnce`). The payload record lives in the API package
of the module in parentheses; the dependency direction follows it (section 13.4).

| Job type | Enqueued by | Handled by | Payload (record) |
|---|---|---|---|
| `tax.sync-eta` | `POST /api/e-invoices` `{"action": "SYNC"}` (T2); tax's `ClockAdvanceListener` and 06:00 entity-local scheduler for each entity with an ACTIVE `ETA_MOCK` connector (enqueueOnce `eta-sync:{entityId}:RECEIVED`); the seed builder | tax: one Search Documents page (`pageSize` 20) for the window, then the raw document of each new uuid, all through `EtaRateLimiter` (one request per 2 s per taxpayer id, `app.tax.eta.min-interval`, 0 in tests); upserts rows (section 2.5); re-enqueues itself with the next `continuationToken`; splits windows longer than 30 days; when a window ends, stores `connector.config.receivedSyncedThrough`. Default window: `receivedSyncedThrough - 3 days` (late validations) to `today`. For each new VALID INVOICE, CREDIT_NOTE or DEBIT_NOTE whose issuer is not a PROVIDER party (R2b: provider documents are fee invoices) it enqueues `payables.create-draft-bill`; for a status change of a document with `bill_id` it enqueues `payables.evidence-changed` | `tax.SyncEtaDocuments(entityId, direction, fromDate, toDate, continuationToken)` (the record r2b names) |
| `payables.create-draft-bill` | tax (sync; R2c's UBL upload, r2-integration 4.5 G1) | payables: accepts `sourceFormat` ETA_JSON and UBL_2_1; a bill of the same vendor with the same normalized number becomes linked (evidence VALID; `BillEvidenceReceived` when it had PENDING_EVIDENCE lines); otherwise a DRAFT bill (source ETA or UBL) with lines, tax codes and suggested accounts (section 4.1), vendor terms and due date, copying `consignmentRef` and each line's `sku`, `costComponent` and `taxCode` when the document carries them; an unknown issuer gives a DRAFT bill without party and a work item "new vendor"; then enqueues `tax.link-bill`. Idempotent on `e_invoice_document_id` | `tax.ReceivedDocumentParsed(entityId, documentId, sourceFormat, documentType, status, counterpartyPartyId, issuerTaxId, issuerName, internalId, issuedOn, currency, document)` with `document` = `tax.ReceivedDocument` |
| `tax.link-bill` | payables | tax: sets `bill_id` (only from null or to the same value) | `tax.LinkBill(entityId, documentId, billId)` |
| `payables.evidence-changed` | tax | payables: VALID -> CANCELLED or INVALID posts `BillEvidenceCancelled` and sets `evidence_status`; a later VALID document re-evidences | `tax.ReceivedDocumentStatusChanged(entityId, documentId, billId, fromStatus, toStatus, seenOn)` |
| `payables.payments-matched` | banking, after a match is APPROVED whose allocations include `PAY:`, `BILL:`, `EMP:`, `ADV:`, `SUPADV:`, `PAYROLL:`, `SI:` or `SALTAX:` items | payables: `PAY:` items -> payment CLEARED (`cleared_on` = value date, `match_group_id`); `BILL:`/`EMP:` items settled directly by a bank or card line -> `settled_externally_minor` and bill PARTIALLY_PAID or PAID; a run whose payments are all CLEARED or FAILED -> CONFIRMED or PARTIALLY_FAILED; enqueues `commerce.refund-payment-changed` for REFUND payments | `banking.ItemsMatched(entityId, matchGroupId, moneyAccountId, valueDate, items[{openItemKey, currency, amountMinor}])` |
| `payables.payments-unmatched` | banking, after `BankMatchReversed` with such items | payables: the reverse (CLEARED -> SENT; externally settled amounts removed) | `banking.ItemsUnmatched(entityId, matchGroupId, items[...])` |
| `payables.process-payroll` | intake on publish, kind PAYROLL | payables: validates the file (section 9.4), submits `PayrollImported`; creates TAX payment requests (REQUESTED, approval PAYMENT) to NOSI for `SI:{period}` and to ETA for `SALTAX:{period}`, `needed_by` = `settings.payables.payrollTaxDueDay` of the next month; a revision of the statement submits `PayrollSuperseded` first | `intake.StatementPublished` |
| `payables.request-tax-payment` | tax (R2b, at LOCK of a VAT or WHT return) | payables: a TAX payment REQUESTED to the authority for `openItemKey` (allocation account `accountSystemKey`, `needed_by` = `dueOn`), idempotent on `returnId`; R2a implements it and defines the record in tax's API package with r2b's members (r2-integration 4.5) | `tax.TaxPaymentRequest(entityId, returnId, returnKind, authorityPartyId, periodCode, openItemKey, accountSystemKey, amountMinor, currency, dueOn)` |
| `payables.send-remittance-advice` | payables, after PaymentReleased of a TRANSFER or CHEQUE to a SUPPLIER or EMPLOYEE | payables: renders the advice (payments, allocations with invoice numbers, discount and withholding lines) into a PRINT document with `party_id` (the portal's `advice.documentId`, Q4) and calls `Outbox.queueEmail` to `party.email`; the portal shows the same data | `payables.SendRemittanceAdvice(entityId, paymentId)` |
| `commerce.refund-payment-changed` | payables (REFUND payment created, SENT, CLEARED, FAILED, CANCELLED) | commerce: mirrors `payment_id`, `payment_state`; SENT -> refund PAID (`paid_on`); FAILED or CANCELLED -> refund APPROVED again with `payment_id` null (the next run proposes it) | `commerce.RefundPaymentChanged(entityId, refundId, paymentId, paymentNumber, paymentState, changedOn)` |
| `banking.process-statement` (R1) | intake, kind CARD added | banking: bank lines on the CARD account; auto-match of each card line to an open `BILL:` item of any currency whose amount in its currency equals `original_amount_minor` and whose vendor name or code is a narration token; then bank rules (CODED for small merchants) | `intake.StatementPublished` |
| `settlement.process-statement` (R1) | intake, REMITTANCE of an OWN_RIDERS provider | settlement: verifies the manifest against delivered shipments as for any courier, assigns the receipt voucher number `RCV-{entityCode}-{yyyy}-{seq:6}`, submits `RemittanceVerified` with `settlementTarget`, and calls `BalanceGuards.move(entityId, CASHBOX:{code}, +net, ...)` in the same transaction | `intake.StatementPublished` |
| `banking.process-statement` (R1) | intake, kind CASH_COUNT added | banking: the count of section 2.7 (book under the row lock, variance, CASH_VARIANCE approval when not 0); its handler `onApproved` submits `CashCountVarianceApproved` and moves the cash balance by the variance in the same transaction | `intake.StatementPublished` |
| `platform.approval-reminders` | platform `ClockAdvanceListener` and an 08:00 entity-local scheduler (enqueueOnce `approval-reminders:{tenantId}:{businessDate}`) | platform: for each PENDING request, business days waited at the current level (`platform_business_days_between`): at `remindAfterBusinessDays` a work item and an Outbox email to the eligible deciders (`reminders_sent + 1`, `last_reminded_on`); at `escalateAfterBusinessDays` the current level also accepts `escalateToPermission` (`escalated_on`; audit `approval.escalated`) | `platform.ApprovalReminderSweep(tenantId, businessDate)` |
| `platform.bank-account-cooling-off` | platform `ClockAdvanceListener` and a 06:00 scheduler | platform: COOLING_OFF accounts with `cooling_off_until <= today` -> ACTIVE, the account they replace -> RETIRED (one transaction); audit `bankaccount.activated`; a portal work item and an email to the party | `platform.CoolingOffSweep(tenantId, businessDate)` |

### 5.2 Payment-run proposal (ordered rules, not an optimizer)

`PUT /api/payment-runs/{id}` with `If-None-Match: *` and `{moneyAccountId, valueDate, horizonBusinessDays}` (default 5;
B7, section 6.5) builds the proposal in one
transaction under `pg_advisory_xact_lock(hashtext('payables.run:' || entity_id))`:

1. **Horizon.** `horizon_date` = `valueDate` + `horizonBusinessDays` business days (entity calendar). Candidates:
   APPROVED or PARTIALLY_PAID bills (INVOICE, DEBIT_NOTE, EXPENSE_CLAIM) in the money account's currency with `due_date
   <= horizon_date`, or with an early-payment discount whose `early_discount_until >= valueDate`; APPROVED payments
   outside runs with method TRANSFER or CHEQUE (TAX, PREPAYMENT, ADVANCE paid by transfer) with `needed_by <=
   horizon_date`; APPROVED customer refunds with method TRANSFER from `commerce.v_customer_refund` (a REFUND payment is
   created for each).
2. **Holds.** Skip bills with `on_hold`, parties with `settings.payables.onHold` (reason `ON_HOLD`).
3. **Bank details.** TRANSFER needs one ACTIVE `party_bank_account` in the currency; when the party has an account in
   REQUESTED, VERIFIED, APPROVED or COOLING_OFF, skip the party (`PENDING_BANK_CHANGE`, even if an older ACTIVE account
   exists: PRODUCT "skipped by the next run"); no ACTIVE account: `NO_ACTIVE_BANK_ACCOUNT`. Refund payees carry their
   own details. CHEQUE vendors need nothing.
4. **Netting.** Per party, in `(due_date, bill_date, number)` order: the open amount of each bill, minus the party's
   APPROVED credit notes and open supplier prepayments (negative allocations, oldest first) up to the bills' total. A
   party whose net is <= 0 is skipped (`NET_NOT_POSITIVE`) and its credit notes stay open.
5. **Discounts and withholding.** A bill paid on or before `early_discount_until` takes `early_discount_minor`.
   Withholding applies when the vendor has `whtTaxCode` and the item is not an EXPENSE_CLAIM: per allocation `wht =
   HALF_UP(base * rate_bp / 10000)` with `base` = the item's net times (allocated / total). A credit note netted in the
   payment carries a negative withholding on its net, so the payment withholds on the bills' net minus the credit
   notes' net (Delta in the tour: 1% of 28,400.00 - 1,900.00 = 265.00). A bill whose net is below
   `settings.payables.whtMinBaseMinor` (seed EGP 300.00, "verify per client") carries none.
6. **Method.** `settings.payables.defaultMethod`; CHEQUE takes `cheque_date` = the bill due date (`chequeDate`
   DUE_DATE, a post-dated cheque) or the value date; cheque numbers are assigned at file generation, in payment order,
   from `max(cheque_number) + 1` of the money account or its `first_cheque_number`.
7. **Priority and floor.** Payments are ordered by vendor `priority`, then the earliest due date. The available amount =
   the money account's statement balance (closing balance of its latest statement, else its opening balance) minus
   the amount of its SENT, not CLEARED transfers and of cheques SENT, not PRESENTED, minus `payment_floor_minor`. Walking
   the order, a payment that would make the cumulative total exceed the available amount is deferred (`FLOOR`); later,
   smaller payments may still fit.
8. Each included party gets one payment per method with its allocations (state SCHEDULED, `run_id` set, bills
   SCHEDULED); `proposal` stores included, skipped and deferred items with reasons. The run is DRAFT.

### 5.3 Payment files

- **pain.001.001.09** (`file_format` PAIN_001): `GrpHdr/MsgId` = `{runNumber}-v{fileVersion}`, `CreDtTm` = generation
  wall time (Africa/Cairo offset), `NbOfTxs`, `CtrlSum`, `InitgPty/Nm` = entity name; one `PmtInf` per run
  (`PmtInfId` = run number, `PmtMtd` TRF, `BtchBookg` true, `ReqdExctnDt/Dt` = value date, `Dbtr`, `DbtrAcct/Id/IBAN`
  = money account IBAN, `DbtrAgt/FinInstnId/BICFI`); one `CdtTrfTxInf` per transfer (`PmtId/EndToEndId` = payment
  number, `Amt/InstdAmt Ccy`, `CdtrAgt/BICFI`, `Cdtr/Nm`, `CdtrAcct/Id/IBAN`, `RmtInf/Ustrd` = the invoice numbers,
  140 characters). Validated against the ISO 20022 XSD shipped as `app/mizan/payables/files/pain.001.001.09.xsd`
  before it is stored [O2]; a failure is a 500 `payment_file_invalid` and an alert (it means a bug).
- **Bank CSV** (`BANK_CSV`, PCB's template): `value_date,debit_iban,beneficiary_name,beneficiary_iban_or_wallet,
  beneficiary_bank_bic,amount,currency,reference,narrative`; UTF-8 with BOM, CRLF; amounts `1234.50`.
- **Cheque list** (`CHEQUE_LIST`): CSV `cheque_number,cheque_date,payee_name,amount,currency,payment_number,
  invoices` plus a bilingual print view per cheque voucher (amount in words is out of scope).
- Files are stored as `document` rows (kind PAYMENT_FILE, `subject_type` payment_run), never changed; regeneration
  creates version n+1 and voids version n (`files[n].voidedAt`). The SHA-256 is shown before release and must be sent
  back with the release command.

## 6. REST endpoints, permissions, sessions

Endpoint ids below are the ones r2-integration 7.1 counts for R2a: platform P1-P3, portal Q1-Q5, payables B1-B13,
commerce C1-C3, banking K1-K2, tax T1-T2, reporting RP1 (29; section 6.7). Every other R2a need is met by an R1
endpoint whose request or response gains members ("changed R1 endpoints", 6.3) or by a typed member of one of the 29.
R1 conventions hold unchanged: `If-Match` on every update (428 `if_match_required`, 412 `stale_version` with
`currentVersion`), `Idempotency-Key` on every create, entity chosen by the `X-Mizan-Entity` header, `Money` serialized
as `{minor, currency}` in new DTOs (the `...Minor` names below are the JSON members of request bodies that also carry
`currency`).

### 6.1 Sessions, auth modes, step-up (platform)

- **Audiences.** A session belongs to one app: `backoffice` (R1) or `portal` (R1's `app_user.app` values; the portal
  personas become `available` in R2a). The JWT gains `aud` (`backoffice` or `portal`), `pty` (portal: the party id)
  and `sua` (epoch seconds of the last step-up, absent until one). A `portal` session may call `/api/portal/**`,
  `/api/auth/**`, `POST /api/approval-requests/{id}/decisions` (LINE_MANAGER levels of its team only, 403
  `not_line_manager` otherwise) and `GET /api/documents/{id}/content` (fenced by `document.party_id`); every other
  `/api/**` path accepts only `backoffice` sessions, and `/api/portal/**` only `portal` sessions (401
  `wrong_audience`). A portal request binds `EntityScope.runAsPortal(tenant, entityIds, partyId = pty, userId)`
  (section 2.3). Portal sessions last 8 hours with a 15-minute idle timeout; back office 12 hours with 30 minutes
  (prod mode).
- **Demo mode** (`app.auth.mode=demo`, ADR-015): persona logins as in R1; the portal personas (08, 09, 11, 12) land on
  `/portal`. **Prod mode**: no persona login; invited users sign in with email, password and TOTP (P1).
- **Passwords**: Argon2id (`m=19456` KiB, `t=2`, `p=1`, 16-byte salt, 32-byte hash) through BouncyCastle (one new
  dependency in the platform pom) [D13]; 12 to 128 characters, checked against a bundled list of the 10,000 most common
  passwords; 5 failures lock the account for 15 minutes (`account_locked`).
- **TOTP**: RFC 6238, SHA-1, 6 digits, 30-second steps, one step of drift each way, a used step is never accepted
  again (`totp_last_step`). Demo personas have fixed public secrets (`MIZANDEMO` + persona number, base32-padded),
  whose current code `GET /api/auth/me` returns as `demoAuthenticator` in demo mode only [D12].
- **Step-up** (r2-integration 6.2): `StepUp.require(within = 5 minutes)` (platform API) refuses with 403
  `step_up_required` (`/problems/step-up-required`, member `maxAgeSeconds` 300) unless `sua` is younger than 5
  minutes. Required by exactly: the payment-run transition to RELEASED (B8); the owner's decision on a BANK_ACCOUNT
  request (level 2); a decision on a ROLE_GRANT that carries a money permission; R2b's PERIOD_REOPEN decision; any
  policy whose rules JSON has `"stepUp": true` (all through R1's `POST /api/approval-requests/{id}/decisions`). Nothing
  else.
- **Command check order** for money commands: permission (403) -> state (409) and version (412) -> segregation of
  duties (409) -> delegation amount cap (403 `amount_cap_exceeded`, member `capMinor`) -> step-up (403
  `step_up_required`). A refused command changes nothing and is audited `command.refused` with the problem code.
- **Delegation**: a `role_grant` with `delegate_of_user_id` is valid only inside `[valid_from, valid_to]` (business
  dates) and applies `amount_cap_minor` to every money command it authorizes (`ValidGrant.covers(permission, entityId,
  amountMinor)`, R1); the SoD rules see the delegate as themselves (a delegate who prepared a run cannot release it).
- **Rate limits** (in-memory buckets per instance): login 5 per minute per email and IP; step-up 5 per 5 minutes per
  user; portal writes 30 per minute per user; ETA mock 1 request per 2 s per taxpayer (429 with `Retry-After`).
- **Idempotency**: every portal POST requires `Idempotency-Key` (R1 rules; scope includes the user, section 2.2);
  the same key with the same body returns the stored response (`Idempotent-Replayed: true`), with another body 422
  `idempotency_key_reused`.
- **Uploads** (r2-integration 7.1: no separate upload endpoint): files travel as multipart parts of the command that
  owns them (bill attachments in B3, receipts, invoices and bank letters in Q5, the bank letter in P3). Platform's
  `Documents.store` gains kinds RECEIPT, INVOICE, PAYMENT_FILE and `partyId`; images (JPEG, PNG) are decoded and
  re-encoded without metadata (EXIF, GPS) before storage; PDF kept as is; 10 MB per part; a portal session's documents
  carry its own party; the same bytes for the same party reuse the existing document.

### 6.2 New permissions and roles (SPEC 3.4 style; r2-integration 6.1)

`*` = approval permission (`Permission.isApproval()`). Money permissions (`Permission.isMoney()`, R1 has only
`moneyaccounts:manage`): R2a adds `payments:release`, `cash:manage`, `refunds:pay`; a role grant carrying a money or an
approval permission stays PENDING until the owner approves (R1 ROLE_GRANT rule) and that decision needs step-up.

| Permission | Module | owner | finance_manager | accountant | analyst | treasurer | auditor | admin | employee | supplier |
|---|---|---|---|---|---|---|---|---|---|---|
| `payables:read` | payables | x | x | x | x | x | x | | | |
| `tax:read` (one row shared with r2b, r2c) | tax | x | x | x | x | x | x | | | |
| `tax:prepare` (R2a: ETA sync; r2b widens it) | tax | | x | x | | | | | | |
| `vendors:manage` (supplier and employee parties, holds, back-office bank-detail requests) | platform | | x | x | | | | | | |
| `bankaccounts:verify` (the VERIFY level: record the call-back) | platform | | x | x | | | | | | |
| `bankaccounts:approve` * (also stops a pending change) | platform | x | | | | | | | | |
| `bills:manage` (create, code, submit, void, hold) | payables | | x | x | | | | | | |
| `bills:approve` * | payables | | x | | | | | | | |
| `spend:approve` * (finance level of claims and advances; fallback when a line manager is missing) | payables | | x | | | | | | | |
| `runs:prepare` (propose, adjust, submit) | payables | | x | x | | | | | | |
| `runs:approve` * (runs and payments outside runs) | payables | | x | | | | | | | |
| `payments:release` (files and release) | payables | | x | | | x | | | | |
| `payments:manage` (request advances, prepayments, tax payments; record cheque and transfer events) | payables | | x | x | | x | | | | |
| `cash:manage` (cash payouts, returned remainders, counts) | payables, banking | | | | | x | | | | |
| `cashvariance:approve` * | banking | | x | | | | | | | |
| `banklines:code` | banking | | x | x | | | | | | |
| `refunds:request` | commerce | | x | x | | | | | | |
| `refunds:approve` * | commerce | | x | | | | | | | |
| `refunds:pay` (payee details into payment files) | payables | | | | | x | | | | |
| `portal:spend` | portal | | | | | | | | x | |
| `portal:supplier` | portal | | | | | | | | | x |

New roles `employee` and `supplier` (portal only; a portal user holds no back-office permission and vice versa,
`RolesTest`). `Permission.MODULES` gains `payables` and `portal` (R2b, R2c and R3 add theirs). The admin role still
holds no approval permission.

### 6.3 Platform endpoints

| # | Method and path | Permission | Request -> response | Notes |
|---|---|---|---|---|
| P1 | `POST /api/auth/credentials` | public (LOGIN, ENROL: prod mode only, 404 in demo); signed in, both apps and modes (STEP_UP) | typed by `purpose`: `LOGIN` `{email, password}` -> `LoginChallenge {challengeId, enrollmentRequired}`, then `{challengeId, code}` -> `SessionInfo {user, app, expiresAt}` + cookie; `ENROL` `{token, password}` (invitation) -> `TotpEnrollment {challengeId, otpauthUri, secretBase32}`, then `{challengeId, code}` -> `SessionInfo`; `STEP_UP` `{code}` -> `StepUp {validUntil}` (re-issues the cookie with `sua`) | 401 `invalid_credentials` (same for an unknown email), 423 `account_locked` (`lockedUntil`), 401 `invalid_totp`, 410 `invitation_expired`; challenges single-use, 5 minutes; audit `auth.password_failed`, `auth.login`, `user.invitation_accepted`, `user.totp_enrolled`, `auth.step_up` |
| P2 | `PUT /api/parties/{id}` | `vendors:manage` | `PartyPut {kind (SUPPLIER, EMPLOYEE), code, nameEn, nameAr, taxId?, email?, phone?, managerUserId?, userId?, settings{payables}}` -> `PartyDetail` | create with `If-None-Match: *` (201, client-generated id, `Idempotency-Key`), update with `If-Match`; 409 `party_code_taken`, 409 `tax_id_taken`; `taxId` immutable once a bill exists; audit `party.created` / `party.updated` with the changed paths |
| P3 | `POST /api/parties/{id}/bank-accounts` | `vendors:manage` (PROPOSE); `bankaccounts:approve` (STOP) | multipart: part `command` typed by `op`: `PROPOSE` `{currency, bankName, bic, accountHolderName, iban}` + optional part `letter` -> 201 `BankAccountView` (REQUESTED); `STOP` `{accountId, reason}` -> `BankAccountView` (REJECTED) | PROPOSE: `Idempotency-Key`; IBAN mod-97 and country length (422 `invalid_iban`); 409 `bank_change_pending`; opens the BANK_ACCOUNT approval (level 1 VERIFY, level 2 owner; section 7.4); audit `bankaccount.requested`. STOP: `If-Match` (the account's version); REQUESTED, VERIFIED or COOLING_OFF; cancels an open BANK_ACCOUNT request; audit `bankaccount.stopped` |

`BankAccountView = {id, partyId, currency, bankName, bic, holderName, ibanLast4, state, origin, requestedAt,
verifiedBy, approvedBy, coolingOffUntil, activatedOn, retiredOn, letterDocumentId}`, never the IBAN.

Changed R1 endpoints (no new path; r2-integration 7.1 "folded"):

- `POST /api/approval-requests/{id}/decisions`: `decision` adds `RETURN`; body adds `evidence` (required on a VERIFY
  level: `{callBackNumber, calledAt, contactName?, note?}`; `callBackNumber` must equal the vendor master's
  `callbackPhone`, else 422 `callback_number_not_on_file`); enforces step-up (6.1); accepts portal sessions for
  LINE_MANAGER levels (6.1). The maker deciding stays R1's 409 (`segregation_of_duties`, rule `maker_cannot_decide`).
- `GET /api/approval-requests`: filters `subjectType` (R1), `category`, `partyId`, `escalated`; the bank-change queue
  is `?subjectType=BANK_ACCOUNT`.
- `POST /api/role-grants`: accepts `delegateOfUserId`, `validFrom`, `validTo`, `amountCapMinor`, `note`; in prod mode
  `{email, displayName, app, partyId?, role}` without `userId` invites a new user (an `app_user` with an invitation
  token mailed through Outbox, then the grant under R1's rules).
- `GET /api/auth/me`: `demoAuthenticator {persona, code, secondsRemaining}` in demo mode (absent in prod).
- `PUT /api/entities/{id}/settings` (`admin:settings`): accepts `payables`, `expensePolicy`, `commerce.returnWindowDays`,
  `taxRegistrationNumber`.
- `GET /api/parties`: filters `kind`; `include=bankAccounts` adds `BankAccountView[]` and `settings.payables`.
- `GET /api/documents/{id}/content`: serves portal sessions through the fence; PAYMENT_FILE documents need
  `payments:release` (403 otherwise; audit `document.payment_file_read`).

### 6.4 Portal endpoints (`/api/portal/**`, audience `portal`)

| # | Method and path | Permission | Request -> response | Notes |
|---|---|---|---|---|
| Q1 | `GET /api/portal/me` | `portal:spend` or `portal:supplier` | -> `PortalMe {user, party{id, kind, code, name}, team[{partyId, name}], permissions[], entityName, bankAccounts[BankAccountView], openBalance{amount, asOf}}` | `team` = direct reports (line manager); profile and bank accounts of screen 42 |
| Q2 | `GET /api/portal/spend` | `portal:spend` | -> `PortalSpend {advances[PortalAdvance], claims[PortalClaim], toApprove[PortalApprovalTask {requestId, version, subjectType, number, partyName, amount, level}]}` | own items and, for a line manager, the team's requests waiting at the LINE_MANAGER level (decided through R1's decisions endpoint) |
| Q3 | `GET /api/portal/bills` | `portal:supplier` (`view=statement`: either) | `?state&cursor` -> `CursorPage<PortalBill {id, number, vendorInvoiceNumber, billDate, dueDate, total, portalState (RECEIVED, IN_REVIEW, APPROVED, SCHEDULED, PAID, REJECTED, VOIDED), paidOn, paymentNumber}>`; `?view=statement&from&to` -> `PartyStatement {party, from, to, currency, opening, lines[{date, reference, description, debit, credit, balance}], closing}` | statement: `ledger.fn_party_statement` with prefixes BILL, EMP, ADV, SUPADV; references resolved from payables views |
| Q4 | `GET /api/portal/payments` | either | `?cursor` (`?id=` = one row) -> `CursorPage<PortalPayment {id, number, kind, method, state, amount, releasedOn, clearedOn, chequeNumber, chequeDate, advice{lines[{reference, billDate, gross, discount, wht, whtTaxCode, netPaid}], totals, documentId}}>` | `advice.documentId` is the remittance-advice document (kind PRINT, the party's), downloaded through `GET /api/documents/{id}/content` |
| Q5 | `POST /api/portal/requests` | per kind | multipart: part `request` typed by `kind`; parts named in it | `Idempotency-Key` on every kind (tour step 7 replays a claim); 201 with the created view; see below |

Q5 kinds:

| `kind` | Permission | Body -> response | Effect |
|---|---|---|---|
| `ADVANCE` | `portal:spend` | `{amountMinor, currency, purpose (5..200), neededBy}` -> `PortalAdvance {id, number, state, amount, purpose, approval{levels, current}}` | a payment ADVANCE REQUESTED with an ADVANCE approval (`partyId` = own party); 409 `open_advance_exists`; 422 `advance_limit_exceeded` (`expensePolicy.advanceMaxMinor`) |
| `CLAIM` | `portal:spend` | `{advancePaymentId?, replacesClaimId?, description, lines[{spentOn, expenseCategory, description, amountMinor, vatMinor?, receiptPart}] (1..30)}` + parts `receipt-1`... -> `PortalClaim {id, number, state, total, policyFlags[], advance{number, open}}` | creates and submits an EXPENSE_CLAIM bill (source PORTAL) in one transaction; receipts stored as RECEIPT documents of the party; policy checks (section 9.2) produce flags, never a refusal, except a missing receipt above `expensePolicy.receiptRequiredAboveMinor` (422 `receipt_required`) |
| `BILL` | `portal:supplier` | `{vendorInvoiceNumber, billDate, currency, netMinor, vatMinor, description?}` + part `invoice` -> `PortalBill` | a DRAFT bill (source PORTAL) the accountant codes; 409 `duplicate_bill` |
| `BANK_ACCOUNT` | either | P3's PROPOSE body + optional part `letter` -> `BankAccountView` | origin PORTAL; 409 `bank_change_pending`; audit `bankaccount.requested` |

### 6.5 Payables endpoints

| # | Method and path | Permission | Request -> response | Notes |
|---|---|---|---|---|
| B1 | `GET /api/bills` | `payables:read` | `?state&kind&partyId&source&dueFrom&dueTo&q&cursor` -> `CursorPage<BillSummary>` | |
| B2 | `GET /api/bills/{id}` | `payables:read` | -> `BillDetail {bill, lines[], suggestions[], evidence{documentId, externalUuid, status, issuedOn, rawDocumentId}, duplicateSuspects[], policyFlags[], approval{requestId, version, levels[], decisions[]}, allocations[], payments[], attachments[]}` | |
| B3 | `PUT /api/bills/{id}` | `bills:manage` | multipart: part `bill` = `BillPut {kind, partyId, vendorInvoiceNumber, billDate, receivedOn?, dueDate?, currency, category, description?, relatedBillId?, lines[{description, itemCode?, sku?, costComponent?, quantity, unitPriceMinor?, netMinor, taxCode, vatMinor?, vatTreatment?, accountId?, costCenter?, expenseCategory?}] (1..200)}` + optional parts `attachment-*` -> `BillDetail` | create with `If-None-Match: *` (201 DRAFT, `Idempotency-Key`), update with `If-Match` (DRAFT, RETURNED_FOR_INFO and REJECTED only; the last two go back to DRAFT); `dueDate` defaults to the vendor terms; 409 `duplicate_bill` (`existingBillId`); audit `bill.created` / `bill.updated` |
| B4 | `POST /api/bills/{id}/transitions` | `bills:manage` | `{to: SUBMITTED \| VOIDED \| ON_HOLD \| OFF_HOLD, acknowledgeDuplicates?, note?, reason?}` -> `BillDetail` | `If-Match`. SUBMITTED: 422 `coding_incomplete` (`lineNos`), 409 `duplicate_suspected` (`suspects`) unless acknowledged; opens the BILL (or EXPENSE_CLAIM) approval; MZ011; audit `bill.submitted`. VOIDED: 409 `bill_allocated`; APPROVED bills submit `BillVoided`; audit `bill.voided`. ON_HOLD / OFF_HOLD: `reason` on hold; audit `bill.hold_changed` |
| B5 | `GET /api/payment-runs` | `payables:read` | `?state&cursor` -> `CursorPage<RunSummary>` | |
| B6 | `GET /api/payment-runs/{id}` | `payables:read` | -> `RunDetail {run, payments[{payment, party, allocations[], bankAccount{bankName, ibanLast4} or cheque{number, date}}], skipped[], deferred[], files[{version, format, documentId, sha256Hex, generatedBy, generatedAt, voidedAt}], approval}` | the file bytes come from `GET /api/documents/{documentId}/content` (`payments:release`) |
| B7 | `PUT /api/payment-runs/{id}` | `runs:prepare` | create: `If-None-Match: *` + `{moneyAccountId, valueDate, horizonBusinessDays?}` -> 201 `RunDetail` (DRAFT, section 5.2); update: `If-Match` + `{excludePaymentIds[], includeBillIds[]}` -> `RunDetail` | create: `Idempotency-Key`, 422 `money_account_not_bank`, audit `run.proposed`; update: DRAFT only, re-applies rules 3-7 to the new selection, audit `run.adjusted` |
| B8 | `POST /api/payment-runs/{id}/transitions` | per target | `{to: SUBMITTED \| FILE_GENERATED \| RELEASED \| CANCELLED, note?, fileSha256?, reason?}` -> `RunDetail` | `If-Match`. SUBMITTED (`runs:prepare`): DRAFT -> PROPOSED with a PAYMENT_RUN approval (amount = total); audit `run.submitted`. FILE_GENERATED (`payments:release`): APPROVED or FILE_GENERATED -> FILE_GENERATED (version n+1); decrypts payee IBANs (audit `bankaccount.decrypted` per account; refunds need `refunds:pay`, else 403 `refunds_pay_required`); assigns cheque numbers; audit `run.file_generated {version, sha256}`. RELEASED (`payments:release`): `fileSha256` required; step-up; check order of 6.1; 409 `segregation_of_duties` (`releaser_prepared_run`, `releaser_approved_run`), 403 `amount_cap_exceeded`, 403 `step_up_required`, 409 `file_changed` (hash is not the current file's), 409 `bank_account_not_active` (MZ012: regenerate the file); payments SENT, bills stay SCHEDULED, `PaymentReleased` per payment, advice jobs; audit `run.released`. CANCELLED (`runs:prepare` from DRAFT, PROPOSED; `payments:release` from APPROVED, FILE_GENERATED): `reason`; payments back to APPROVED (refund, tax) or deleted (bill payments; bills back to APPROVED); files voided; audit `run.cancelled` |
| B9 | `GET /api/payments` | `payables:read` | `?kind&state&method&partyId&runId&cursor` -> `CursorPage<PaymentSummary>` | |
| B10 | `GET /api/payments/{id}` | `payables:read` | -> `PaymentDetail {payment, allocations[], voucher{number, printUrl}, advice, approval, events[]}` | |
| B11 | `POST /api/payments` | `payments:manage` | `PaymentRequest {kind (ADVANCE, PREPAYMENT, TAX), partyId, currency, amountMinor, purpose, neededBy, method, openItemKey?}` -> 201 `PaymentDetail` (REQUESTED) | `Idempotency-Key`; opens ADVANCE (employees) or PAYMENT approval; TAX needs an open `SI:`/`SALTAX:`/`TAX:`/`WHT:` item of at least the amount (422 `amount_exceeds_open_item`); audit `payment.requested` |
| B12 | `POST /api/payments/{id}/events` | `cash:manage` (PAID_CASH, REMAINDER_RETURNED); `payments:manage` (others) | `{type: PAID_CASH \| REMAINDER_RETURNED \| PRESENTED \| BOUNCED \| FAILED \| CANCELLED, on?, moneyAccountId?, amountMinor?, reason?}` -> `PaymentDetail` | `If-Match`. PAID_CASH: APPROVED CASH payments (advances, claims, small bills) -> CLEARED in one transaction: `BalanceGuards.move(-amount)` (409 `insufficient_cash`), `PaymentReleased`, payment voucher `CPV-{entityCode}-{yyyy}-{seq:6}`; delegation cap; audit `payment.paid_cash`. REMAINDER_RETURNED: ADVANCE with `advance_open_minor >= amountMinor` (422 `amount_exceeds_open_advance`); `move(+amount)`, `AdvanceReturned`, receipt voucher `CRV-{entityCode}-{yyyy}-{seq:6}`; audit `advance.remainder_returned`. PRESENTED, BOUNCED, FAILED, CANCELLED: section 7.2; FAILED, BOUNCED and CANCELLED (after SENT) submit `PaymentFailed`; audit `payment.<type>` |
| B13 | `GET /api/payables/reports/{report}` | `payables:read` | `ap-aging` `?asOf&partyKind` -> `ApAging {buckets (current, 1-5, 6-20, 21-40, 40+ business days), rows[], cashRequirements[{weekStart, amount}]}`; `advances-and-cash` `?asOf` -> `{advances[{party, number, purpose, amount, open, ageBusinessDays}], cashBoxes[{code, balance, ledgerBalance, lastCount}]}`; `withholding` `?from&to` -> `{rows[{party, taxId, whtTaxCode, base, wht, payments}], totals}` (from `PaymentReleased` postings on WHT_PAYABLE) | 404 for another `report` value |

Approvals of BILL, EXPENSE_CLAIM, ADVANCE, PAYMENT_RUN, PAYMENT, BANK_ACCOUNT, REFUND and CASH_VARIANCE are decided
only through R1's `POST /api/approval-requests/{id}/decisions` (back office, and portal sessions at LINE_MANAGER
levels).

### 6.6 Commerce, banking, tax and reporting endpoints

| # | Method and path | Permission | Request -> response | Notes |
|---|---|---|---|---|
| C1 | `GET /api/refunds` | `commerce:read` | `?state&cursor` -> `CursorPage<RefundSummary>`; `?id=` -> one `RefundDetail {refund, order, shipment, lines[], approval, payment}` | payee details as last 4 only |
| C2 | `PUT /api/refunds/{id}` | `refunds:request` | `{orderId, reason, method?, returnedOn?, lines[{orderLineId, qty, restock}], refundShipping, payee?{kind, name, account, bankName?, bic?}, gateway?{providerCode, refundRef}}` -> `RefundDetail` | create with `If-None-Match: *` (201 REQUESTED, `Idempotency-Key`): the order must have a delivered FORWARD shipment (422 `order_not_delivered`); 422 `use_return_pickup` for COURIER_CASH [D22]; quantities at most delivered minus refunded; audit `refund.requested`. Update with `If-Match`: REQUESTED only; payee encrypted on write |
| C3 | `POST /api/refunds/{id}/transitions` | `refunds:request` | `{to: SUBMITTED \| CANCELLED, reason?}` -> `RefundDetail` | `If-Match`. SUBMITTED: needs `method` (payee for TRANSFER, `gateway` for ORIGINAL_PAYMENT); opens the REFUND approval (amount = total); audit `refund.submitted`. CANCELLED: REQUESTED, or APPROVED without a SENT payment (`RefundCancelled`); audit `refund.cancelled` |
| K1 | `PUT /api/money-accounts/{id}` | `moneyaccounts:manage` | `{code, kind, name, currency, ledgerAccountId?, iban?, bic?, fileFormat?, paymentFloorMinor?, firstChequeNumber?, custodianUserId?, settledByMoneyAccountId?, state?}` -> `MoneyAccount` | create with `If-None-Match: *`, update or close (`state` CLOSED) with `If-Match`; audit `moneyaccount.created` / `moneyaccount.updated` |
| K2 | `POST /api/bank-lines/{id}/coding` | `banklines:code` | `{lines[{accountId, netMinor, vatMinor, taxCode, vatTreatment, costCenter?}], partyId?, note?}` -> `BankLine` | `If-Match`; UNMATCHED lines of BOOKS entities only (409 `mode_not_books`); sum of net + VAT = abs(amount) (422 `coding_not_balanced`); CATEGORIZED with CODED; `BankLineCategorized`; audit `bankline.coded` |
| T1 | `GET /api/e-invoices` | `tax:read` | `?direction&source&countryPack&status&evidenceStatus&documentType&counterpartyPartyId&issuedFrom&issuedTo&q&cursor` -> `CursorPage<EInvoiceDocument>`; `?id=` -> the full row with lines, `billId`, `rawDocumentId` (no detail endpoint) | the one list R2b and R2c read too (r2-integration 4.2) [D24] |
| T2 | `POST /api/e-invoices` | `tax:prepare` | JSON `{action: "SYNC", direction: RECEIVED, from?, to?}` -> 202 `SyncAccepted {jobId, fromDate, toDate}`; the multipart forms (UBL `file`, KSA `billId` + `qrText`) are R2c's (r2c E5) | enqueueOnce (a running sync returns its job); audit `einvoice.sync_requested` |
| RP1 | `GET /api/reports/providers` | `reports:read` | `?view=SCORECARD \| LEAKAGE \| BALANCE_TIEOUT&from&to&providerPartyId&statementId` -> `CourierScorecard {rows[]}` (ratios as `{k, n}`), `LeakageReport {rows[], totals}`, or `CourierBalanceTieout {rows[], lines[]}` (default: latest BALANCE_REPORT per provider) | print route `/print/reports/leakage` |

Changed R1 endpoints: `GET /api/money-accounts` accepts `include=counts` (the CASH_BOX accounts' rows of
`banking.v_cash_count`); `POST /api/import-files` accepts kind CASH_COUNT with the built-in template (section 2.7);
`GET /api/reports/statement-of-account` accepts SUPPLIER and EMPLOYEE parties (`payables:read`).
Mock (not counted, profile `mocks`): `POST /mock/eta/connect/token` (client credentials, fake token),
`GET /mock/eta/api/v1.0/documents/search?direction&submissionDateFrom&submissionDateTo&pageSize&continuationToken`
(400 `window_too_wide` above 30 days, 429 `Retry-After: 2` above the rate), `GET /mock/eta/api/v1.0/documents/{uuid}/raw`;
responses use the public SDK's member names (`uuid`, `submissionUUID`, `longId`, `internalId`, `typeName`,
`typeVersionName`, `issuerId`, `issuerName`, `receiverId`, `receiverName`, `dateTimeIssued`, `dateTimeReceived`,
`totalSales`, `totalDiscount`, `netAmount`, `total`, `status`, `metadata.continuationToken`), with a body label
"Mock provider".

### 6.7 Count (PRODUCT 10.3 R2 column, r2-integration 7.2)

| Module | Budget (R2) | R2a | Ids |
|---|---|---|---|
| Platform | 3 | 3 | P1-P3 |
| Commerce | 3 | 3 | C1-C3 |
| Banking | 2 | 2 | K1-K2 |
| Payables | 16 | 13 | B1-B13 |
| Tax | 8 (shared with R2b) | 2 | T1-T2 |
| Reporting | 4 (shared with R2b) | 1 | RP1 |
| Portal | 6 | 5 | Q1-Q5 |
| **R2a total** | | **29** | no budget deviation, so no SPEC 14 row |

R2a's earlier P4-P15, Q6-Q12, B14-B22, K3-K4, C4-C6, T3 and the old reporting R1-R6 are folded into these 29 or into R1 endpoints
(the lists above; r2-integration 7.1) [D25].

## 7. State machines

Every stored transition below is enforced twice: by the Java service (a `StateMachine` table per subject, unit-tested
against this section) and by the BEFORE UPDATE guard of section 2 (MZ010 otherwise). Every transition bumps `version`
and writes the audit action named. "system" = a job or handler running as the SYSTEM principal (jobs bind with
`EntityScope.runWithAll`). "decisions" = R1's `POST /api/approval-requests/{id}/decisions`.

### 7.1 Bill (`payables.bill.state`)

| From -> to | Who | Condition | Audit |
|---|---|---|---|
| (new) -> DRAFT | `bills:manage` (B3 create); supplier (Q5 BILL); system (`payables.create-draft-bill`) | | `bill.created` |
| (new) -> SUBMITTED | employee (Q5 CLAIM, claims only) | receipts present above the threshold | `bill.submitted` |
| DRAFT -> SUBMITTED | `bills:manage` (B4 `to: SUBMITTED`) | party set, every line coded, totals equal (MZ011), duplicates acknowledged | `bill.submitted` |
| SUBMITTED -> MANAGER_APPROVED | the line manager (decisions, portal session) | LINE_MANAGER level approved and more levels remain | `bill.manager_approved` |
| SUBMITTED, MANAGER_APPROVED -> APPROVED | the final decider (decisions) | last level approved; handler submits `BillApproved` or `CreditNoteApproved` | `bill.approved` |
| SUBMITTED, MANAGER_APPROVED -> RETURNED_FOR_INFO | any eligible decider, decision RETURN | note required | `bill.returned` |
| SUBMITTED, MANAGER_APPROVED -> REJECTED | any eligible decider, decision REJECT | reason required | `bill.rejected` |
| RETURNED_FOR_INFO, REJECTED -> DRAFT | `bills:manage` (B3 update) | | `bill.updated` |
| RETURNED_FOR_INFO -> VOIDED | employee (Q5 CLAIM with `replacesClaimId`) | claims: the new claim replaces it | `bill.voided` |
| APPROVED, PARTIALLY_PAID -> SCHEDULED | system (B7) | included in a DRAFT run | (`run.proposed`) |
| SCHEDULED -> APPROVED or PARTIALLY_PAID | system | excluded from a DRAFT run, run cancelled, payment FAILED, BOUNCED or CANCELLED | (`run.*`, `payment.*`) |
| APPROVED, SCHEDULED, PARTIALLY_PAID -> PARTIALLY_PAID, PAID | system (`payables.payments-matched`) | `cleared_minor + settled_externally_minor` reaches part or all of `total_minor` | `bill.paid` |
| APPROVED -> PAID | system (BillApproved handler) | a claim fully settled by its advance; a credit note fully netted by a CLEARED payment | `bill.paid` |
| PAID, PARTIALLY_PAID -> PARTIALLY_PAID, SCHEDULED, APPROVED | system (`payables.payments-unmatched`) | a match is reversed | `bill.payment_reversed` |
| DRAFT, RETURNED_FOR_INFO, REJECTED, APPROVED -> VOIDED | `bills:manage` (B4 `to: VOIDED`) | `allocated_minor = 0`; APPROVED submits `BillVoided` | `bill.voided` |

Hold (B4 `ON_HOLD` / `OFF_HOLD`) sets `on_hold` without a state change.

### 7.2 Payment (`payables.payment.state`)

| From -> to | Who | Condition | Audit |
|---|---|---|---|
| (new) -> REQUESTED | `payments:manage` (B11); employee (Q5 ADVANCE); system (payroll, R2b tax requests) | | `payment.requested` |
| (new) -> SCHEDULED | system (B7): bill and refund payments | inside a DRAFT run | (`run.proposed`) |
| REQUESTED -> APPROVED | final decider (ADVANCE or PAYMENT policy) | | `payment.approved` |
| REQUESTED -> CANCELLED | requester or `payments:manage`; a REJECT decision | | `payment.cancelled` |
| APPROVED -> SCHEDULED | system (B7) | TRANSFER or CHEQUE | (`run.proposed`) |
| SCHEDULED -> APPROVED | system | non-bill payment excluded or its run cancelled | (`run.*`) |
| SCHEDULED -> CANCELLED | system | bill payment of a cancelled run (DRAFT exclusions delete the row instead) | (`run.cancelled`) |
| APPROVED -> CLEARED | `cash:manage` (B12 `PAID_CASH`) | CASH; the cash box holds the money | `payment.paid_cash` |
| SCHEDULED -> SENT | `payments:release` (B8 `to: RELEASED`) | the run is released | (`run.released`) |
| SENT -> PRESENTED | `payments:manage` (B12 `PRESENTED`) | CHEQUE | `payment.presented` |
| SENT, PRESENTED -> CLEARED | system (`payables.payments-matched`) | the `PAY:` item is matched | `payment.cleared` |
| SENT -> FAILED | `payments:manage` (B12 `FAILED`) | TRANSFER rejected by the bank; `PaymentFailed` | `payment.failed` |
| PRESENTED -> BOUNCED | `payments:manage` (B12 `BOUNCED`) | CHEQUE; `PaymentFailed` | `payment.bounced` |
| SENT -> CANCELLED | `payments:manage` (B12 `CANCELLED`) | cheque stopped or transfer recalled before debit; `PaymentFailed` | `payment.cancelled` |
| CLEARED -> SENT | system (`payables.payments-unmatched`) | not CASH | `payment.clearing_reversed` |

Derived, not stored: an ADVANCE or PREPAYMENT with `advance_open_minor = 0` shows as SETTLED.

### 7.3 Payment run (`payables.payment_run.state`)

| From -> to | Who | Condition | Audit |
|---|---|---|---|
| (new) -> DRAFT | `runs:prepare` (B7 create) | | `run.proposed` |
| DRAFT -> DRAFT | `runs:prepare` (B7 update) | selection changed | `run.adjusted` |
| DRAFT -> PROPOSED | `runs:prepare` (B8 `to: SUBMITTED`) | at least one payment | `run.submitted` |
| PROPOSED -> APPROVED | final decider (PAYMENT_RUN policy) | | `run.approved` |
| PROPOSED -> DRAFT | a REJECT or RETURN decision | | `run.rejected` |
| APPROVED, FILE_GENERATED -> FILE_GENERATED | `payments:release` (B8 `to: FILE_GENERATED`) | new version; the previous one is voided | `run.file_generated` |
| FILE_GENERATED -> RELEASED | `payments:release` (B8 `to: RELEASED`) | step-up; releaser is neither the preparer (CHECK) nor a decider of the run (trigger); `fileSha256` = current file; every payee account still ACTIVE (MZ012) | `run.released` |
| RELEASED -> CONFIRMED | system | every payment CLEARED | `run.confirmed` |
| RELEASED -> PARTIALLY_FAILED | system | every payment CLEARED, FAILED, BOUNCED or CANCELLED, at least one not CLEARED | `run.partially_failed` |
| CONFIRMED, PARTIALLY_FAILED -> RELEASED | system | a match is reversed | `run.reopened` |
| DRAFT, PROPOSED, APPROVED, FILE_GENERATED -> CANCELLED | B8 `to: CANCELLED` | | `run.cancelled` |

### 7.4 Bank account (`public.party_bank_account.state`)

The BANK_ACCOUNT approval (policy 206) has two levels: level 1 **VERIFY** (`bankaccounts:verify`, the decision carries
the call-back evidence `{callBackNumber, calledAt}`) and level 2 owner approval (`bankaccounts:approve`, `stepUp`). It
is opened when the change is requested, in the tenant's primary entity (approval requests are per entity; bank
accounts are tenant-wide). R1's rules give the SoD for free: the maker (requester) never decides, and one decision per
person per request keeps the verifier from approving; the CHECKs of 2.2 back both (r2-integration 6.2).

| From -> to | Who | Condition | Audit |
|---|---|---|---|
| (new) -> REQUESTED | `vendors:manage` (P3 PROPOSE); the party's portal user (Q5 BANK_ACCOUNT) | no other pending request (unique index); opens the BANK_ACCOUNT approval | `bankaccount.requested` |
| (new) -> ACTIVE | seed builder (origin OPENING) | the entity's go-live is not POSTED (trigger) | `bankaccount.opening_imported` |
| REQUESTED -> VERIFIED | `bankaccounts:verify` (decision APPROVE at level 1, evidence) | `callBackNumber` = the vendor master's `callbackPhone`; verifier is not the requester | `bankaccount.verified` |
| REQUESTED -> REJECTED | `bankaccounts:verify` (decision REJECT at level 1: not confirmed) | reason required | `bankaccount.rejected` |
| VERIFIED -> APPROVED -> COOLING_OFF | owner (decision APPROVE at level 2, step-up) | approver is neither requester nor verifier; `cooling_off_until` = today + `settings.payables.bankChangeCoolingOffBusinessDays` (seed 2) business days; with 0 days APPROVED -> ACTIVE at once | `bankaccount.approved` |
| VERIFIED -> REJECTED | owner, decision REJECT | | `bankaccount.rejected` |
| REQUESTED, VERIFIED, COOLING_OFF -> REJECTED | `bankaccounts:approve` (P3 STOP) | reason required; cancels an open request | `bankaccount.stopped` |
| COOLING_OFF -> ACTIVE | system (`platform.bank-account-cooling-off`) | `cooling_off_until <= today`; the replaced account -> RETIRED in the same transaction | `bankaccount.activated`, `bankaccount.retired` |

### 7.5 Customer refund (`commerce.customer_refund.state`, PRODUCT 4.1)

| From -> to | Who | Condition | Audit |
|---|---|---|---|
| (new) -> REQUESTED | system (store `refunds/create` webhook); `refunds:request` (C2 create) | delivered order, quantities available | `refund.requested` |
| REQUESTED -> APPROVED | final decider (REFUND policy) | method TRANSFER; `RefundApproved` | `refund.approved` |
| REQUESTED -> STORE_CREDIT | final decider | method STORE_CREDIT; `RefundApproved` with `creditAccountKey` STORE_CREDIT | `refund.store_credit` |
| REQUESTED -> PAID | final decider | method ORIGINAL_PAYMENT (no payment; `paid_on` = the approval date); `RefundApproved` with `creditAccountKey` GATEWAY_CLEARING [A6] | `refund.paid` |
| APPROVED -> PAID | system (`commerce.refund-payment-changed`, payment SENT) | | `refund.paid` |
| PAID -> APPROVED | system (payment FAILED or CANCELLED) | TRANSFER only; the next run proposes it again [D23] | `refund.payment_failed` |
| REQUESTED, APPROVED -> CANCELLED | `refunds:request` (C3 `to: CANCELLED`); a REJECT decision | APPROVED: no SENT payment; `RefundCancelled` | `refund.cancelled` |

### 7.6 Cash count (derived, `banking.v_cash_count.state`) and approvals

A count is a CASH_COUNT statement (section 2.7); its state is derived, not stored, so there is no guard:

| State | When | Audit |
|---|---|---|
| BALANCED | the published count had variance 0 (no CASH_VARIANCE request) | `cash.counted` |
| VARIANCE_PENDING | variance not 0; the CASH_VARIANCE request (amount = abs(variance)) is PENDING | `cash.counted` |
| VARIANCE_APPROVED | the request is APPROVED: `CashCountVarianceApproved` posted and the cash balance moved by the variance (handler, same transaction) | `cash.variance_approved` |
| VARIANCE_REJECTED | the request is REJECTED: nothing posted; a recount is expected | `cash.variance_rejected` |

`approval_request` (platform, R1 machine extended): PENDING -> RETURNED (decision RETURN; the handler's new
`onReturned` moves the subject; final, a resubmission opens a new request). Escalation and reminders do not change the
state. A LINE_MANAGER level is never the last level (policy validation, 422 `line_manager_level_last`); its eligible
decider is exactly `line_manager_user_id` (the subject party's `manager_user_id`); when that is null or the maker,
the level is decided by `fallbackPermission`. A VERIFY level needs `evidence` in the decision (422
`evidence_required`). A null amount never auto-approves (R1 rule); every R2a policy has `autoApproveCeilingMinor` 0.

## 8. Screens and routes

New feature folders (r2-integration 6.4), registered once by the design lane WEB-D (one line each in
`web/src/app/features.ts` and `web/src/i18n/catalog.ts`): `features/payables`, `features/portal` and `features/refunds`
(lane PAY; the refund backend is COM's), `features/scorecards` (lane REP); lane PLAT extends the R1 folders `auth`,
`users`, `approvals` and `settings`, lane OPS the R1 `banking` folder, lane REP the R1 `reports` folder. New sidebar
section `payables` ("Payables", between `banking` and `disputes`). Every page follows docs/spec/design.md (kit
components, `PageHeader`, `DataTable`, `MoneyCell`, `StatusChip` with `defineStatuses`, `ProblemAlert`, `BusinessDate`,
`BidiText`, print views with `PrintLayout` and `PrintLanguageSwitch`). Test ids below are the ones the tour uses; other
ids are the lane's choice, kebab-case and prefixed with the feature.

| # | Route | Folder | Permission (nav) | Content | Tour test ids |
|---|---|---|---|---|---|
| 27 | `/app/bills` (drawer `?bill=:id`) | payables | `payables:read` | B1 list with state and evidence chips, "Sync from ETA" (T2, `tax:prepare`), new bill (B3); drawer (B2): header, lines grid with tax codes, suggested accounts (source badge), evidence panel (status, uuid, raw JSON link), duplicate suspects, policy flags, approval timeline with decide buttons (decisions endpoint), allocations and payments; for KSA entities the bill form shows `consignment_ref` and line `sku` / `cost_component` (G2) | `bills-sync`, `bill-row-<vendorInvoiceNumber>`, `bill-state`, `bill-evidence-status`, `bill-line-account-<lineNo>`, `bill-submit`, `bill-approve`, `bill-decision-problem` |
| 28 | `/app/payment-runs`, `/app/payment-runs/:id`, `/app/payments`, `/app/payments/:id` | payables | `payables:read` | runs list (B5); run detail (B6): payments by vendor with allocations (credit notes negative, discount and WHT columns), skipped and deferred with reasons, file versions with SHA-256 (`CodeId`) and download, approval, release (B8); payments list (B9; cheques tab, advances tab); payment detail (B10) with events (B12) | `run-propose`, `run-submit`, `run-approve`, `run-generate-file`, `run-file-sha256`, `run-release`, `run-release-problem`, `run-skipped-<partyCode>`, `run-payment-<partyCode>`, `payment-state-<number>` |
| 28 | `/app/print/payments/:id/voucher`, `/app/print/payment-runs/:id/cheques`, `/app/print/payments/:id/advice` | payables (`printRoutes`) | `payables:read` | bilingual cash voucher (CPV/CRV), cheque list, remittance advice (data from B6, B10) | `print-voucher-number` |
| 29 | `/app/vendors`, `/app/vendors/:id`, `/app/vendors/bank-changes` | payables | `payables:read` | vendors and employees (`GET /api/parties?kind&include=bankAccounts`, P2), terms, WHT code, default method, priority, hold; bank accounts (last 4 only); bank-change queue (`GET /api/approval-requests?subjectType=BANK_ACCOUNT`): request (P3 PROPOSE with the letter), call-back form = the VERIFY decision (number pre-filled from the vendor master and read-only, `calledAt` now), approval link, stop (P3 STOP) | `vendor-row-<code>`, `bankchange-row-<partyCode>`, `bankchange-callback`, `bankchange-state-<partyCode>` |
| 30 | `/app/spend` (tabs `advances`, `claims`, `cash`) | payables | `payables:read` | advances with open amounts and age; claims with receipts and policy flags; cash boxes (`GET /api/money-accounts?include=counts`): cash balance and ledger balance, pay-cash queue (B12 `PAID_CASH`), return remainder (B12 `REMAINDER_RETURNED`), count by denomination with the live total (posts the generated CSV to `POST /api/import-files`, kind CASH_COUNT) and the derived count state | `spend-advance-<number>`, `spend-pay-cash`, `spend-return-remainder`, `cash-count-new`, `cash-count-total`, `cash-count-state` |
| 31 | `/app/refunds` (drawer `?refund=:id`) | refunds | `commerce:read` | refunds list (C1), detail (C1 `?id=`): order, delivered lines, return window flag, method and payee form (C2; payee shown as last 4 after save), submit (C3), approval, payment link | `refund-row-<orderNumber>`, `refund-method`, `refund-submit`, `refund-state` |
| 32 | `/app/scorecards` (tabs `scorecard`, `leakage`, `balance-tieout`), `/app/print/reports/leakage` | scorecards | `reports:read` | RP1 views; ratios as k/n; P50/P90 lags; tie-out per provider with flagged rows and the AWB differences | `scorecard-row-<providerCode>`, `leakage-row-<providerCode>`, `tieout-row-<providerCode>`, `tieout-flagged-<providerCode>` |
| 20 | `/app/reports/ap-aging`, `/app/reports/advances-and-cash`, `/app/reports/withholding` | reports (R1 folder) | `payables:read` | B13 cards on `/app/reports` | `report-ap-aging`, `report-withholding` |
| 3 | `/app/approvals` | approvals (platform folder) | `approvals:read` | the eight R2a subject types with links; RETURN; VERIFY evidence form; escalated chip; a policy with `stepUp` opens the step-up dialog | `approval-row-<subjectType>-<number>`, `approval-return` |
| - | `/login` (R1 page; prod mode shows the email and password form), `/login/totp`, `/invite/:token`, `/app/account/security` | auth | public / signed in | P1 LOGIN and ENROL; TOTP enrollment with the otpauth QR | `login-email`, `login-totp` |
| 39 | `/portal` | portal | `portal:spend` or `portal:supplier` | home (Q1, Q2): open balance, latest payments, tasks for line managers, profile completeness | `portal-home`, `portal-task-<number>` |
| 40 | `/portal/spend`, `/portal/spend/advances/new`, `/portal/spend/claims/new` | portal | `portal:spend` | Q2; Q5 ADVANCE and CLAIM: request an advance, receipts as parts of the claim (camera capture on phones), claim lines with categories; the team approvals list (decisions endpoint) | `portal-advance-new`, `portal-claim-new`, `portal-receipt-upload`, `portal-claim-submit`, `portal-approve-<number>` |
| 41 | `/portal/bills`, `/portal/payments`, `/portal/payments/:id/advice`, `/portal/statement` | portal | `portal:supplier` (payments and statement: either) | Q3 (bills; `view=statement`), Q4 (payments with their advice), Q5 BILL; payment state "Paid"; advice with the withholding line; statement of account with running balance | `portal-bill-state-<vendorInvoiceNumber>`, `portal-payment-<number>`, `portal-advice-wht`, `portal-statement-closing` |
| 42 | `/portal/profile` | portal | either | Q1 bank accounts and states (COOLING_OFF with the date); Q5 BANK_ACCOUNT change request with the bank letter as a part | `portal-bank-change`, `portal-bank-state` |

**Design lane (WEB-D) deliverables for R2a**: `defineFeature` gains `portalRoutes` and `portalNav`; a real
`PortalShell` (header with party and entity names, bottom navigation on phones, the "Simulated data" badge, language
switch; online-only: no service worker, IndexedDB or install prompt, PRODUCT 8.8); `/portal` and `/m` routing;
portal personas enabled in the persona switcher (R1's `available` flag turns true; they open `/portal` in the same
sandbox); `StepUpDialog` and `DemoAuthenticatorPanel` (reads `GET /api/auth/me.demoAuthenticator`) in the kit, and in
`@/lib/api` a `useStepUp()` wrapper that, on a 403 `step_up_required`, opens the dialog, posts P1 `STEP_UP` and
retries the original request once with the same `Idempotency-Key`.

## 9. Seed additions

### 9.1 Platform rows (`V162`, fixed ids)

| Table | Id | Row |
|---|---|---|
| `app_user` | `00000000-0000-0000-0002-000000000011` | persona `employee2`, "Salma Adel", title "Content Specialist", `salma.adel@sahra-botanicals.example`, locale `en`, app `portal`, description "Requests advances and submits expense claims; reports to Youssef Kamel.", `created_at` 2026-01-04 08:09:00+02 (persona list order: after persona 09) |
| `app_user` | `...0002-000000000012` | persona `supplier2`, "Hany Samir", title "Cairo Print House (fictional supplier)", `hany.samir@cairo-print.example`, locale `en`, app `portal`, description "Changes bank details, uploads invoices and tracks payments.", `created_at` 2026-01-04 08:10:00+02 |
| `role_grant` | `...0003-000000000008`, `...09`, `...11`, `...12` (NN = grantee, R1 convention) | users 08 and 11 role `employee`, users 09 and 12 role `supplier`, `entity_ids` null, valid from 2026-11-01, `granted_by` user 10 (the platform system user, as R1's seed grants), ACTIVE |
| `role_grant` | `...0003-000000000201` | user 03 (Nadia Helmy) role `treasurer`, `entity_ids` {EG01}, `delegate_of_user_id` user 05 (Rania Gaber), valid 2026-11-29 to 2026-12-10, `amount_cap_minor` 20000000 (EGP 200,000.00), note "Cover for treasury tasks during the December payroll week", `granted_by` user 10, ACTIVE (a seeded grant, like R1's; grants made in the app follow the ROLE_GRANT approval) |
| `party` | `...0005-000000000201` | `OWN-RIDERS`, PROVIDER, "Sahra Riders (own riders)" / "مندوبو صحراء (توصيل ذاتي)" |
| `party` | `...0005-000000000202` | `SI-AUTH`, TAX_AUTHORITY, "Social insurance authority (payee)" / "هيئة التأمينات الاجتماعية (جهة سداد)" |
| `party` | `...0005-000000000211` | `EMP-SADEL`, EMPLOYEE, "Salma Adel" / "سلمى عادل", `salma.adel@sahra-botanicals.example`, `user_id` user 11, `manager_user_id` user 08 |
| `party` | `...0005-000000000221` | `CAIRO-PRINT`, SUPPLIER, "Cairo Print House (fictional)" / "دار القاهرة للطباعة (شركة وهمية)", `tax_id` 311300562, `hany.samir@cairo-print.example`, `user_id` user 12 |
| `party` | `...0005-000000000222` | `ALEX-GLASS`, SUPPLIER, "Alexandria Glass Works (fictional)" / "مصنع الإسكندرية للزجاج (شركة وهمية)", `tax_id` 311400673 |
| `party` | `...0005-000000000223` | `ORBIT-ADS`, SUPPLIER, "Orbit Ads Ltd (fictional, non-resident)" / "أوربت آدز المحدودة (شركة وهمية غير مقيمة)", no tax id |
| `party` | `...0005-000000000224` | `MAADI-OFFICE`, SUPPLIER, "Maadi Office Supplies (fictional)" / "المعادي للأدوات المكتبية (شركة وهمية)", `tax_id` 311600895 |
| `party` | `...0005-000000000225` | `GIZA-LAB`, SUPPLIER, "Giza Testing Lab (fictional)" / "معمل الجيزة للتحاليل (شركة وهمية)", `tax_id` 311500784 |
| `party` (update) | `...0005-000000000041` | `DELTA-PKG`: `tax_id` 311200451 (R1 left it null); everything else as R1 |
| `approval_policy` | `...0006-000000000201` .. `208` | BILL, EXPENSE_CLAIM, ADVANCE, PAYMENT_RUN, PAYMENT, BANK_ACCOUNT, REFUND, CASH_VARIANCE (section 9.3), EG01, version 1, effective 2026-11-01, ACTIVE, proposed by user 02 and approved by user 01 (R1 convention) |
| `legal_entity` | `...0004-000000000001` (EG01) | `mode` BOOKS; settings of section 9.2 |
| `connector` | `00000000-0000-0000-0007-000000000201` | `ETA_MOCK`, code `ETA-EG01`, "Egyptian Tax Authority e-invoicing (mock)", ACTIVE, `config` `{"entityId": "...0004-000000000001", "taxpayerId": "200100100", "baseUrl": "/mock/eta", "clientId": "mizan-demo", "receivedSyncedThrough": "2026-12-01"}` (the mock needs no secret) |

The id blocks follow r2-integration 2.2: users 11-12, role grants `...0003-0000000000NN` (NN = grantee, R1's convention)
and `...0003-000000000201`, parties `...0005-0000000002xx`, policies `...0006-000000000201`-`208`, connector
`...0007-000000000201` are R2a's (r2b uses `...3xx`; r2c's `V169` adds the SA01 copies `...0006-000000000c08`-`c0f` of
policies 201-208 with SAR amounts, because `V162` runs before SA01 exists). R1's ROLE_GRANT policy (`...0006-000000000006`) stays as
it is: the step-up on money-permission grants is the code rule of section 6.1, not policy data.

### 9.2 Entity and vendor settings

EG01 `legal_entity.settings` additions: `"taxRegistrationNumber": "200100100"`; `"commerce": {"returnWindowDays": 14}`
(source "Consumer protection law [T20*]", "verify"); `"payables": {"whtMinBaseMinor": 30000,
"bankChangeCoolingOffBusinessDays": 2, "payrollPayDay": 3, "payrollTaxDueDay": 15, "costCenters": ["OPS", "MKT",
"FIN", "CS"], "categoryAccounts": {"PACKAGING": "PACKAGING_SUPPLIES", "INVENTORY": "INVENTORY", "MARKETING":
"MARKETING_ADS", "PRINTING": "PRINTING", "TRAVEL": "TRAVEL_LOCAL", "MEALS": "MEALS", "OFFICE": "OFFICE_SUPPLIES",
"SOFTWARE": "SOFTWARE_SUBSCRIPTIONS", "PROFESSIONAL_SERVICES": "PROFESSIONAL_FEES", "RENT": "RENT_EXPENSE", "OTHER":
"SUSPENSE"}}`; `"expensePolicy": {"advanceMaxMinor": 1000000, "receiptRequiredAboveMinor": 5000, "dailyMaxMinor":
{"MEALS": 50000, "TRAVEL": 100000}, "claimWithinDays": 30, "categories": ["TRAVEL", "MEALS", "MARKETING", "OFFICE",
"PACKAGING", "OTHER"]}`. Policy checks on claims (flags, never refusals except the missing receipt): `OVER_DAILY_MAX`,
`LATE_CLAIM` (spent more than `claimWithinDays` before submission), `DUPLICATE_RECEIPT` (same image hash or sha256 on
another claim), `WEEKEND_SPEND` (informational), `NO_ADVANCE_PURPOSE_MATCH` (claim against an advance with another
category).

`party.settings.payables` per party:

| Party | Terms | Method | WHT | Priority | Default account | Tax code | Currency | Other |
|---|---|---|---|---|---|---|---|---|
| DELTA-PKG | 7 days | TRANSFER | `EG-WHT-1` | 2 | PACKAGING_SUPPLIES | `EG-VAT-14` | EGP | callback `+20 2 2345 6789` |
| CAIRO-PRINT | 14 days | TRANSFER | `EG-WHT-3` | 3 | PRINTING | `EG-VAT-14` | EGP | callback `+20 2 2789 1122` |
| ALEX-GLASS | 7 days | CHEQUE, `chequeDate` DUE_DATE | `EG-WHT-1` | 1 | INVENTORY | `EG-VAT-14` | EGP | callback `+20 3 4567 8901` |
| ORBIT-ADS | 0 days | (card) | none | 5 | MARKETING_ADS | `EG-RC-14` | USD | `resident` false, `etaRegistered` false |
| MAADI-OFFICE | 30 days | TRANSFER | `EG-WHT-1` | 6 | OFFICE_SUPPLIES | `EG-VAT-14` | EGP | |
| GIZA-LAB | 14 days | TRANSFER | `EG-WHT-5` | 4 | PROFESSIONAL_FEES | `EG-VAT-10-PRO` | EGP | |
| EMP-YKAMEL, EMP-SADEL | 0 days | TRANSFER (claims), CASH (advances) | none | 1 | by expense category | `EG-OUT-OF-SCOPE` | EGP | |
| SI-AUTH, ETA (`...0005-000000000021`) | | TRANSFER | none | 1 | | | EGP | tax payments |

Bank accounts (origin OPENING, ACTIVE, inserted by the seed builder through the platform API before go-live is
POSTED; IBAN check digits valid, all fictional; bank codes 0091 Delta Trust Bank `DTRBEGCA`, 0092 Pyramid Commercial
Bank `PYCBEGCA`, 0093 Nile Valley Bank (fictional) `NVLBEGCA`):

| Party | Bank | IBAN |
|---|---|---|
| DELTA-PKG | Nile Valley Bank | `EG430093001110000000311200451` |
| CAIRO-PRINT (ACTIVE; replaced in tour step 4) | Nile Valley Bank | `EG960093002410000000311300562` |
| CAIRO-PRINT (tour step 4 request) | Pyramid Commercial Bank | `EG780092004520000000311300562` |
| GIZA-LAB | Pyramid Commercial Bank | `EG210092001210000000311500784` |
| MAADI-OFFICE | Nile Valley Bank | `EG660093003010000000311600895` |
| EMP-YKAMEL | Delta Trust Bank | `EG950091000330000000000000808` |
| EMP-SADEL | Delta Trust Bank | `EG140091000330000000000000811` |
| SI-AUTH | Pyramid Commercial Bank | `EG430092009990000000000000001` |
| ETA | Pyramid Commercial Bank | `EG160092009990000000000000002` |

Own money accounts (banking API, seed builder): `DTB-EGP` gains `iban` `EG150091000100000001002003004`, `bic`
`DTRBEGCA`, `file_format` PAIN_001, `payment_floor_minor` 2500000, `first_cheque_number` 100241; `PCB-EGP` gains `iban`
`EG270092000100010023344556601`, `bic` `PYCBEGCA`, `file_format` BANK_CSV, `payment_floor_minor` 5000000. New:
`CASH-HO` (CASH_BOX, "Head office cash box / خزينة المركز الرئيسي", EGP, ledger **1140**, custodian user 05, opening
2026-12-01 balance 0, so `cash_balance_minor` starts at 0) and `CARD-EGP` (CARD, "Company card, Delta Trust Bank /
بطاقة الشركة - بنك دلتا ترست", EGP, ledger 2160, `settled_by_money_account_id` DTB-EGP, opening 2026-11-01 balance 0).
Settlement: an OWN_RIDERS contract for `OWN-RIDERS` (empty rate card, tolerance 0, `settleToMoneyAccountCode`
`CASH-HO`). Intake templates (seed builder): `CARD_CSV_DTB` (CARD), `PAYROLL_CSV` (PAYROLL), `NILE_BALANCE_CSV`
(BALANCE_REPORT), `OWN_RIDERS_CSV` (REMITTANCE of OWN-RIDERS), each ACTIVE; `CASH_COUNT_CSV` is intake's built-in
template (section 2.8). Bank rules: `BATCH-FEE` (priority 12,
OUT, token `batch transfer fee`, BANK_CHARGES), `CARD-SETTLEMENT` (15, OUT, DTB-EGP, token `card settlement`,
CARD_SETTLEMENT to CARD-EGP), `TAXI` (40, OUT, CARD-EGP, token `cabs`, CODED: TRAVEL_LOCAL, `EG-OUT-OF-SCOPE`); R1's
`RENT` rule is seeded as CODED (RENT_EXPENSE, `EG-OUT-OF-SCOPE`) instead of SYSTEM_OF_RECORD because EG01 is in Books
mode (section 11).

### 9.3 Approval policies (EG01, rules JSON as in SPEC 3.1, amounts in minor units)

Every R2a policy has `autoApproveCeilingMinor` 0 and `reminders {remindAfterBusinessDays: 2,
escalateAfterBusinessDays: 4, escalateToPermission: "approvals:final"}`. A level applies when the amount exceeds the
previous level's `maxAmountMinor` (R1 rule).

| Id | Subject | Levels |
|---|---|---|
| `...201` | BILL | 1 `bills:approve` max 10000000; 2 `approvals:final`. `categories.PROFESSIONAL_SERVICES`: 1 `bills:approve` max 2500000; 2 `approvals:final` |
| `...202` | EXPENSE_CLAIM | 1 `kind: LINE_MANAGER` (`fallbackPermission` `spend:approve`, max 0); 2 `spend:approve` max 2500000; 3 `approvals:final` |
| `...203` | ADVANCE | as EXPENSE_CLAIM |
| `...204` | PAYMENT_RUN | 1 `runs:approve` max 50000000; 2 `approvals:final` |
| `...205` | PAYMENT (outside runs: TAX, PREPAYMENT; advances use ADVANCE) | 1 `runs:approve` max 10000000; 2 `approvals:final` |
| `...206` | BANK_ACCOUNT | 1 `kind: VERIFY`, `bankaccounts:verify`, `evidence: [callBackNumber, calledAt]`; 2 `bankaccounts:approve`, `stepUp: true` (no amount: every level always applies) |
| `...207` | REFUND | 1 `refunds:approve` max 300000; 2 `approvals:final` |
| `...208` | CASH_VARIANCE | 1 `cashvariance:approve` max 50000; 2 `approvals:final` |

### 9.4 November history and the state on 2 December (seed builder, `R2aSeedSteps`)

The seed builder (`R2aSeedSteps`, after the R1 steps; seed build order of r2-integration 8.1) binds with
`EntityScope.runWithAll` and drives the owners' APIs as the named personas under `SeedClock.at(date)` (an `AppClock`
override honoured only for SEED tenants, set per step) so documents, approvals and audit carry November dates. Payables
exposes `PayablesSeed.createApproved(bill, approvedOn)` for dated approved bills (R2c uses it for SA01, G5). The R2
seed leaves no PROPOSED match group in EG01's PCB/DTB accounts, and every pending R2a approval has a subject type R1
does not use, so the R1 tour's approvals and claim-next steps hold (r2-integration 8.2). Amounts in EGP.

| Item | Data | State on 2 Dec |
|---|---|---|
| ETA documents (mock, `r2a/eta-received.json`) | every bill below except Orbit and the claims, issued and received on the bill date; synced through 1 Dec | VALID, linked |
| Delta `DP-INV-2026-1069` (4 Nov) | 3,000 kraft mailer boxes x 9.50 = 28,500.00; VAT 3,990.00; total 32,490.00 | PAID at step 6 (SCHEDULED until then) |
| Delta `DP-INV-2026-1102` (11 Nov) | 2,000 boxes x 9.50 = 19,000.00; 3,000 printed tissue x 1.20 = 3,600.00; VAT 3,164.00; total 25,764.00 | same |
| Delta `DP-INV-2026-1140` (22 Nov) | 6,000 shrink sleeves x 0.85 = 5,100.00; VAT 714.00; total 5,814.00 | same |
| Cairo `CPH-2026-0902` (6 Nov) | 7,000 product labels x 0.90 = 6,300.00; VAT 882.00; total 7,182.00 | same |
| Cairo `CPH-2026-0950` (20 Nov) | 2,000 insert cards x 1.40 = 2,800.00; VAT 392.00; total 3,192.00 | same |
| Giza `GTL-2026-311` (18 Nov) | stability testing 7,500.00; VAT 10% 750.00; total 8,250.00 | same |
| Youssef claim (12 Nov) | photo-shoot props 1,980.00 (MARKETING), taxi 370.00 (TRAVEL), receipts, `EG-OUT-OF-SCOPE`; approved by the owner (his line manager) and the finance manager | same |
| Salma claim (19 Nov) | ride-hailing 420.00 (TRAVEL); approved by Youssef and the finance manager | same |
| `RUN-EG01-2026-000001` | DTB-EGP, PAIN_001, prepared by Nadia, approved by Tarek, file v1, released by Rania 30 Nov, value date 1 Dec: Delta 64,068.00 - WHT 562.00 = 63,506.00; Cairo 10,374.00 - 273.00 = 10,101.00; Giza 8,250.00 - 375.00 = 7,875.00; Youssef 2,350.00; Salma 420.00; total 84,252.00 | RELEASED, payments SENT |
| Orbit `ORB-2026-11-0063` (6 Nov) | USD 1,000.00 sponsored posts, `EG-RC-14` (reverse charge USD 140.00 = EGP 6,720.00 at 48.00), approved 6 Nov | PAID (card match) |
| Card statement Nov (`r2a/card-statement-2026-11.csv`) | 06 Nov "ORBIT ADS LTD USD 1,000.00" -49,000.00 matched to the Orbit bill (Nadia proposes, Tarek approves): realized FX loss 1,000.00; 20 Nov "CAIRO CABS (fictional)" -96.00 CODED by rule TAXI; closing -49,096.00 | MATCHED |
| Payroll Nov (`r2a/payroll-2026-11.csv`, published 1 Dec) | OPS 9 staff gross 54,000.00 / employee SI 5,940.00 / employer SI 10,125.00 / tax 3,250.00 / net 44,810.00; MKT 7: 48,000.00 / 5,280.00 / 9,000.00 / 4,100.00 / 38,620.00; FIN 6: 62,000.00 / 6,820.00 / 11,625.00 / 5,900.00 / 49,280.00; CS 5: 28,000.00 / 3,080.00 / 5,250.00 / 900.00 / 24,020.00; totals 192,000.00 / 21,120.00 / 36,000.00 / 14,150.00 / 156,730.00; pay date 3 Dec | `PayrollImported` posted; TAX payments SI-AUTH 57,120.00 and ETA 14,150.00 REQUESTED (`needed_by` 15 Dec) |
| Alex `AGW-INV-5521` (1 Dec) | 10,000 amber bottles 100 ml x 10.50 = 105,000.00; 2,000 amber bottles 250 ml x 15.00 = 30,000.00; VAT 18,900.00; total 153,900.00; due 8 Dec | SUBMITTED: level 1 approved by Tarek on 1 Dec, level 2 (`approvals:final`) waiting for the owner |
| Cairo `CPH-2026-0981` (24 Nov) | 6,000 gift boxes printing x 1.40 = 8,400.00; 500 posters x 7.00 = 3,500.00; VAT 1,666.00; total 13,566.00; due 8 Dec | APPROVED 1 Dec |
| Maadi `MOS-77812` (15 Nov) | 1,850.00 + VAT 259.00 = 2,109.00, due 15 Dec | APPROVED (outside the run horizon) |
| Maadi `MOS-77901` (23 Nov) | 3,420.00 + VAT 478.80 = 3,898.80, submitted 24 Nov | SUBMITTED; reminded 26 Nov, escalated to `approvals:final` 30 Nov (planted) |
| Own riders 1 Dec | 12 orders `#SB8435`-`#SB8446` (Cairo, AWBs `OR` + 7 digits) delivered 1 Dec; manifest `r2a/own-riders-2026-12-01.csv` COD 11,480.00 handed in at 20:00; receipt `RCV-EG01-2026-000001` | RemittanceVerified; cash box 11,480.00 |
| Youssef advance `ADV-EG01-2026-000001` (1 Dec) | 3,000.00 "Product photo shoot - January catalogue"; approved by the owner (line manager) and Tarek; paid in cash by Rania, voucher `CPV-EG01-2026-000001` | CLEARED, open 3,000.00; cash box 8,480.00 |
| Refund webhook | `refunds/create` 2026-11-30T12:05+02:00 for the generator's refund order (section 9.5) | customer_refund REQUESTED, method null |
| Nile balance report (`r2a/nile-balance-report-2026-11-30.csv`, SEED_UPLOAD) | Nile's pending COD per AWB at 30 Nov 18:00 | PUBLISHED |
| Cairo Print portal bill (planted duplicate suspect) | `CPH-2026-0951` uploaded by Hany through the portal on 1 Dec (Q5 BILL, generated PDF): bill date 21 Nov, 2,800.00 + VAT 392.00 = 3,192.00, the amount of `CPH-2026-0950` (20 Nov, paid in the November run) | DRAFT (source PORTAL), `duplicate_suspects` SAME_AMOUNT_NEAR_DATE; B4 `SUBMITTED` without `acknowledgeDuplicates` gives 409 `duplicate_suspected` |

Withholding of the November run: Delta 285.00 + 226.00 + 51.00 = 562.00; Cairo 189.00 + 84.00 = 273.00; Giza
375.00. Cairo's line in the run is 7,182.00 + 3,192.00 = 10,374.00 gross. Run total 84,252.00 equals the DTB debit of
1 December.

### 9.5 Generator (`app.mizan.seed.generator.r2a`, lane GEN)

R1 files stay byte-identical: every R2a file is written under `r2a/` and listed in `r2a/manifest-r2a.json`, and the
R2a generator draws from its own `SplittableRandom` streams split from `GeneratorConfig.seed` with the labels
`r2a-orders`, `r2a-refund`, `r2a-cash`, `r2a-balance` (adding them does not shift any R1 stream). Files:

| File | Role | Content |
|---|---|---|
| `r2a/webhooks-r2a.jsonl` | SEED_UPLOAD | `orders/create` for `#SB8435`-`#SB8446` (29 and 30 Nov, COD, Cairo addresses, catalog SKUs, total COD 11,480.00) and one `refunds/create` (section 9.4) |
| `r2a/own-riders-status.jsonl` | SEED_UPLOAD | courier-feed status events (OWN-RIDERS) picking up the 12 AWBs on 30 Nov and delivering them on 1 Dec |
| `r2a/own-riders-2026-12-01.csv` | SEED_UPLOAD | `rider,awb,order_number,cod_collected,handed_in_at` |
| `r2a/eta-received.json` | mock data | ETA-shaped documents for receiver 200100100: the November bills of 9.4 and the two tour documents (`DP-INV-2026-1187`, `DP-CN-2026-0042`) |
| `r2a/card-statement-2026-11.csv` | SEED_UPLOAD | `txn_date,posting_date,merchant,reference,amount,original_amount,original_currency` |
| `r2a/payroll-2026-11.csv` | SEED_UPLOAD | `cost_center,headcount,gross,employee_si,employer_si,salary_tax,net` + a totals row |
| `r2a/nile-balance-report-2026-11-30.csv` | SEED_UPLOAD | `awb,order_number,status,pending_cod` for every NILE AWB delivered by 30 Nov 18:00 and not remitted by Nile's own view; SB8196 at 897.00 (R1 planted short collection) |
| `r2a/dtb-statement-2026-12-02.mt940` | TOUR_SAMPLE | section 10, step 6 |
| `r2a/receipts/ride-185.jpg`, `r2a/receipts/giftwrap-940.jpg` | TOUR_SAMPLE | generated receipt images with an APP1 Exif segment holding a GPS IFD (proves stripping) |
| `r2a/cairo-print-bank-letter.pdf` | TOUR_SAMPLE | a one-page bank letter (fictional) for step 4 |
| `r2a/labels-r2a.json` | labels | every expected value of sections 9.4 and 10 (run totals, WHT, cash balances, refund order and amount, tie-out differences, SH-20261122 net) |

Refund order (stream `r2a-refund`): the first NILE order in order-number order that is delivered between 16 and 20
November, has one line of quantity 1 with gross 700.00 to 1,500.00, is in no R1 planted case, and has no exchange or
return shipment; returned on 29 November, restocked, shipping not refunded. Balance-report difference (stream
`r2a-balance`): the last NILE delivery on 30 November is moved to 19:40 (after the 18:00 cut-off) if none is later
than 18:00, so it is missing from Nile's report; with SB8196 the tie-out shows two flagged AWBs.

### 9.6 Planted cases (`r2a/labels-r2a.json`, `planted`)

| Key | Case | Where it shows |
|---|---|---|
| `R2A-DUP-1` | Cairo's portal bill `CPH-2026-0951` repeats the amount of `CPH-2026-0950` one day later | drawer suspects; 409 `duplicate_suspected` on submit; typing `CPH 2026/0950` in Q5 BILL gives 409 `duplicate_bill` (normalized number) |
| `R2A-ESC-1` | Maadi `MOS-77901` waiting at level 1 since 24 Nov | reminder on 26 Nov, escalated on 30 Nov; approvals list chip |
| `R2A-BANK-1` | Cairo Print bank change (tour step 4) | run skips CAIRO-PRINT (`PENDING_BANK_CHANGE`) |
| `R2A-FX-1` | Orbit USD bill paid by card at 49.00 against 48.00 | REALIZED_FX 1,000.00 |
| `R2A-TIE-1` | Nile late delivery after the report cut-off | tie-out `MISSING_IN_REPORT` |
| `R2A-TIE-2` | SB8196 short collection (R1 planted) seen in Nile's balance | tie-out `AMOUNT` 200.00 |

## 10. Acceptance tour (`e2e/tours/r2a-pay-and-spend.spec.ts`)

Fresh sandbox of the R2 seed (scenario `going-live`, opened with `openDemo(page, persona)`; r2-integration 6.4, 8.1), business date Wednesday 2 December 2026, demo auth mode, every step through the UI
(API calls only to read expected values from `labels-r2a.json` and to assert backend state where noted). Axe checks
on screens 27, 28, 30, 39, 40, 41. Personas: owner Laila (01), finance manager Tarek (02), accountant Nadia (03, with
the delegated treasurer grant), treasurer Rania (05), admin Dina (07), employee Youssef (08), supplier Mahmoud of Delta
(09), employee Salma (11), supplier Hany of Cairo Print (12).

| Step | Who and where | Actions (endpoints) | Assertions |
|---|---|---|---|
| 1 | Nadia, `/app/bills` (27) | `bills-sync` (T2 `SYNC`); wait for the job | rows `DP-INV-2026-1187` (DRAFT, DELTA-PKG, 3 lines: 2,000 kraft mailer boxes x 9.50 = 19,000.00; 5,000 printed tissue x 1.20 = 6,000.00; 4,000 shrink sleeves x 0.85 = 3,400.00; `EG-VAT-14`; net 28,400.00, VAT 3,976.00, total 32,376.00; suggested account 6410 with badge REMEMBERED; evidence VALID) and `DP-CN-2026-0042` (DRAFT CREDIT_NOTE, 200 damaged boxes 1,900.00 + 266.00 = 2,166.00, related to `DP-INV-2026-1102`) |
| 2 | Nadia, then Tarek, then Laila, `/app/bills` and `/app/approvals` (3, 27) | Nadia accepts the suggestions and submits both (B3 update, B4 `SUBMITTED`); Nadia opens the approval: decide is refused; Tarek approves both; Laila approves level 2 of `AGW-INV-5521` | Nadia: Approve is disabled and the API answers 409 `segregation_of_duties` with `rule` `maker_cannot_decide` (R1's `ApprovalService`; R1 checks the maker before the permission, and she also lacks `bills:approve`) [A2]; both Delta documents APPROVED, the invoice's journal Dr 6410 28,400.00, Dr INPUT_VAT 3,976.00 / Cr 2110 32,376.00 `[BILL:<id>]`; `AGW-INV-5521` (153,900.00 > 100,000.00) APPROVED after the owner |
| 3 | Dina, `/app/users` (R1 screen 24) | grant herself `finance_manager`; then grant `finance_manager` to Nadia | 409 `segregation_of_duties` (`rule` `no_self_grant`, R1 `RoleGrantService`); the grant to Nadia is PENDING with a ROLE_GRANT approval in Laila's queue (R1 machinery; deciding it will need step-up, section 6.1) |
| 4 | Hany (portal `/portal/profile`, 42), Nadia (`/app/vendors/bank-changes`, 29), Laila (`/app/approvals`) | Hany requests the PCB account with `cairo-print-bank-letter.pdf` as the `letter` part (Q5 BANK_ACCOUNT); Nadia records the call-back to `+20 2 2789 1122` as the VERIFY decision (decisions endpoint, `evidence {callBackNumber, calledAt}`); Laila approves level 2: the step-up dialog opens, she reads the code in the demo authenticator panel, enters it (P1 `STEP_UP`), the decision retries | request REQUESTED -> VERIFIED -> COOLING_OFF, `cooling_off_until` 2026-12-06; vendor CAIRO-PRINT shows COOLING_OFF; Hany's profile shows the new account (last 4 `0562`) as COOLING_OFF with the date; without the code the decision answers 403 `step_up_required` |
| 5 | Nadia (`/app/payment-runs`, 28), Tarek, Rania | Nadia proposes (B7 create: DTB-EGP, value date 2026-12-02, horizon 5) and submits (B8 `SUBMITTED`); Tarek approves; Rania generates the file (B8 `FILE_GENERATED`); Tarek tries to release (B8 `RELEASED`); Nadia tries to release; Rania releases with step-up | `RUN-EG01-2026-000002` (DRAFT then PROPOSED): DELTA-PKG transfer 29,945.00 (allocations +32,376.00, -2,166.00, WHT 265.00), ALEX-GLASS cheque 152,550.00 dated 2026-12-08, number 100241 (WHT 1,350.00), CAIRO-PRINT skipped `PENDING_BANK_CHANGE`; total 182,495.00; file v1 PAIN_001 with its 64-hex SHA-256 shown and equal to the SHA-256 of the downloaded bytes (`GET /api/documents/{id}/content`), XSD-valid (the test validates the download too); Tarek: 409 `segregation_of_duties` `releaser_approved_run`; Nadia: 409 `releaser_prepared_run`; Rania: RELEASED, both payments SENT |
| 6 | Nadia (`/app/imports`, R1 screen), then Mahmoud (portal 41) | upload `dtb-statement-2026-12-02.mt940` (SH-20261122 credit, `RUN-EG01-2026-000001` -84,252.00, `CARD SETTLEMENT 11/2026` -49,096.00, `RUN-EG01-2026-000002` -29,945.00, batch fee -10.00; opening 325,965.86); Mahmoud opens bills, payments, the advice and the statement | the R1 auto-match matches both runs by reference (auto-approved under the R1 MATCH ceiling), the card settlement and the fee by rule; the six transfer payments CLEARED; every bill and claim of `RUN-...000001` and both DELTA-PKG tour documents PAID; `AGW-INV-5521` stays SCHEDULED (its cheque is SENT, dated 8 December); `RUN-...000001` CONFIRMED, `RUN-...000002` stays RELEASED; portal: `DP-INV-2026-1187` "Paid", advice lines 32,376.00 and -2,166.00 with withholding `EG-WHT-1` 265.00 on base 26,500.00, net paid 29,945.00; statement of account closing 0.00 |
| 7 | Salma (portal 40), Youssef (portal 40), Tarek, Rania (`/app/spend`, 30) | Salma requests an advance of 1,500.00 "Influencer gifting samples - December" (Q5 ADVANCE); Youssef approves (decisions endpoint, portal session); Tarek approves level 2; Rania pays it in cash (B12 `PAID_CASH`); Salma submits a claim against the advance with `ride-185.jpg` and `giftwrap-940.jpg` as receipt parts: 185.00 TRAVEL, 940.00 MARKETING (Q5 CLAIM), then the test re-sends the same request with the same `Idempotency-Key`; Youssef and Tarek approve the claim; Rania records the returned 375.00 (B12 `REMAINDER_RETURNED`) and counts the box (count form -> `POST /api/import-files` kind CASH_COUNT: 36 x 200, 1 x 100, 1 x 50, 1 x 5) | advance `ADV-EG01-2026-000002` CLEARED, voucher `CPV-EG01-2026-000002`, cash box 6,980.00; stored receipts carry no Exif; the replay answers the same claim (`Idempotent-Replayed: true`, one claim in Q2); claim APPROVED then PAID by the advance (BillApproved credits EMPLOYEE_ADVANCES 1,125.00); remainder 375.00 returned, receipt `CRV-EG01-2026-000001`, cash box 7,355.00; count `CNT-EG01-2026-000001` 7,355.00 BALANCED (variance 0), listed with the statements |
| 8 | Nadia (`/app/refunds`, 31), Tarek, Rania (28) | open the webhook refund of the labels' order, set TRANSFER and the payee (IBAN `EG070093002140000000000555123`), submit (C2 update, C3 `SUBMITTED`); Tarek approves; Nadia proposes a run on PCB-EGP and submits (B7, B8); Tarek approves; Rania generates the BANK_CSV and releases (B8) | refund APPROVED within one level (amount <= 3,000.00); its journal Dr SALES_RETURNS (line net), Dr OUTPUT_VAT (line VAT) / Cr REFUNDS_PAYABLE `[REFUND:<orderId>]`, and Dr INVENTORY / Cr COGS (restocked cost); `RUN-EG01-2026-000003` RELEASED; refund PAID |
| 9 | Tarek, `/app/scorecards` (32) | open the three tabs (RP1 `view=`); print the leakage report | scorecard rows for every R1 provider with P50/P90 lag and k/n ratios; leakage rows per provider; balance tie-out for NILE flagged with difference = labels' value (late parcel COD + 200.00), lines `MISSING_IN_REPORT` and `AMOUNT` (SB8196) |

## 11. Changes in R1 modules (minimal, additive)

Each change keeps R1 behaviour for R1 data and keeps the R1 tour green; R1 views keep their column prefix. All of
them are applied only after the R1 gate is green (r2-integration 9, which lists R2b's, R2c's and R3's next to these).

| Module | File or object | Change | Why |
|---|---|---|---|
| platform | `V9_3__platform_r2a_portal.sql` (new), `platform_enable_rls` (redefined), R1 `V8`'s `platform_enable_portal_fence` and `platform_portal_table` (upgraded: 4th argument with default, registry columns `mode`, `include_team`) | section 2.3 | ADR-013 deny by default; team fence for line managers |
| platform | `V160`, `V161`, `V162` (new) | sections 2.2, 9.1 | auth, approvals, delegation, bank accounts, seed |
| platform | `Permission`, `Role`, `Permissions`, `RolesTest` | section 6.2 rows; roles `employee`, `supplier`; `MODULES` += payables, portal; `isMoney()` += `payments:release`, `cash:manage`, `refunds:pay` | R2a permissions |
| platform | `ApprovalSubjectTypes` | BILL, EXPENSE_CLAIM, ADVANCE, PAYMENT_RUN, PAYMENT, BANK_ACCOUNT, REFUND, CASH_VARIANCE | new subjects |
| platform | `OpenApproval` | new canonical constructor with `partyId` and `category`; the R1 constructor stays and passes nulls | line manager, fence, categories |
| platform | `ApprovalSubjectHandler`, `ApprovalDecision`, `ApprovalDecisionRequest` | `default void onReturned(ApprovalRequestView, UUID deciderId, String note)`; decision `RETURN`; request member `evidence` passed to `beforeDecision` | return for information; VERIFY level |
| platform | approval engine and policy parser | level kinds LINE_MANAGER (`fallbackPermission`) and VERIFY (`evidence`), `categories`, `reminders`, `stepUp`, delegation caps; validation `line_manager_level_last` | PRODUCT 2, 8.2, 8.9 |
| platform | `SqlStateProblems` | `Map.ofEntries`; MZ010-MZ012 and the constraints of 2.10 (one map with R2b's and R2c's, r2-integration 6.3) | new problems |
| platform | session issuer and request binder | `aud`, `pty`, `sua` claims; portal binding through `EntityScope.runAsPortal`; audience check (6.1); idle timeouts | portal sessions, step-up |
| platform | `POST /api/approval-requests/{id}/decisions`, `GET /api/approval-requests`, `POST /api/role-grants`, `GET /api/auth/me`, `PUT /api/entities/{id}/settings`, `GET /api/parties`, `GET /api/documents/{id}/content` | the changes of 6.3 | folded endpoints |
| platform | `BalanceGuards` API + `BalanceGuardProvider` SPI | section 2.2 | cash-box non-negativity without a cross-module call |
| platform | `AppClock` | a per-tenant override usable only on SEED tenants (`SeedClock.at(date)`), used by the seed builder | dated seed history |
| platform | `Documents` | kinds RECEIPT, INVOICE, PAYMENT_FILE; image re-encoding without metadata; `party_id`; PAYMENT_FILE read needs `payments:release` | receipts, portal, payment files |
| platform | R1 envelope and blind-index helpers (`MIZAN_DATA_KEY`) | reused for IBANs, TOTP secrets and refund payees; no new key | PRODUCT 8.9 |
| platform | `pom.xml` (platform module) | `org.bouncycastle:bcprov-jdk18on` for Argon2id | local auth |
| ledger | `V19_3__ledger_r2a.sql` | `posting.party_id` (+ `document_date` if absent), `open_item.functional_balance_minor`, views re-created with appended columns, `fn_party_statement`, fences | statements, portal, realized FX |
| ledger | posting service | fills `party_id` from the rule line; maintains `functional_balance_minor`; CARRYING functional amounts with sorted `FOR UPDATE` on settled items | realized FX (4.7) |
| ledger | `ledger/chart-eg.json`, `OpenItemKeys` | section 4.1 accounts and headers; key prefixes and builders `ADV`, `SUPADV`, `PAY`, `BILL`, `EMP`, `REFUND`, `PAYROLL`, `SI`, `SALTAX`, `EVID` (on INPUT_VAT_PENDING next to `FEEINV`), each in `controlAccountOf` | R2a postings |
| postingrules | system ruleset resource `postingrules/r2a.json` (new); DSL | the rules of 4.2 with the tags of 4.3; DSL `PartyExpr` and `CARRYING` | R2a events |
| commerce | `V39_3__commerce_r2a.sql`; `WebhookProcessor` (SHOPIFY_MOCK) | `customer_refund`; topic `refunds/create` creates a REQUESTED refund (idempotent on the external refund id) | PRODUCT 4.1 |
| commerce | `ApprovalSubjectHandler` for REFUND | submits `RefundApproved` | refunds |
| intake | `V49_3__intake_r2a.sql`; routing table; canonical line records; built-in template | oracle COMPUTED; CARD and CASH_COUNT routed to banking, PAYROLL to payables; `CASH_COUNT_CSV`; statement numbering `CNT-...` for counts | R2a statements |
| settlement | `V59_3__settlement_r2a.sql`; `process-statement` | OWN_RIDERS kind; `settlementTarget`, receipt numbers, `BalanceGuards.move` | own riders |
| banking | `V69_3__banking_r2a.sql` | section 2.7 | cash box, card, coding |
| banking | `process-statement` | kinds CARD (card lines) and CASH_COUNT (count, variance approval); `BalanceGuardProvider` for `CASHBOX:`; CASH_VARIANCE handler | cash and cards |
| banking | auto-match | candidates add the payables prefixes of 2.7; new first strategy "payment reference": a narration or reference token `RUN-[A-Z0-9]+-\d{4}-\d{6}` selects the open `PAY:{token}:*` items and proposes them when their sum equals the line amount; tokens `PAY-...` and `CHQ <n>` select single items; foreign-currency allocations for CARD lines | run debits clear automatically |
| banking | bank rules | category CODED; `RENT` seed rule becomes CODED in BOOKS entities (SYSTEM_OF_RECORD stays FINANCE_OPS only, R1 rule) | EG01 is in Books mode |
| banking | `BankLineMatched`, `BankLineCategorized` payloads | members of 4.2 (additive; R1 producers send defaults) | FX, coding |
| banking | match approval and reversal handlers | enqueue `payables.payments-matched` / `payments-unmatched` when allocations carry payables prefixes | payment clearing |
| banking | `GET /api/money-accounts` | `include=counts`; K1 adds the write path | cash boxes |
| reporting | `V89_3__reporting_r2a.sql`; statement of account | views of section 3; SUPPLIER and EMPLOYEE parties | R2a reports |
| seed | seed builder | `R2aSeedSteps` after the R1 steps (section 9.4, order of r2-integration 8.1); seed version bump so every environment rebuilds | R2 seed |
| generator | `app.mizan.seed.generator.r2a` | section 9.5; R1 output unchanged | R2a data |
| web | R1 folders `approvals`, `settings`, `banking` (workbench), `intake` (upload), `reports` | new subject types, RETURN and VERIFY evidence, payables settings and invitations, card statements and the coding drawer, the new kinds, three report cards | R2a screens |
| e2e | `tests/platform.spec.ts` persona-count assertion | assert by persona id, not count (personas 11, 12 are added) | r2-integration 8.2 |

**Books mode and the R1 tour.** EG01 runs in BOOKS from the R2 seed (PRODUCT R2: Books mode is a superset, so the R1
tour still applies). The export keeps R1's behaviour by default (r2b's `scope = SUBLEDGER` excludes bank-side journals
in either mode), so R1 tour step 13 holds. One R1 behaviour depends on FINANCE_OPS: the seeded SYSTEM_OF_RECORD `RENT`
rule, which banking refuses in a BOOKS entity; the R2 seed creates it as CODED (RENT_EXPENSE), so R1 tests and
generator labels that expect the rent line in SOR_CLEARING must read the entity mode [O1]. R2a's seed steps post while
EG01's go-live stays IMPORTED: R1 posting is not gated on the go-live state (r2-integration 8.2; the integrator confirms
this once R1's final posting worker lands).

## 12. Tests

Heavy runs (Testcontainers, Spring contexts, Playwright) go through `bash /d/Freelance/_shared/heavy.sh <command>` in
the background. Module ITs insert upstream rows directly (SPEC 4.1).

### 12.1 Unit (no Spring, no database)

- `RunProposalTest`: every rule of 5.2 in isolation and in order (horizon on the business calendar, holds, pending bank
  change, netting with credit notes and prepayments, `NET_NOT_POSITIVE`, discounts on the deadline day, withholding
  rounding and the threshold, cheque dating, priority, floor deferral with later smaller payments still fitting); a
  property test (jqwik if R1 uses it, else 1,000 seeded repetitions with the seed printed) asserts that included plus
  skipped plus deferred equals the candidate set and that the total never exceeds the available amount.
- `WithholdingTest` (Delta tour numbers: 265.00), `InvoiceNumberNormalizerTest` (`CPH 2026/0950` = `CPH-2026-0950`,
  Arabic digits), `IbanTest` (mod-97, Egyptian length 29, the seed IBANs), `Argon2Test` (parameters, verify),
  `TotpTest` (RFC 6238 vectors, drift, replay), `StepUpPolicyTest` (5-minute boundary), `ApprovalRoutingTest`
  (LINE_MANAGER with and without a manager, the maker as manager, categories, thresholds `>` previous max, delegation
  caps), `ReminderScheduleTest` (business days, weekend Friday-Saturday), `Pain001WriterTest` (golden file for the tour
  run, validated against the XSD), `BankCsvWriterTest`, `ChequeListTest`, `EtaDocumentParserTest` (mock JSON ->
  `ReceivedDocument`, T1 only, `Submitted` skipped), `ReceiptReencoderTest` (Exif and GPS removed, pixels kept),
  `CashDenominationTest`, `PayrollFileTest` (totals identity), `ExpensePolicyTest` (every flag).
- `StateMachineTest` per stored subject (bill, payment, run, bank account, refund): the Java transition table equals
  sections 7.1-7.5, and every pair not listed is refused; `CashCountStateTest` derives 7.6's states from statement and
  request states.

### 12.2 Integration (Testcontainers, module-scoped)

- payables: `BillLifecycleIT` (create, duplicate 409, submit, approve with BillApproved payload, credit note, void
  reversal), `PaymentRunIT` (proposal on seeded rows, approval, file versions and hashes, release events, cancel),
  `ReleaseSegregationIT` (preparer, decider, delegate, cap 403, step-up 403, file hash 409, MZ012), `CashPayoutIT`
  (cash balance through `BalanceGuards`, vouchers, `insufficient_cash`), `ClaimAgainstAdvanceIT` (settlement and remainder), `PayrollImportIT`,
  `PaymentsMatchedIT` (job payloads from banking records), `CashExpectationViewIT` (r2c contract columns, `reference`
  = open-item key), `PaymentAllocationsIT` (JSON shape and sums, MZ009 under concurrent payments, `v_payment_allocation`
  rows, clone remap of the ids inside the JSON).
- tax: `EtaSyncIT` against the in-process mock (pages, continuation token resume after a forced failure, 30-day window
  split, 429 handling, re-sync no-op, status change job), `EInvoiceDocumentGuardIT` (immutability of base columns, the complete
  column list of r2-integration 4.1, R2b's and R2c's `create table if not exists` are no-ops after V120, no second clone
  step).
- platform: `PortalFenceIT` (below), `BankAccountDualControlIT` (SoD constraints, cooling-off sweep, stop), `AuthModeIT`
  (prod login, lockout, TOTP enrollment, invitation expiry, audience separation, persona login refused in prod),
  `StepUpIT`, `ApprovalRemindersIT`, `BalanceGuardsIT` (dispatch to the banking provider, unknown prefix refused),
  `DelegationIT`, `VerifyLevelIT` (evidence required, number must be the vendor master's, verifier cannot approve).
- banking: `CardStatementIT` (foreign match with realized FX), `CashCountIT` (CASH_COUNT statement through intake, book
  under the row lock, variance approval, `v_cash_count` states), `CodingIT`, `PaymentReferenceMatchIT`
  (run token, cheque token).
- commerce: `RefundWebhookIT`, `RefundLifecycleIT`; settlement: `OwnRidersIT`; intake: `NewKindsRoutingIT`;
  reporting: `CourierBalanceTieoutIT`, `ScorecardIT` (seeded labels), `WithholdingReportIT`.
- ledger: `RealizedFxIT` and additions to the model-based ledger tests (PRODUCT 10: FX sequences now include partial
  and full settlement of foreign items with CARRYING amounts; the reference ledger computes realized FX
  independently).
- seed: `R2aSeedIT` asserts every value of section 9.4 against `labels-r2a.json` (run total 84,252.00, cash box
  8,480.00, card FX 1,000.00, payroll totals, approvals pending), and that R1 labels still hold.

### 12.3 Isolation (portal-readable tables)

`PortalFenceIT` (PLAT lane, extends R1's `PrincipalIsolationIT`), one tenant with two suppliers (DELTA-PKG,
CAIRO-PRINT), a line manager (Youssef) and his report (Salma), and an unrelated employee:

- For each FENCE table of 2.3: a portal principal of supplier A reads only A's rows, inserts and updates only rows
  with A's party (WITH CHECK), and sees zero rows of B; the line manager sees his report's rows only where `Team` is
  yes (never `party_bank_account`); a portal principal with `app.party_id` unset sees nothing.
- For each REFERENCE table: SELECT allowed, INSERT/UPDATE/DELETE refused.
- For every other table with `tenant_isolation` (queried from `pg_policies`, so new tables are covered automatically):
  a portal principal reads zero rows; the test fails when a table has neither `portal_deny` nor a registry row.
- Through the API: Mahmoud's `GET /api/portal/bills` never lists Cairo's bills; another party's advice document through
  `GET /api/documents/{id}/content` answers 404; `POST /api/approval-requests/{id}/decisions` by a portal session on a
  non-LINE_MANAGER level answers 403 `not_line_manager`; back-office paths answer 401 `wrong_audience` to a portal cookie.
- `ledger.fn_party_statement` called by a portal principal for another party returns no rows.

### 12.4 Concurrency (`ConcurrencyIT` additions, real threads, `CountDownLatch` start)

- Parallel decisions on one approval level (two eligible deciders): exactly one decision row (R1 unique constraint),
  the other 409.
- Parallel release attempts on one run (two treasurers): one RELEASED, one 409/412; one `PaymentReleased` per payment.
- Parallel cash payouts that together exceed the box: one succeeds, one 409 `insufficient_cash`; `cash_balance_minor` never
  negative.
- Parallel bank-change requests for one party: one REQUESTED, one 409 `bank_change_pending`.
- The same bill proposed into two runs at once: one run holds it (advisory lock and allocation trigger).
- The same portal claim submitted twice with one `Idempotency-Key` from two threads: one claim, one replay.
- Parallel `tax.sync-eta` jobs for one entity: one document row per uuid.

### 12.5 Web and tour

Vitest for the payables, portal, refunds and scorecards folders (forms, problem mapping, step-up retry); Playwright
`r2a-pay-and-spend.spec.ts` (section 10) with axe; the R1 tour runs on the R2 seed; `ModuleFlagsIT` covers BOOKS-only
payables endpoints (a FINANCE_OPS entity gets 404 and no nav entries).

## 13. Lanes (parallel build)

Lanes follow docs/spec/lanes.md and r2-integration 10 (own backend copy under `.lanes/<lane>/backend`, web in place, no
commits, no compose; heavy commands only through `bash /d/Freelance/_shared/heavy.sh`). One contracts phase covers
R2a, R2b and R2c; the module lanes then build R2a scope first, then R2b, then R2c; the gates phase integrates.

### 13.1 Phase C: contracts (integrator, once for R2a + R2b + R2c)

R2a's share of r2-integration 10.1's phase C, so every lane compiles against it: every R2a migration file of 2.1 with
DDL, triggers, views and function signatures; `Permission` and `Role` rows of 6.2; `ApprovalSubjectTypes`;
`OpenApproval` overload; `ApprovalSubjectHandler.onReturned` and the decision `evidence`; interfaces
`platform.BalanceGuards` and SPI `BalanceGuardProvider`, `platform.StepUp`, `platform.parties.PartyBankAccounts`
(lookup of the ACTIVE account and decryption for files, audited); job payload records (`tax.SyncEtaDocuments`,
`tax.ReceivedDocument`, `tax.ReceivedDocumentParsed`, `tax.LinkBill`, `tax.ReceivedDocumentStatusChanged`,
`tax.TaxPaymentRequest`, `banking.ItemsMatched`, `banking.ItemsUnmatched`, `commerce.RefundPaymentChanged`,
`payables.SendRemittanceAdvice`); business-event payload records and key builders of 4.2; chart rows (4.1) and
`OpenItemKeys` prefixes; `SqlStateProblems` entries; OpenAPI for the 29 endpoints of section 6 and the additive DTO
members of the folded R1 endpoints (501 until implemented, as in R1), regenerated TS types; `SqlContractTest` rows;
empty feature folders with route and message stubs. Exit: backend compiles, migrations apply fresh,
`ApplicationModules.verify()`, `RowLevelSecurityIT`, `PrincipalIsolationIT` green.

### 13.2 Parallel lanes (R2a scope; paths as r2-integration 10.2)

| Lane | Owns (paths) | Delivers for R2a |
|---|---|---|
| PLAT | `platform/**` (auth, approvals, parties, bank accounts, portal fence, BalanceGuards), `V9_x`, `V160`-`V169`, `web/src/features/auth`, `users`, `approvals`, `settings`, `audit` | 2.2, 2.3, 6.1, 6.3 (P1-P3 and the folded platform endpoints), approval engine changes (RETURN, LINE_MANAGER, VERIFY), reminders and cooling-off jobs, `PortalFenceIT`, `AuthModeIT` |
| LED | `ledger/**`, `postingrules/**`, chart and ruleset resources, `OpenItemKeys`, `V19_x`, `V24_x`, `web/src/features/ledger`, `postingrules`, `golive` | 2.9, 4.1, `r2a.json` (4.2, 4.3), realized FX, `fn_party_statement`, model-based FX tests |
| TAX | `tax/**` (R2a parts, `app.mizan.tax.mock`), `V120`-`V129`, `web/src/features/tax` | 2.5, jobs `tax.sync-eta` and `tax.link-bill`, T1-T2, the ETA mock |
| PAY | `payables/**` incl. portal controllers `payables/portal/**`, `V100`-`V119`, `web/src/features/payables`, `portal`, `refunds` | 2.4, 3 (payables views), 5.2, 5.3, 6.4, 6.5, screens 27-31 and 39-42 |
| COM | `commerce/**`, `intake/**`, `V39_x`, `V49_x`, `web/src/features/commerce`, `intake` | 2.6, `refunds/create` webhook, C1-C3, REFUND handler; intake kinds, routing, `CASH_COUNT_CSV`, COMPUTED oracle |
| OPS | `settlement/**`, `banking/**`, `disputes/**`, `V59_x`, `V69_x`, `V79_x`, `web/src/features/providers`, `banking`, `disputes` | 2.7, own riders, card statements, coding (K2), cash counts, `BalanceGuardProvider`, payment-reference matching, CASH_VARIANCE handler, K1 |
| REP | `reporting/**`, `V89_x`, `web/src/features/reports`, `scorecards`, `statements`, `cockpit`, `exports` | 3 (reporting views), RP1, screen 32, report cards of B13 |
| GEN | `seed/generator/r2a/**`, `seed/r2a/**`, builder registration, `V99_x` | 9.2-9.6, `R2aSeedIT` |
| WEB-D | web shell, kit, router, `src/lib/api`, `src/app/features.ts`, `src/i18n/catalog.ts`, nav, portal shell | section 8 design deliverables, folder registration, nav section |
| E2E | `e2e/tours/**`, `e2e/support/**`, CI tour matrix | section 10 |

Shared files have one owner each (r2-integration 10.2): `Permission`, `Role`, `ApprovalSubjectTypes`,
`SqlStateProblems`, the OpenAPI spec, `SqlContractTest` and `docs/SPEC.md` -> integrator; `OpenItemKeys`, chart and
ruleset resources -> LED; `features.ts`, `catalog.ts` -> WEB-D; seed builder registration -> GEN.

### 13.3 Phase G: gates (integrator and E2E)

`pom.xml` (BouncyCastle in the platform module), `application.yaml` (`app.tax.eta.min-interval: 2s`,
`app.auth.portal.idle-timeout: 15m`; no secrets), compose environment (dev placeholders only), the XSD resource (O2),
the seed version bump and rebuild (build order of r2-integration 8.1), OpenAPI regeneration and web types,
`ApplicationModules.verify()` with the rows of 13.4, `ConcurrencyIT` (12.4), the R1 tour and the R2a tour green on one
seed (then R2b's and R2c's).

### 13.4 Java dependencies (rows to add to SPEC 4.1)

```
payables -> platform, ledger, intake (StatementPublished), tax (ReceivedDocumentParsed, ReceivedDocumentStatusChanged,
            LinkBill, TaxPaymentRequest), banking (ItemsMatched, ItemsUnmatched), commerce (RefundPaymentChanged)
banking  -> platform (implements the BalanceGuardProvider SPI; platform is already a dependency)
tax, commerce, settlement, intake, ledger, postingrules -> no new module edge
reporting -> platform (+ SQL views only)
```

No module depends on payables, so payables can be switched off with its module flag (FINANCE_OPS entities) without
breaking a compile; banking only names the job types `payables.payments-matched` and `payables.payments-unmatched`
(strings), as R1's settlement names `disputes.raise-exceptions`. Settlement and payables move cash through
`platform.BalanceGuards`, never through a banking bean.

### 13.5 Seams, needs from others, open questions

| Id | From | What R2a needs | Stand-in until then |
|---|---|---|---|
| N1 | R1 platform (`V8`) | the registry `platform_portal_table` and `platform_enable_portal_fence(regclass, party_column, user_column)` with the helpers `platform_principal_kind()`, `platform_portal_party_id()`, `platform_portal_user_id()` (platform.md 1); `V9_3` upgrades them (2.3). Settled: R1's `V8__platform_review_hardening.sql` landed them with these names (registry keyed by `schema_name`, `table_name`; its column CHECK is relaxed in `V9_3` for REFERENCE rows) | none |
| N2 | r2b, r2c, r3 | SQLSTATE blocks and migration slots as r2-integration 1.2 and 2.1 (R2a MZ010-MZ019, `_3`, `V100`-`V103`, `V120`-`V121`, `V160`-`V162`) | none |
| N3 | r2c (G1, G2, G4, G5) | r2c reads `tax.e_invoice_document` with the names of 2.5 and the columns of r2-integration 4.1 (created by `V120`), and `GET /api/e-invoices`; `payables.create-draft-bill` accepts UBL_2_1 and copies `consignmentRef`, `sku`, `costComponent`, `taxCode`; `payables.v_bill`, `v_bill_line`, `v_cash_expectation` as r2c asks; ORIGINAL_PAYMENT refunds credit `GATEWAY_CLEARING [PSPTX:...]`; `PayablesSeed.createApproved` for SA01 bills; SA01 copies c08-c0f of R2a's eight policies in r2c's `V169` | none |
| N4 | r2b | the tax-tag columns and DSL member of `V19_5` (r2b 4.4), used by `r2a.json` from the start; R2b reads e-invoices through T1 (no `/api/e-invoice-documents`); `tax:read`/`tax:prepare` defined once | none (one contracts phase) |
| N5 | r2b | WHT tax codes `EG-WHT-1`, `EG-WHT-3`, `EG-WHT-5` (R2a `V121`) feed R2b's boxes W1-W3; `payables.request-tax-payment` uses the `tax.TaxPaymentRequest` record R2a defines with r2b's members (incl. `accountSystemKey`) | none |
| N6 | R1 ledger | `ledger.posting` carries `document_date` (else `V19_3` adds it) and the posting service exposes a hook for `party_id` and CARRYING amounts | none |
| O1 | integrator, R1 banking | R1 tests and labels that expect the rent line as SYSTEM_OF_RECORD (SOR_CLEARING) on EG01 must read the entity mode; the R1 tour does not name it (section 11) | the R2 seed creates `RENT` as CODED |
| O2 | integrator, **human** | the ISO 20022 `pain.001.001.09.xsd` must be downloaded by a human from the official ISO 20022 message catalogue and added as a resource (lanes download nothing but npm dependencies); until then `Pain001WriterTest` validates against a hand-written subset XSD of the elements Mizan writes, marked as such | subset XSD |
| O3 | integrator | counts: R2a adds 7 of PRODUCT 10.2's 12 R2 base tables and 29 of PRODUCT 10.3's 61 R2 endpoints (6.7); no budget deviation, no SPEC 14 row | none |

## 14. Decisions

- **D1** From the R2 seed EG01 runs in BOOKS mode (PRODUCT 11). Payables is a Books-mode module (PRODUCT 1: Finance-ops
  leaves the books elsewhere), so the payables and portal endpoints (B1-B13, Q1-Q5) are
  `@RequiresMode(BOOKS)` (404 otherwise, r2b's rule); refunds, cash boxes, cards, own riders, coding (K2 stays
  BOOKS-only), ETA documents (T1-T2) and RP1 work in both modes, and `payables.create-draft-bill` leaves the document
  unlinked in a FINANCE_OPS entity.
  The go-live stays IMPORTED so the R1 tour still posts it; the mode flip is allowed by r2b's mode lock (state
  IMPORTED).
- **D2** Migrations: point versions `V<last>_3` in R1 ranges, whole numbers in R2a ranges, fresh databases only,
  `outOfOrder=false`, no backfill (r2-integration M1-M4). `V9_3` carries the portal infrastructure so every module
  migration sees it.
- **D3** R2a's rules are the system ruleset resource `postingrules/r2a.json`, loaded after `eg-system.json` (no
  `V24_3`, because R1 installs rulesets from resources), tagged for R2b's returns from the start.
- **D4** Two extra portal personas: Salma Adel (`employee2`, reports to Youssef, so a line manager decides in the
  portal) and Hany Samir of Cairo Print (`supplier2`, so two suppliers exist for the party fence and the bank change).
- **D5** Nadia holds a seeded, time-boxed `treasurer` delegation (cap EGP 200,000.00) so the tour's "user who holds
  both the accountant and treasurer roles" exists without a new persona.
- **D6** The finance manager also holds `payments:release`, so "the approver cannot release it" is the database-backed
  SoD refusal (`releaser_approved_run`), not a missing permission.
- **D7** Check order for money commands: permission, state and version, SoD, delegation cap, step-up. Refusals never
  require a TOTP first.
- **D8** Approval thresholds of 9.3 (bill level 2 above EGP 100,000.00; claims and advances: line manager, then finance;
  runs level 2 above EGP 500,000.00; refunds level 2 above EGP 3,000.00; cash variance above EGP 500.00).
- **D9** A party with any pending bank change (REQUESTED to COOLING_OFF) is skipped by runs even if an older ACTIVE
  account exists; cooling-off is 2 business days; OPENING accounts skip dual control only before go-live is POSTED.
- **D10** Cash-box non-negativity is a column and CHECK on the cash box itself (`money_account.cash_balance_minor`),
  moved only through the platform API `BalanceGuards` and banking's `BalanceGuardProvider` SPI, because modules may not
  call each other's beans and PRODUCT 10.2 allows no extra table (r2-integration 3.2); the ledger account of the box
  (1140) is a plain asset account.
- **D11** Portal isolation is deny by default (`portal_deny` on every unregistered table), with FENCE and REFERENCE
  registrations; line managers see their team's spend through `platform_portal_party_ids(true)`.
- **D12** Demo TOTP secrets are fixed and public by design (shown in the demo authenticator panel); prod secrets are
  random and encrypted with the R1 envelope.
- **D13** Argon2id through BouncyCastle (one dependency), parameters of 6.1.
- **D14** Payment files are generated by the releaser role (`payments:release`), versioned and hashed; release names
  the hash it reviewed (`fileSha256`).
- **D15** Allocations are the typed JSON column `payables.payment.allocations` (PRODUCT 10.2: allocations are typed JSON
  columns), validated by a trigger and exposed as rows by `payables.v_payment_allocation`; no fifth payables table.
- **D16** Document numbers `{PREFIX}-{entityCode}-{yyyy}-{seq:6}` assigned at creation under an advisory lock; vouchers
  CPV/CRV/RCV and counts CNT (the count statement's `statement_ref`, assigned by intake) use the same scheme.
- **D17** Supplier prepayments are applied only by netting inside runs; there is no stand-alone application and no
  zero-amount settlement (a party whose net is not positive is skipped, `NET_NOT_POSITIVE`).
- **D18** A payment is in the currency of the items it pays; realized FX arises when a foreign item is settled through
  a money-account match (card lines in R2a) with CARRYING amounts and trading-account legs; foreign transfers from
  foreign bank accounts are supported by the same rules but not seeded.
- **D19** Withholding at payment with codes `EG-WHT-1/3/5` and a per-bill threshold (EGP 300.00), all "verify per
  client"; claims carry none; credit notes carry negative withholding.
- **D20** `PaymentReleased` is dated the release date and moves the liability to Payments in transit; bills become PAID
  only when the payment clears (tour step 6).
- **D21** Bills arrive by manual entry, the supplier portal and the ETA sync; CSV import of bills is not in R2a.
- **D22** COURIER_CASH refunds are R1's return-pickup flow; a `customer_refund` with that method is refused
  (`use_return_pickup`) so one refund is never booked twice. Wallet payees are transfers in the bank CSV.
- **D23** A refund is PAID when its payment is SENT; a failed or cancelled payment returns it to APPROVED (one
  transition beyond PRODUCT's machine) so the next run pays it.
- **D24** `tax.e_invoice_document` base shape is the union of r2b's and r2c's expectations with one name per concept
  (r2b names win where they differ from r2c: `counterparty_party_id`, `internal_id`, `external_uuid`, `issued_on`,
  `issuer_*`, `raw_document_id`, direction SENT; r2c's `payload` and `bill_id` are kept); the one list endpoint is
  `GET /api/e-invoices` (T1, with `?id=` instead of a detail endpoint; matches the screen route); R2a adds no e-invoice
  screen (screen 34 is R2b's). R2c's columns are created by `V120` too (r2-integration 4.1).
- **D25** R2a adds 29 endpoints (r2-integration 7.1, 7.2), inside PRODUCT 10.3's R2 budgets: commands are folded into
  typed `transitions`/`events`/`requests`/`credentials` endpoints, creates are `PUT` with `If-None-Match: *`, every
  approval is decided through R1's decisions endpoint, uploads are multipart parts of their command, and reads use
  query parameters on list endpoints.
- **D26** Cash payments go APPROVED -> CLEARED in one command (no in-transit state); vouchers are bilingual print views.
- **D27** Own riders are a PROVIDER party with an OWN_RIDERS contract; deliveries come through the courier feed and the
  handover sheet is a REMITTANCE statement whose verification credits the cash box.
- **D28** A cash count is a CASH_COUNT statement uploaded through R1's import endpoint and processed by banking (book
  under the row lock, variance approval); its state is derived (section 7.6) [A5].
- **D29** The ETA sync processes one Search Documents page per job execution, paced by an in-process limiter, and
  re-reads the last 3 days to catch late validations; a `Submitted` document is stored only once validated.
- **D30** Payroll is a journal import only: net pay is cleared by the bank match of the payroll transfer; social
  insurance and salary tax become TAX payment requests due on day 15 of the next month ("verify per client").
- **D31** Party, policy and connector ids of R2a use the `...02xx` blocks to avoid the r2b and r2c ranges.
- **D32** The portal statement of account is `ledger.fn_party_statement`, which reads only fenced tables, so the
  database enforces "own party only".
- **D33** Bank-account call-backs must dial the number stored on the vendor master, never one from the request.
- **D34** All IBANs in the seed are fictional with valid mod-97 check digits; banks are fictional (`DTRBEGCA`,
  `PYCBEGCA`, `NVLBEGCA`).

**Alignment decisions (r2-integration.md and the landed R1 code)**

- **A1** Endpoints follow r2-integration 7.1: R2a's 68 paths became 29 (P1-P3, Q1-Q5, B1-B13, C1-C3, K1-K2, T1-T2,
  RP1); the rest are typed members of these or additive members of R1 endpoints (6.3, 6.6). The reporting endpoint is
  `RP1` so its id does not read as the milestone R1. `POST /api/payments/{id}/events` types are PAID_CASH,
  REMAINDER_RETURNED, PRESENTED, BOUNCED, FAILED, CANCELLED: r2-integration's sample list names CHEQUE_ISSUED and
  CHEQUE_CLEARED, but a cheque is issued by the run release and cleared by the bank match, so neither is a command.
- **A2** A maker deciding their own request: R1's `ApprovalService` answers 409 `segregation_of_duties` with `rule`
  `maker_cannot_decide`, while platform.md 11 and intake.md name the code `maker_cannot_decide`. This spec follows the
  landed code; the tour asserts the `rule` member. Self-grants answer `rule` `no_self_grant` (R1 `RoleGrantService`;
  the constraint mapping says `self_grant`, but the service check runs first).
- **A3** The portal registry (2.3) keeps the platform and ledger rows r2-integration 4.3 does not list (`party`,
  `app_user`, `idempotency_key`, `audit_event`, the REFERENCE platform tables, `ledger.posting`, `ledger.open_item`,
  `ledger.account`): the portal endpoints cannot work under RLS without them, and the statement of account must stay
  database-fenced (D32). Every other table, R2b's, R2c's and R3's included, is DENY.
- **A4** The chart resource keeps R1's name `ledger/chart-eg.json` (ledger.md 5.1, `LedgerSetup.installEntity` reads
  `ledger/chart-<pack>.json`); r2-integration 5, r2b and r2c now use the same names. The LED lane uses R1's
  pattern (`chart-ksa.json` for R2c).
- **A5** A cash count is a CASH_COUNT statement through R1's `POST /api/import-files` with intake's built-in
  `CASH_COUNT_CSV` template; intake keeps denominations and the counted total, banking computes book and variance under
  the cash-box row lock when it processes the published statement. r2-integration 3.2 puts book and variance in the
  statement header JSON, but banking may not write intake's table and intake may not read the cash balance unlocked,
  so book and variance live in the CASH_VARIANCE request payload (and are counted / 0 for a balanced count);
  `banking.v_cash_count` derives the state. `intake.record-internal-statement` is not needed and is dropped from R2a.
- **A6** ORIGINAL_PAYMENT refunds (G4): `customer_refund` gains `gateway_provider_code` and `gateway_refund_ref`; the
  final approval moves REQUESTED -> PAID with no payment and `RefundApproved` credits `GATEWAY_CLEARING
  [PSPTX:{providerCode}:{refundTransactionRef}]`; R2c's payout statement clears the item. No seed case.
- **A7** The BANK_ACCOUNT approval is opened when the change is requested, in the tenant's primary entity; level 1 is
  the VERIFY level (call-back evidence `{callBackNumber, calledAt}`), level 2 the owner with step-up (r2-integration
  6.2, replacing the separate verification endpoint).
- **A8** R2a's rules are the resource `postingrules/r2a.json` loaded after R1's `eg-system.json` (r2b 4.4,
  r2-integration 9), tagged for R2b from the start; there is no "version 2" and no `V24_3`.
- **A9** Portal persona grants keep R1's id convention `...0003-0000000000NN` (08, 09, 11, 12) next to
  r2-integration 2.2's delegation grant 201.
- **A10** R1 already holds PRODUCT's full lists for statement and template kinds (15) and money-account kinds (4), so
  `V49_3` adds only the COMPUTED oracle and `V69_3` widens only the category CHECKs; `V59_3`, the document and
  connector kind CHECKs are rewritten as full lists.
