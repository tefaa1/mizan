# R2 integration: the cross-spec decisions (r2a, r2b, r2c, r3)

Single source of truth for every decision that touches more than one of `r2a.md`, `r2b.md`, `r2c.md`, `r3.md`.
Each aligner fixes only its own spec from this file; where this file and a milestone spec disagree, this file wins
(below PRODUCT.md, SPEC.md + ADRs and the landed R1 contracts). Columns "Change in" name the spec sections to edit:
`a` = r2a.md, `b` = r2b.md, `c` = r2c.md, `3` = r3.md.

Ground rules used throughout: PRODUCT 10.2/10.3 budgets are ceilings; R2 adds exactly the 12 PRODUCT base tables and at
most 61 endpoints; fresh databases only, Flyway `outOfOrder=false`; every R1 change below is applied only after the R1
gate is green. SQL clock rule (R1 `SqlContractTest`): business-schema SQL bodies never read the clock (`now()`,
`current_date`, `current_timestamp`, `localtimestamp`); a DDL column default `default now()` is allowed (real
timestamps), though R2 specs may set timestamps from `AppClock` instead.

---

## 1. Migration map

### 1.1 Rules

| # | Decision | Reason | Change in |
|---|---|---|---|
| M1 | A change to a module whose Flyway range belongs to R1 uses a point version on the **last number of that range**: platform `V9_x`, ledger `V19_x`, postingrules `V24_x`, tax (R1 range) `V29_x`, commerce `V39_x`, intake `V49_x`, settlement `V59_x`, banking `V69_x`, disputes `V79_x`, reporting `V89_x`, seed `V99_x`. | Sorts after every R1 whole version of the range, whatever R1 still lands, and before the next module. | a 2.1, b 0, c 2.0, 3 2.1 |
| M2 | Suffix by milestone: R2a `_3`, R2b `_5`, R2c `_7`, R3 `_9`. A second file of one milestone in one module: `V19_3_1__...`. | Deterministic order R2a < R2b < R2c < R3 inside a module; no collisions. | a, b, c, 3 |
| M3 | New modules use their SPEC 1.1 ranges: payables V100-V119, tax R2 V120-V129, close V130-V139, treasury V140-V149, profitability (schema `profit`) V150-V159, platform R2/R3 V160-V169, ai V170-V179. Slots inside shared ranges are fixed in 1.2. | SPEC 1.1. | all |
| M4 | Fresh databases only, `spring.flyway.out-of-order=false` in every profile; the seed is rebuilt per release (r2c D11). r3 15.1 item 9 is answered: no out-of-order; a long-lived DB is rebuilt. | Out-of-order history hides ordering bugs. | 3 15.1 |
| M5 | `create table if not exists` fallbacks for tables owned by another milestone (r2b V125, r2c V128 for `tax.e_invoice_document`) stay, but are **no-ops in the merged build** (R2a's V120 runs first); they never register a second clone step. | Lanes may build before R2a code lands; the merged schema has one owner. | b 2.3, c 2.4 |

### 1.2 Every R2/R3 file

| Version and file | Module | Milestone | Content (owner spec section) |
|---|---|---|---|
| `V9_3__platform_r2a_portal.sql` | platform | R2a | deny-by-default `platform_enable_rls`, fence upgrade (`include_team`), REFERENCE mode, `platform_portal_party_ids`, `party_id` on approval_request/approval_decision/document, `idempotency_key.user_id` (a 2.3) |
| `V19_3__ledger_r2a.sql` | ledger | R2a | `posting.party_id`, `open_item.functional_balance_minor`, `fn_party_statement` (a 2.9) |
| `V19_5__ledger_r2b.sql` | ledger | R2b | `journal.entity_seq`, `posting.tax_role/tax_key`, `account.report_line/revalue`, `v_tax_posting`, `fn_period_movements`, `fn_fx_exposure`, `fn_assert_period_accepts`, `fn_entity_seq_high_water` (b 11.1) |
| `V19_7__ledger_r2c.sql` | ledger | R2c | `fn_open_items_as_of` only (R1 V10/V11 already have `v_fx_rate`, `v_business_event` with payload, `business_event_source_idx`; c 2.0, D39) |
| `V19_9__ledger_r3.sql` | ledger | R3 | `v_numbering_lag` (3 15.5) |
| `V24_3` | postingrules | R2a | not created: R1 installs rulesets from resources (a 2.9, D3) |
| `V24_5__postingrules_r2b.sql` | postingrules | R2b | simulation columns, guard (b 11.2) |
| `V24_7` | postingrules | R2c | not created: R1's `country_pack` has no CHECK (c 2.0) |
| `V39_3__commerce_r2a.sql` | commerce | R2a | `customer_refund` (clone 3950), guard, `v_customer_refund` |
| `V39_5__commerce_r2b.sql` | commerce | R2b | `fn_sku_costs_at`, `fn_goods_in_transit` |
| `V39_7__commerce_r2c.sql` | commerce | R2c | `sales_order` payments/instrument/region/platform invoice, `product_cost` LANDED inputs and `source` += LANDED (tie-break is R1's `revision`, no `seq`), views, `fn_unit_cost`, `v_issued_document_ref`; does not touch `fn_sku_costs_at` (4.5) |
| `V49_3__intake_r2a.sql` | intake | R2a | oracle method `COMPUTED`; kinds unchanged (R1 V40 already has the 15 PRODUCT kinds) |
| `V49_5__intake_r2b.sql` | intake | R2b | format CAMT053 |
| `V49_7` | intake | R2c | not created (R1 V40 already has the 15 kinds) |
| `V49_9__intake_r3.sql` | intake | R3 | template-draft columns (3 4.6) |
| `V59_3__settlement_r2a.sql` | settlement | R2a | OWN_RIDERS, contract kind CHECK = full list |
| `V59_7__settlement_r2c.sql` | settlement | R2c | new kinds, `settlement_line` columns, `v_order_charge`, `fn_estimate_fees`, `v_contract_schedule` |
| `V69_3__banking_r2a.sql` | banking | R2a | `money_account` kinds/columns incl. `cash_balance_minor` (3.2), `bank_line` coding, CODED rule category. **No `cash_count` table, no clone 6950.** |
| `V69_7` | banking | R2c | not created: treasury reads R1's `banking.v_money_account_position` |
| `V69_9__banking_r3.sql` | banking | R3 | `bank_line.ai_suggestion jsonb` + view columns (3.3, replaces `match_suggestion`) |
| `V79_7__disputes_r2c.sql` | disputes | R2c | `recovery.posted_by` only (R1 V70 already lists GATEWAY_FEE_MISMATCH, CHARGEBACK) |
| `V89_3__reporting_r2a.sql` | reporting | R2a | `v_courier_scorecard`, `v_leakage`, `v_courier_balance_tieout` |
| `V89_5__reporting_r2b.sql` | reporting | R2b | financial-statement function and view (b 11.8) |
| `V89_9__reporting_r3.sql`, `V99_9__seed_r3.sql` | reporting, seed | R3 | only if needed (3 2.1); no table |
| `V100__payables_schema.sql` | payables | R2a | bill, bill_line, payment_run, payment (with `allocations jsonb`, 3.2), fences |
| `V101__payables_guards.sql` | payables | R2a | state, SoD, totals, immutability, allocation triggers |
| `V102__payables_views.sql` | payables | R2a | views incl. `v_payment_allocation` over the JSON, `v_cash_expectation` |
| `V103__payables_clone.sql` | payables | R2a | clone steps 10000-10030 |
| `V104__payables_build.sql` | payables | R2a | vouchers, attachments, external settlements, `v_cash_expectation` |
| `V105__payables_review_fixes.sql` | payables | R2a | review: evidence may change the VAT treatment before approval, APPROVED payments can be cancelled, bill totals count an allocation once |
| V106-V119 | payables | free | |
| `V120__tax_e_invoice_document.sql` | tax | R2a | the table, all columns of 4.1, clone 12000 |
| `V121__tax_r2a_codes.sql` | tax | R2a | WITHHOLDING kind, EG WHT codes, EG-OUT-OF-SCOPE |
| V122-V124 | tax | free (R2a reserve) | |
| `V125__tax_documents_shared.sql` | tax | R2b | no-op fallback (M5) + order-reference index |
| `V126__tax_vat_return.sql` | tax | R2b | `vat_return`, clone 12100 |
| `V127__tax_r2b_contract.sql` | tax | R2b | views/functions incl. `v_cash_expectation` |
| `V128__tax_ksa_evidence.sql` | tax | R2c | KSA codes, evidence indexes (columns are in V120, 4.1) |
| V129 | tax | free | |
| `V130__close_schema.sql`, `V131__close_contract.sql` | close | R2b | close_task (13000), recurring_journal (13010) |
| `V140__treasury.sql` | treasury | R2c | forecast_run (14000) |
| `V150__profit.sql` | profitability | R2c | order_margin (15000) |
| `V160__platform_r2a_auth.sql` | platform | R2a | auth, step-up, approvals (line manager, RETURN, reminders), delegation. **No `balance_guard`.** |
| `V161__platform_r2a_bank_accounts.sql` | platform | R2a | `party_bank_account`, guard, fence, clone **195** |
| `V162__platform_r2a_seed.sql` | platform | R2a | personas 11-12, grants, R2a parties, policies 201-208, ETA_MOCK |
| V163 | platform | free (R2a reserve) | |
| `V164__platform_r2b.sql`, `V165__platform_r2b_seed.sql` | platform | R2b | `tenant.scenario`, audit chain columns, `platform_promote_to_seed`; policies 301-305 |
| `V166__platform_r3_ai.sql` | platform | R3 | `platform_set_ai_enabled` (3 15.1) |
| V167 | platform | free | |
| `V168__platform_r2c.sql`, `V169__platform_seed_ksa.sql` | platform | R2c | connector kind pattern; KSA calendar, SA01, parties c01-c0d, policies c01-c14, SALLA_MOCK, FX_MOCK |
| `V170__ai.sql`, `V171__ai_views.sql`, `V172__ai_spend.sql`, `V173__ai_budget.sql` | ai | R3 | 3 3.10 |

No collision: every slot has one file. r2a 2.1's remark that R2c takes the top whole numbers is stale (c G11).

---

## 2. Code and id blocks

### 2.1 SQLSTATEs

| Block | Owner | Used |
|---|---|---|
| MZ001-MZ009 | R1 | all (MZ004 segregation_of_duties, MZ008 immutable, MZ009 allocation_exceeds_open_amount) |
| MZ010-MZ019 | R2a | MZ010 invalid_transition, MZ011 document_totals_mismatch, MZ012 bank_account_not_active |
| MZ020-MZ029 | R2b | MZ021 tax_return_out_of_order, MZ022 tax_return_locked, MZ023 ruleset_effective_date, MZ024 close_task_transition_refused (MZ020 unused) |
| MZ030-MZ039 | R2c | MZ030 allocation_not_balanced, MZ031 forecast_snapshot_invalid, MZ032 payment_entry_invalid |
| MZ040-MZ049 | R3 | none used |

### 2.2 Seeded ids (`00000000-0000-0000-TTTT-NNNNNNNNNNNN`)

| Kind (TTTT) | R1 | R2a | R2b | R2c | R3 |
|---|---|---|---|---|---|
| tenant (0000) | 001 SEED `going-live` | | 002 SEED `month-end` | | |
| calendar (0001) | 001 EG | | | 002 KSA | |
| user (0002) | 01-10 | 11 Salma (employee), 12 Hany (supplier) | none | 13-19 reserved, none used | none |
| role grant (0003) | 01-07 | 08, 09, 11, 12 portal persona grants (R1's per-persona `NN`, a A9); 201 delegation | | | |
| entity (0004) | 001 EG01 | | | 002 SA01 | |
| party (0005) | 01-41 | 2xx | 3xx reserved | c01-c0d | |
| approval policy (0006) | 1-7 | 201-208 (one per R2a subject) | 301-305 | c01-c07 SA01 copies of 1-7; **c08-c0f SA01 copies of 201-208; c10-c14 SA01 copies of 301-305** (SAR amounts, V169) | |
| connector (0007) | R1 V7 rows | 201 ETA_MOCK | | c01 SALLA_MOCK, c02 FX_MOCK | |

r2b's references to R2c policies `...011`-`017` are stale: R2c uses c01-c14 (c G11). SA01 needs R2a subject policies for
its bills (c G5, tour step 5), hence c08-c0f.

### 2.3 Clone ordinals

| Module | Ordinals | Rows |
|---|---|---|
| platform | 0-999 | R1 0-190, 900; **195 `party_bank_account`** (after `document` 190 because of the letter FK; r2a's 16000 breaks the platform 0-999 rule); no 16010 (no balance_guard) |
| commerce | 3000-3999 | 3950 `customer_refund` (before payables, payments reference refunds) |
| banking | 6000-6999 | none new (no 6950) |
| payables | 10000-10099 | 10000 bill, 10010 bill_line, 10020 payment_run, 10030 payment (allocations inside) |
| tax R2 | 12000-12199 | 12000 e_invoice_document (one function, copies every column of 4.1), 12100 vat_return |
| close | 13000-13099 | 13000 close_task, 13010 recurring_journal |
| treasury | 14000 | forecast_run |
| profit | 15000 | order_margin |
| ai | none | not cloned (3 D27) |

---

## 3. Tables: exactly the 12

### 3.1 R2 base tables (PRODUCT 10.2)

platform `party_bank_account`; commerce `customer_refund`; payables `bill`, `bill_line`, `payment_run`, `payment`; tax
`vat_return`, `e_invoice_document`; treasury `forecast_run`; profit `order_margin`; close `close_task`,
`recurring_journal`. Twelve. R3: `ai.ai_call`, `ai.ai_trace_event`. Two. **No SPEC §14 table row is needed.**

### 3.2 Extra tables in the specs, removed

| Spec table | Replaced by | Reason | Change in |
|---|---|---|---|
| `public.balance_guard` (a 2.2, D10) | Column `banking.money_account.cash_balance_minor bigint not null default 0`, `CONSTRAINT money_account_cash_non_negative CHECK (kind <> 'CASH_BOX' or cash_balance_minor >= 0)`. Moves go through platform API `platform.BalanceGuards.move(entityId, key, deltaMinor, currency, reference)`, which dispatches by key prefix to a platform SPI `BalanceGuardProvider` implemented by banking for `CASHBOX:{code}`; same transaction, row lock on the money account. Problem: constraint -> 409 `/problems/insufficient-balance`, code `insufficient_cash`, member `guardKey`. Only `CASHBOX:` exists in R2. | Budget; platform SPIs are SPEC 4.1's sanctioned way to break the payables -> banking call; the balance lives with the account it guards. | a 2.2, 2.7, 2.10, 3 (`v_money_account.cash_balance_minor` reads the column), D10 |
| `banking.cash_count` (a 2.7, 7.6) | A cash count **is** a CASH_COUNT statement of the cash-box money account (PRODUCT 10.2): submitted through R1 `POST /api/import-files` (kind CASH_COUNT, built-in ACTIVE template, the form posts a generated CSV `denominationMinor,quantity` plus `countedAt`); header JSON of `intake.statement` keeps denominations and counted; banking computes book and variance under the cash-box row lock and stores them in the CASH_VARIANCE request payload (balanced count: book = counted, variance 0; a A5); `banking.v_cash_count` is a view over `intake.v_statement`, the account and the request. CASH_VARIANCE approval `subject_id` = statement id; number = `statement_ref` `CNT-{entityCode}-{yyyy}-{seq:6}`. | Budget; reuse rule. | a 2.7, 3, 6 (K1, K2), 7.6 |
| `payables.payment_allocation` (a 2.4, D15) | Column `payables.payment.allocations jsonb not null default '[]'` = `[{billId, openItemKey, accountKey, amountMinor, discountMinor, whtMinor, whtBaseMinor, whtTaxCode}]`, validated by trigger `payment_allocations_check` (shape, sums = payment amount, MZ009 against open amounts with bills locked `FOR UPDATE` in id order). `payables.v_payment_allocation` keeps its columns via `jsonb_to_recordset`. | Budget; "allocations are typed JSON columns". | a 2.4, 3, D15 |
| `banking.match_suggestion` (3 5.6) | `banking.bank_line.ai_suggestion jsonb null` (latest suggestion with state VALID/REJECTED/NONE/FALLBACK/SUPERSEDED, validator result, correlation id); history = `ai.ai_trace_event`. | AI table budget is 2; rejected suggestions stay inspectable after reload. | 3 5.6, 16 |

New columns, views and functions elsewhere are fine and need no row.

---

## 4. Shared tables, views, keys and seams

### 4.1 `tax.e_invoice_document` (one column list, created complete by R2a's V120)

Base columns exactly as r2a 2.5. Added in V120 (not in later files), all nullable unless stated:

| Column | From | Rule |
|---|---|---|
| `source_format` | R2c | `ETA_JSON`, `UBL_2_1`, `QR_TLV`, `RECEIPT_CSV`; not null default `ETA_JSON` |
| `type_code`, `invoice_subtype` | R2c | UBL `InvoiceTypeCode` and its `name` |
| `consignment_ref` | R2c | `^CN-[A-Z]{2}-\d{4}-\d{3}$` |
| `qr_text`, `qr_fields jsonb` | R2c | Base64 TLV, decoded tags |
| `checks jsonb not null default '[]'` | R2c | `[{code, outcome, expected, actual}]` |
| `evidence_status` | R2c | VALID, VALID_WITH_WARNINGS, MISMATCH, INVALID; null for EG rows |
| `sha256_hex` | R2c | dedupe per entity |

R2b adds no column (r2b 2.3: SENT rows use `order_reference*`, `import_statement_id`, already base). Values: `direction`
RECEIVED/SENT; `source` ETA_SYNC, RECEIPT_CSV, UPLOAD; `country_pack` EG/KSA. Keys: `e_invoice_document_uuid_key`,
plus R2c's `e_invoice_document_ksa_number_key`, both -> 409 `duplicate_document` (R2a's mapping). Immutability trigger
checks base columns only. r2b 2.3 must use these names (no older names). Change in: a 2.5, b 2.3, c 2.4.

### 4.2 One e-invoice list path

`GET /api/e-invoices` (R2a, TAX lane). Filters `direction`, `source`, `countryPack`, `status`, `evidenceStatus`,
`issuedFrom/To`, `counterpartyPartyId`, `id` (single full row: no detail endpoint). r2b's `/api/e-invoice-documents`
(T10) is dropped. Change in: a 6 T1/T2, b 6.3, c 6.3.

### 4.3 Portal registry and fence

| Decision | Change in |
|---|---|
| One mechanism: R2a's V9_3 makes `platform_enable_rls` deny portal principals by default; a table is portal-readable only through `platform_enable_portal_fence(tbl, party_column, user_column, include_team default false)` (mode FENCE) or `platform_enable_portal_reference(tbl)` (mode REFERENCE), both recorded in R1 V8's `platform_portal_table(schema_name, table_name, party_column, user_column)` plus V9_3's `mode`, `include_team` (its column CHECK relaxed for REFERENCE rows). | a 2.3 |
| R2b and R2c **drop** their `platform_enable_portal_fence(t, null, null)` calls (c D36, b 0): V9_3 runs before every R2 table, so they are DENY already. | b 0, c 2.12, D36 |
| Portal-readable in R2: FENCE `payables.bill`, `bill_line`, `payment` (party), `public.party_bank_account` (party), `approval_request`/`approval_decision`/`document` (party, team for line managers), plus the rows the portal endpoints need (a 2.3, A3): `party`, `app_user`, `idempotency_key`, `audit_event`, `ledger.posting`, `ledger.open_item` (party); REFERENCE `tax.tax_code`, `ledger.account` and the R1 platform reference tables. Everything else DENY. `PrincipalIsolationIT` asserts every R2/R3 relation. | a 2.3 |
| R1's V8 landed the registry and helpers with the names above (a N1 settled). | a N1 |

### 4.4 Ledger seams

| Item | Decision | Owner | Change in |
|---|---|---|---|
| Tax tags | `ledger.posting.tax_role`, `tax_key` (V19_5); R2a's rules carry them from the start (R2b's tag list, b 4.3) instead of being re-tagged later. | R2b defines, R2a rules use | a 4.2, b 4.3 |
| `ledger.v_tax_posting` | R2b's view; the only tax read path for VAT/WHT returns. | R2b | b 3 |
| `journal.entity_seq`, `LedgerNumbering.numberNow`, `fn_entity_seq_high_water` | R2b only; R2a and R2c do not read them. | R2b | b 11.1 |
| `ledger.Periods` API | R2b; `fn_assert_period_accepts` is called by every poster, so R2a's bill and payment postings are refused in closed periods through the R1 posting service (no payables change). | R2b | b 11.1 |
| `posting.party_id`, `open_item.functional_balance_minor` | R2a (V19_3); R2c's treasury reads `party_id` for the provider. | R2a | a 2.9, c 5.5 |
| Open-item prefixes | R1: SHIPMENT, REMIT, PROVIDER_AP, OVERPAY, FEEINV, XFER. R2a: ADV, SUPADV, PAY, BILL, EMP, REFUND, PAYROLL, SI, SALTAX, EVID. R2b: TAX, TAXREF, WHT. R2c: WALLET, PAYOUT, PSPTX, DEPOSIT, RESERVE, CHARGEBACK. All in `OpenItemKeys` (one file, LED lane). No duplicates. | LED | a, b, c |
| `ledger.EventsPosted` | R2c record in ledger API package; posting worker enqueues `profitability.events-posted`; event list includes R2a's BillApproved, CreditNoteApproved, BillVoided. | R2c | c 5 |

### 4.5 Other cross-module contracts

| Item | Decision | Change in |
|---|---|---|
| `tax.v_cash_expectation` keys | `VAT:{entityCode}:{periodCode}`, `WHT:{entityCode}:{periodCode}`; `periodCode` = `yyyy-mm` (EG monthly VAT), `yyyy-Qn` (WHT, KSA VAT). r2c's `WHT:{entityCode}:{yyyy-mm}` is wrong. | b 3, c 3.1, G6 |
| Double counting | Both `payables.v_cash_expectation` and `tax.v_cash_expectation` carry `reference` = the open-item key (`TAX:{authority}:{period}`, `WHT:...`); treasury keeps the payables row when both exist. | a 3, b 3, c 5.5 |
| `commerce.v_product_cost` / `fn_sku_costs_at` | Per SKU and date: R1's `v_product_cost` already keeps the highest `revision` per `(product, effective_from)`; a LANDED row takes the next revision, so a same-day LANDED row wins. V39_5's `fn_sku_costs_at` reads `v_product_cost` with the greatest `effective_from <= date`; V39_7 does not re-create it. No `seq` column. | b 3.5, c 2.5, G7 |
| STOCK_SNAPSHOT line | `{sku, location, qtyOnHand}` (R2b's template); R2c reads it. | b 3.5, c 5.3 |
| `commerce.v_issued_document_ref` | R2c view; R2b's output-coverage engine reads it as the KSA source (no stand-in needed in the merged build). | b 4.x coverage, c G8 |
| G1 draft bill from UBL | R2a's `payables.create-draft-bill` accepts `sourceFormat` ETA_JSON and UBL_2_1; copies `consignmentRef`, line `sku`, `costComponent`, `taxCode`; `bill.source` CHECK = `MANUAL, ETA, UBL, PORTAL, PAYROLL` (full list). | a 5.1, 2.4 |
| G2 bill columns | `payables.v_bill` has `consignment_ref`; `v_bill_line` has `sku`, `cost_component`; bill form shows them for KSA entities. | a 2.4, 3, 8 |
| G4 gateway refund | `customer_refund.method` = `TRANSFER, STORE_CREDIT, ORIGINAL_PAYMENT`; ORIGINAL_PAYMENT makes no payment and `RefundApproved` credits `GATEWAY_CLEARING [PSPTX:{providerCode}:{refundTransactionRef}]`. R2a adds the value and rule; no seed case. | a 2.6, 4.2 |
| G5 dated SA01 bills | Seed builder uses R2a's `PayablesSeed.createApproved(bill, approvedOn)` under `SeedClock.at(date)` (a 11 AppClock). | a 9, c 9.3 |
| G10 report lines | R2b assigns `report_line`/`revalue` for every account of 5 (incl. R2c's) in the one chart resource. | b 4.1 |
| `tax.TaxPaymentRequest` | R2a record, R2b's members (a N5). | a, b |
| Rush job reads | `platform_audit_chain_verify()` (R2b) and `ledger.v_numbering_lag` (R3 V19_9). | 3 9 |
| BACKTEST creator (3 15.5) | `treasury.ForecastRuns.queueBacktest(entityId, LocalDate sunday)` in treasury API; R2c builds it, the seed calls it. | c 5.5, 3 15.5 |

---

## 5. Chart of accounts after R2c (EG chart; SA01 uses the same codes, c D4)

Header rows (no key, not postable): 1000, 1100, 2000, 3000, 3950, 4000, 5000, 5200 (R1); **1500** Fixed assets (R2b),
**2400** Accruals and payroll, **6000** Operating expenses, 6200, 6300, 6400, 6500, **7000** Other income (R2a),
**5600** Platform, gateway and marketplace fees (R2c). Parent = nearest header below the code's thousand/hundred.

| Code | System key | Type | Control prefix | Owner |
|---|---|---|---|---|
| 1110 | (EG01 PCB-EGP; SA01 NNB-SAR) | ASSET | | R1 / R2c |
| 1120 | (DTB-EGP) | ASSET | | R1 |
| **1130** | (EG01 ALX-EGP bank) | ASSET | | R2c |
| **1140** | (EG01 CASH-HO cash box; r2a's 1130 moves here) | ASSET | | R2a |
| 1150 | TRANSFERS_IN_TRANSIT | ASSET | XFER | R1 |
| 1200 | CASH_AT_COURIER | ASSET | SHIPMENT | R1 |
| 1210 | REMITTANCE_IN_TRANSIT | ASSET | REMIT | R1 |
| 1220 | PAYOUT_IN_TRANSIT | ASSET | PAYOUT | R2c |
| 1230 | GATEWAY_CLEARING | ASSET | PSPTX | R2c |
| 1240 | PLATFORM_WALLET | ASSET | WALLET | R2c |
| 1250 | EMPLOYEE_ADVANCES | ASSET | ADV | R2a |
| 1260 | SUPPLIER_ADVANCES | ASSET | SUPADV | R2a |
| 1270 | MARKETPLACE_RESERVE | ASSET | RESERVE | R2c |
| 1280 | CHARGEBACKS_IN_DISPUTE | ASSET | CHARGEBACK | R2c |
| 1300 | INVENTORY | ASSET | | R1 |
| 1400 | INPUT_VAT | ASSET | | R1 |
| 1410 | INPUT_VAT_PENDING | ASSET | FEEINV, EVID | R1 (EVID R2a) |
| 1430 | INPUT_VAT_RC | ASSET | | R2a (first poster; R2b sets report line) |
| 1440 | VAT_REFUNDABLE | ASSET | TAXREF | R2b |
| 1510 | EQUIPMENT | ASSET | | R2b |
| 1519 | ACCUMULATED_DEPRECIATION | ASSET (credit) | | R2b |
| 1900 | SUSPENSE | ASSET | | R1 |
| 2050 | PAYMENTS_IN_TRANSIT | LIABILITY | PAY | R2a |
| 2100 | PROVIDER_PAYABLE | LIABILITY | PROVIDER_AP, OVERPAY | R1 |
| 2110 | ACCOUNTS_PAYABLE | LIABILITY | BILL | R2a |
| 2120 | EMPLOYEE_PAYABLES | LIABILITY | EMP | R2a |
| 2130 | REFUNDS_PAYABLE | LIABILITY | REFUND | R2a |
| 2140 | STORE_CREDIT | LIABILITY | | R2a |
| 2160 | (EG01 CARD-EGP company card payable) | LIABILITY | | R2a |
| 2200 | OUTPUT_VAT | LIABILITY | | R1 |
| 2210 | REVERSE_CHARGE_VAT | LIABILITY | | R1 |
| 2220 | OUTPUT_VAT_RC | LIABILITY | | R2a (first poster) |
| 2250 | VAT_PAYABLE | LIABILITY | TAX | R2b |
| 2260 | WHT_PAYABLE | LIABILITY | | R2a (first poster) |
| 2270 | WHT_DUE | LIABILITY | WHT | R2b |
| 2300 | CUSTOMER_DEPOSITS | LIABILITY | | R1 |
| 2310 | CUSTOMER_PREPAYMENTS | LIABILITY | DEPOSIT | R2c |
| 2410 | ACCRUED_EXPENSES | LIABILITY | | R2b |
| 2420 | ACCRUED_COURIER_FEES | LIABILITY | | R2b |
| 2430 | PAYROLL_PAYABLE | LIABILITY | PAYROLL | R2a |
| 2440 | SOCIAL_INSURANCE_PAYABLE | LIABILITY | SI | R2a |
| 2450 | SALARY_TAX_PAYABLE | LIABILITY | SALTAX | R2a |
| 3100 | SHARE_CAPITAL | EQUITY | | R2b |
| 3200 | RETAINED_EARNINGS | EQUITY | | R2b |
| 3900 | OPENING_BALANCE_CLEARING | EQUITY | | R1 |
| 3910 | SOR_CLEARING | EQUITY | | R1 |
| 3951, 3952 | CURRENCY_EXCHANGE_EGP, _USD | EQUITY | | R1 (SA01 adds 3953 CURRENCY_EXCHANGE_SAR only if a SAR/EGP trade appears; none in R2) |
| 4100 | SALES | INCOME | | R1 |
| 4150 | SALES_RETURNS | INCOME (debit) | | R1 |
| 4200 | SHIPPING_INCOME | INCOME | | R1 |
| 4300 | REFUSAL_FEE_INCOME | INCOME | | R1 |
| 4400 | MARKETPLACE_REIMBURSEMENTS | INCOME | | R2c |
| 5100 | COGS | EXPENSE | | R1 |
| 5210-5260 | COURIER_FEES_* | EXPENSE | | R1 |
| 5300 | BANK_CHARGES | EXPENSE | | R1 |
| 5400 | COD_LOSSES | EXPENSE | | R1 |
| 5610-5650 | PLATFORM_FEES, MARKETPLACE_FEES, GATEWAY_FEES, CHARGEBACK_FEES, CHARGEBACK_LOSSES | EXPENSE | | R2c |
| 5910, 5920, 5930 | FX_ROUNDING, REALIZED_FX, UNREALIZED_FX | EXPENSE | | R1 |
| 6210, 6220 | RENT_EXPENSE, SOFTWARE_SUBSCRIPTIONS | EXPENSE | | R2a (first poster) |
| 6230, 6240 | DEPRECIATION_EXPENSE, INVENTORY_SHRINKAGE | EXPENSE | | R2b |
| 6310, 6320 | SALARIES, EMPLOYER_SOCIAL_INSURANCE | EXPENSE | | R2a |
| 6410-6470 | PACKAGING_SUPPLIES, MARKETING_ADS, PRINTING, TRAVEL_LOCAL, MEALS, OFFICE_SUPPLIES, PROFESSIONAL_FEES | EXPENSE | | R2a |
| 6510, 6520 | NON_RECOVERABLE_VAT, CASH_OVER_SHORT | EXPENSE | | R2a |
| 7130 | PURCHASE_DISCOUNTS | INCOME | | R2a |

R1 codes verified against `SystemAccounts.java` and ledger.md 5. Collision fixed: **cash box CASH-HO = 1140** (r2a
2.7, 9; r2b 11 "seed 1130" -> 1140). One chart resource file per country pack (R1's name pattern `ledger/chart-<pack>.json`: `ledger/chart-eg.json`, `ledger/chart-ksa.json`) owned
by the LED lane; all rows written once in the contracts phase.

---

## 6. Platform additions merged (one owner: contracts phase, then PLAT lane)

### 6.1 Permissions (`*` = `isApproval()`; money permissions `isMoney()` per r2a)

| Permission | Module | Milestone | Roles |
|---|---|---|---|
| payables:read | payables | R2a | owner, FM, accountant, analyst, treasurer, auditor |
| tax:read | tax | R2a (b, c same row) | owner, FM, accountant, analyst, treasurer, auditor |
| tax:prepare | tax | R2a (widened by R2b, used by R2c E5) | FM, accountant |
| tax:lock | tax | R2b | FM |
| vendors:manage, bankaccounts:verify | platform | R2a | FM, accountant |
| bankaccounts:approve * | platform | R2a | owner |
| bills:manage, runs:prepare, banklines:code, refunds:request | payables/banking/commerce | R2a | FM, accountant |
| bills:approve *, spend:approve *, runs:approve *, cashvariance:approve *, refunds:approve * | | R2a | FM |
| payments:release | payables | R2a | FM, treasurer |
| payments:manage | payables | R2a | FM, accountant, treasurer |
| cash:manage, refunds:pay | payables/banking | R2a | treasurer |
| portal:spend / portal:supplier | portal | R2a | employee / supplier |
| close:read | close | R2b | owner, FM, accountant, analyst, treasurer, auditor |
| close:prepare | close | R2b | FM, accountant |
| close:close, periods:reopen, rules:author | | R2b | FM |
| journals:create | ledger | R2b | FM, accountant |
| journals:approve * | ledger | R2b | FM |
| treasury:read | treasury | R2c | owner, FM, accountant, analyst, treasurer, auditor |
| profitability:read | profitability | R2c | owner, FM, accountant, analyst, auditor |
| ai:read | ai | R3 | all seven back-office roles |

Roles: R1's seven + `employee`, `supplier` (portal app). `Permission.MODULES` += payables, portal, close, treasury,
profitability (R2), ai (R3). Identical wire names merge (tax:read/tax:prepare defined once).

### 6.2 Approval subject types and step-up

`ApprovalSubjectTypes` += BILL, EXPENSE_CLAIM, ADVANCE, PAYMENT_RUN, PAYMENT, BANK_ACCOUNT, REFUND, CASH_VARIANCE (R2a);
MANUAL_JOURNAL, INVENTORY_TRUE_UP, CLOSE_WAIVER, PERIOD_REOPEN, RULESET_ACTIVATION (R2b). R2c, R3: none (chargebacks use
R1 WRITE_OFF). Every decision goes through R1 `POST /api/approval-requests/{id}/decisions` (portal principals included,
see 7.3). BANK_ACCOUNT level 1 is the **VERIFY** level (permission `bankaccounts:verify`, decision carries
`{callBackNumber, calledAt}` evidence), level 2 owner approval: this replaces r2a P12.

Step-up (`StepUp.require(5 min)`, 403 `step_up_required`, member `maxAgeSeconds` 300; check order per r2a 6):
payment-run transition to RELEASED; owner decision on BANK_ACCOUNT; decision on ROLE_GRANT carrying a money permission;
PERIOD_REOPEN decision; any policy with `"stepUp": true`. Nothing else.

### 6.3 SqlStateProblems (one `Map.ofEntries`)

MZ010-MZ012 + r2a 2.10 constraints (with `money_account_cash_non_negative` -> `insufficient_cash` replacing
`balance_guard_non_negative`); MZ021-MZ024 + r2b 2.6 constraints; MZ030-MZ032 + r2c 6.5 constraints
(`e_invoice_document_*_key` -> `duplicate_document`).

### 6.4 Web: nav, folders, landing, tours helper

| Item | Decision | Change in |
|---|---|---|
| Nav sections | R1 sections + `payables` (R2a) + `close` "Close and tax" (R2b). Treasury in `banking`, profitability in `reports`, KSA e-invoices in `close`, AI usage (`/app/ai`, `data-ai-admin`) in R1's admin/settings section. | a 8, b 8, c 8.1, 3 3.12 |
| Feature folders | R2a `payables`, `portal`, `refunds`, `scorecards`, `tax` (R2a's e-invoice list first); R2b `close`, `statements` (and its screens inside `tax`); R2c `treasury`, `profitability`; R3 `ai`. **KSA evidence lives in `features/tax` at route `e-invoices/ksa`** (one TAX lane owns `features/tax`; c D35 folder `einvoice-ksa` dropped). | c 8.1, D35 |
| Registration | Only the design lane edits `src/app/features.ts`, `src/i18n/catalog.ts`; entity switcher (c G9) and portal shell (`portalRoutes`, `portalNav`) are design-lane deliverables. | a 8, c G9 |
| Scenarios | Two: `going-live` (tenant 0001, 2026-12-02: R1 + R2a + R2b chart/policies + **R2c incl. SA01**) and `month-end` (tenant 0002, clone of going-live driven to 2026-12-07 by R2bSeedSteps). No separate KSA scenario: SA01 sits in going-live (r2b 9 table row already says R2c tours run there). | b 9, c 9 |
| Landing | Picker test ids `landing-scenario-going-live`, `landing-scenario-month-end`; label "Going live today (Egypt and KSA)". | b 8 |
| Helper | `openDemo(page, persona, { scenario = 'going-live' })` in `e2e/support`, E2E lane. | b 10 |

---

## 7. Endpoints and budgets (PRODUCT 10.3 R2 = 61, R3 = 5)

### 7.1 New R2 endpoints

| Module (budget) | # | Endpoint | Replaces |
|---|---|---|---|
| Platform (3) | 1 | `POST /api/auth/credentials` typed `{purpose: LOGIN (prod only) \| ENROL (invitation + TOTP confirm) \| STEP_UP}` | a P1, P2, P3, P4, P6 |
| | 2 | `PUT /api/parties/{id}` (create with `If-None-Match: *`, update with If-Match) | a P8, P9 |
| | 3 | `POST /api/parties/{id}/bank-accounts` typed `{op: PROPOSE \| STOP}`, multipart letter part | a P11, P15, P14 (letters) |
| Ledger (2) | 1 | `POST /api/journals` | b L1 |
| Posting rules (3) | 1 | `POST /api/posting-rulesets` | b P1 |
| | 2 | `PUT /api/posting-rulesets/{id}` | b P2 |
| | 3 | `POST /api/posting-rulesets/{id}/transitions` `{to: SIMULATED (periodId) \| PROPOSED (effectiveFrom, reason)}` | b P3, P4 |
| Commerce (3) | 1 | `GET /api/refunds` (full rows; `?id=`) | a C1, C2 |
| | 2 | `PUT /api/refunds/{id}` | a C3, C4 |
| | 3 | `POST /api/refunds/{id}/transitions` `{to: SUBMITTED \| CANCELLED}` | a C5, C6 |
| Banking (2) | 1 | `PUT /api/money-accounts/{id}` (create, update, close) | a K4 |
| | 2 | `POST /api/bank-lines/{id}/coding` | a K3 |
| Payables (16) | 1-4 | `GET /api/bills`, `GET /api/bills/{id}`, `PUT /api/bills/{id}` (multipart attachments), `POST /api/bills/{id}/transitions` `{to: SUBMITTED \| VOIDED \| ON_HOLD \| OFF_HOLD}` | a B1-B7 |
| | 5-8 | `GET /api/payment-runs`, `GET /api/payment-runs/{id}`, `PUT /api/payment-runs/{id}` (proposal + selection), `POST /api/payment-runs/{id}/transitions` `{to: SUBMITTED \| FILE_GENERATED \| RELEASED \| CANCELLED}` | a B8-B13, B15, B16 |
| | 9-12 | `GET /api/payments`, `GET /api/payments/{id}`, `POST /api/payments`, `POST /api/payments/{id}/events` `{type: PAID_CASH \| REMAINDER_RETURNED \| PRESENTED \| BOUNCED \| FAILED \| CANCELLED}` (cheques are issued by the run release and cleared by the bank match, a A1) | a B17-B22 |
| | 13 | `GET /api/payables/reports/{report}` (`ap-aging`, `advances-and-cash`, `withholding`) | a R4-R6 |
| Tax (8) | 1 | `GET /api/e-invoices` (4.2) | a T1, T2; b T10 |
| | 2 | `POST /api/e-invoices`: JSON `{action: "SYNC"}` -> 202; multipart `file` (UBL) or form `billId` + `qrText` (KSA evidence) | a T3; c E5 |
| | 3-6 | `GET /api/vat-returns`, `POST /api/vat-returns`, `GET /api/vat-returns/{id}` (+ `lines` page by `?box&taxCode&cursor`), `POST /api/vat-returns/{id}/transitions` | b T1-T5 |
| | 7 | `GET /api/tax-evidence?view=FEE_INVOICES\|OUTPUT_COVERAGE` | b T6, T8 |
| | 8 | `POST /api/tax-evidence/resolutions` typed `{kind: FEE_INVOICE_CONFIRM \| COVERAGE_RESOLUTION}` | b T7, T9 |
| Treasury (2) | 1-2 | `GET /api/treasury/cash-position`, `GET /api/treasury/forecast` | c E1, E2 |
| Profitability (2) | 1-2 | `GET /api/profitability/margins`, `GET /api/profitability/orders/{orderKey}` | c E3, E4 |
| Close (7) | 1-7 | b C1-C7 unchanged | |
| Reporting (4) | 1 | `GET /api/reports/financial-statements?statement=PL\|BS\|CF` | b R1-R3 |
| | 2 | `GET /api/reports/daily-flash` | b R4 |
| | 3 | `GET /api/reports/providers?view=SCORECARD\|LEAKAGE\|BALANCE_TIEOUT` | a R1-R3 |
| Portal (6) | 1 | `GET /api/portal/me` (profile, party, bank accounts, open balance) | a Q1, Q11 |
| | 2 | `GET /api/portal/spend` | a Q2 |
| | 3 | `GET /api/portal/bills` (`?view=statement` = statement of account) | a Q6, Q10 |
| | 4 | `GET /api/portal/payments` (advice = `documentId`) | a Q8, Q9 |
| | 5 | `POST /api/portal/requests` multipart typed `{kind: ADVANCE \| CLAIM \| BILL \| BANK_ACCOUNT}` | a Q3, Q4, Q7, Q12 |

Folded into R1 endpoints (no new path): a P5 -> `POST /api/role-grants` with `{email, displayName, role}` creates the
invited user; a P7 -> `GET /api/auth/me.demoAuthenticator` (demo mode only); a P10 -> `GET /api/parties?include=bankAccounts`;
a P12 -> decisions (6.2); a P13 -> `GET /api/approval-requests?subjectType=BANK_ACCOUNT`; a P14 -> multipart parts of the
owning command; a B14, Q9 -> `GET /api/documents/{id}/content` (portal-fenced by `document.party_id`); a K1 ->
`POST /api/import-files` kind CASH_COUNT; a K2 -> `GET /api/money-accounts?include=counts`; a Q5 -> R1 decisions
endpoint (portal principal, LINE_MANAGER level); b X1 -> `GET /api/audit-events` response `chain{...}`; b X2 ->
`PUT /api/entities/{id}/settings` `dailyFlash.recipientUserIds` (entity setting, `admin:settings`); c 6.3 rows
unchanged.

### 7.2 Counts

| Module | Budget | r2a | r2b | r2c | Total | Spare |
|---|---|---|---|---|---|---|
| Platform | 3 | 3 | 0 | 0 | 3 | 0 |
| Ledger | 2 | 0 | 1 | 0 | 1 | 1 |
| Posting rules | 3 | 0 | 3 | 0 | 3 | 0 |
| Commerce | 3 | 3 | 0 | 0 | 3 | 0 |
| Intake, Settlements, Disputes | 0, 2, 1 | 0 | 0 | 0 | 0 | 3 |
| Banking | 2 | 2 | 0 | 0 | 2 | 0 |
| Payables | 16 | 13 | 0 | 0 | 13 | 3 |
| Tax | 8 | 2 | 6 | 0 (shares #2) | 8 | 0 |
| Treasury, Profitability | 2, 2 | 0 | 0 | 4 | 4 | 0 |
| Close | 7 | 0 | 7 | 0 | 7 | 0 |
| Reporting | 4 | 1 | 2 | 0 | 3 | 1 |
| Portal | 6 | 5 | 0 | 0 | 5 | 1 |
| **R2 total** | **61** | **29** | **19** | **4** | **52** | 9 |

(Tax #1 and #2 count as R2a; r2c's E5 is a form of #2.) Spare slots are not pre-allocated; using one needs an entry here.

### 7.3 R3 (budget 5)

| # | Endpoint | Replaces |
|---|---|---|
| 1 | `PUT /api/ai/settings` | 3 3.11 |
| 2 | `GET /api/ai/calls` (`?correlationId=` adds the trace `{calls, events}`) | 3 3.11 calls + traces |
| 3 | `POST /api/import-files/{id}/template-draft` | 3 4.6 |
| 4 | `POST /api/bank-lines/suggest-matches` | 3 5.6 |
| 5 | `POST /api/demo/month-end-rush` | 3 9.3 POST |

Folded: `GET /api/ai/status` -> `GET /api/meta/ai` (signed-in and mode not off: `tenantEnabled`, `features`, `budget`;
under off exactly `{"mode":"off"}`); `GET /api/demo/month-end-rush` -> SSE `rush` + `GET /api/audit-events?action=demo.rush_completed`.

### 7.4 Ready-to-paste SPEC §14 rows

No budget deviation remains (tables 12 + 2, endpoints 52 <= 61 and 5 <= 5). Rows for the other recorded deviations:

| Document says | Build does | Why |
|---|---|---|
| PRODUCT 11 R2a: wallets (money-account kind WALLET) | Kind accepted, no seed, no screen; statements import as BANK kind | No PRODUCT tour step needs them (c D37) |
| PRODUCT R2c: re-issued wallet/payout/marketplace statements | Not posted; PUBLISHED with "manual journal needed" | No planted case (c D23) |
| SPEC 11 tour names | PRODUCT 11 names (8.1) | PRODUCT outranks SPEC |
| PRODUCT 7: daily-flash email subscription stored in user preferences | Entity setting `dailyFlash.recipientUserIds`, edited by an admin in settings | No platform endpoint left in PRODUCT 10.3 (7.1, b decision 27) |

---

## 8. Tours

### 8.1 Files and seeds

| File | Scenario (fresh sandbox each) | Stack |
|---|---|---|
| `e2e/tours/r1-cod-order-to-cash.spec.ts` | going-live | AI off |
| `e2e/tours/r2a-pay-and-spend.spec.ts` | going-live | AI off |
| `e2e/tours/r2b-tax-and-close.spec.ts` | month-end | AI off |
| `e2e/tours/r2c-cash-and-margin.spec.ts` | going-live | AI off |
| `e2e/tours/r3-smart-features-and-proof.spec.ts` | going-live (`@off` stack A, `@mock` stack B) | off / mock |

r3's `r3-smart-features.spec.ts` (3 11, D6, 16) is renamed (PRODUCT outranks SPEC 11). Seed build order (one build, one
seed version): R1 steps -> R2aSeedSteps -> R2b going-live part (chart rows, report lines, V165 policies) ->
R2cSeedSteps (SA01, channels, backtests) -> promote `going-live` -> clone -> R2bSeedSteps -> promote `month-end`. CI
order R1, R2a, R2b, R2c, R3 `@off` on stack A, then R3 `@mock` on stack B; each tour uses its own sandbox, so order
only matters for triage.

### 8.2 R1 tour assertions the R2 seed can break

| R1 tour assertion | Risk from R2 seed | Fix |
|---|---|---|
| `me.tenant.asOfDate` = 2026-12-02 | none on going-live | keep going-live at 2 Dec |
| `me.entities` contains EG01 | SA01 added | uses `toContain`: holds; primary entity stays EG01 |
| `/api/go-live` state `IMPORTED` (EG01) | R2 steps must not advance EG01 go-live | R2a/R2c steps post with EG01 at IMPORTED (posting is not gated on go-live in R1); SA01 go-live POSTED is a different entity |
| approvals row of the go-live request; claim-next in matching | R2 seeds add PENDING approvals and PROPOSED match groups | R2 seed leaves **no PROPOSED match group in EG01 money accounts PCB/DTB** and every R2 pending approval has a subject type R1 does not use; the R1 tour helper selects by id |
| cockpit cash at couriers = aging total; waterfall bands | prepaid orders (`#SB9001`-`#SB9180`, COD 0) and ALX payouts | computed both sides live; prepaid orders open no SHIPMENT item with COD 0; ALX is a new account (c D3) |
| Swift statement lines all known, no UNKNOWN_SHIPMENT | none (R1 files byte-identical) | R1 generator output hash test (c 9.2) |
| SOR rent line (R1 tests/labels) | EG01 in BOOKS: RENT rule CODED | R1 tests read entity mode (a O1); the R1 tour does not name it |
| export step (R1 13) | Books mode | `scope=SUBLEDGER` default keeps R1 output (b 6.5) |
| persona-count tests (`tests/platform.spec.ts`) | personas 11, 12 | assert by persona id, not count (R1 change, after gate) |

---

## 9. R1 changes needed (apply only after the R1 gate is green)

| R1 module | File or object | Change | Milestone |
|---|---|---|---|
| platform | `platform_enable_rls`, `platform_enable_portal_fence`, registry | V9_3 deny-by-default, FENCE/REFERENCE, include_team | R2a |
| platform | `Permission`, `Role`, `Permissions`, `RolesTest` | 6.1 | R2a, R2b, R2c, R3 |
| platform | `ApprovalSubjectTypes`, `OpenApproval`, `ApprovalSubjectHandler.onReturned`, policy parser | subjects, partyId/category, RETURN, LINE_MANAGER, stepUp, delegation caps | R2a, R2b |
| platform | `SqlStateProblems` | 6.3 | R2a, R2b, R2c |
| platform | session issuer, request binder | `aud`, `pty`, `sua`; `app.party_id`; portal audience | R2a |
| platform | `AuthController` / `GET /api/auth/me` | `entities[]` objects, `demoAuthenticator`, `tenant.aiEnabled` | R2a, R2c, R3 |
| platform | `POST /api/auth/demo-login`, `POST /api/demo/reset` | `scenario` | R2b |
| platform | `POST /api/role-grants` | email invitation | R2a |
| platform | `GET /api/parties` | `include=bankAccounts` | R2a |
| platform | `GET /api/audit-events` | `chain` block, `action` filter | R2b, R3 |
| platform | `PUT /api/entities/{id}/settings` | `mode`, close thresholds, `closeTemplate`, `exports.zohoBooks.accountMap`, `dailyFlash.recipientUserIds`, payables settings | R2a, R2b |
| platform | `AppClock` | `SeedClock.at(date)` | R2a |
| platform | `Documents` | kinds RECEIPT, INVOICE, PAYMENT_FILE; `party_id` | R2a |
| platform | `BalanceGuards` API + `BalanceGuardProvider` SPI | 3.2 | R2a |
| platform | `MetaController` `/api/meta/ai`, `platform.ai` (`AiMode`, `AiProperties`, `AiStatusProvider`, `AiModeGuard`) | R1 must land the package first (platform.md; not yet in code); R3: `AiStatus` gains nullable signed-in members (`tenantEnabled`, `features`, `budget`, `usage`, `mockPrefer`), `AiStatusProvider.status(UUID tenantId)` | R1, R3 |
| platform | `pom.xml` | bcprov (Argon2id) | R2a |
| ledger | posting service | `party_id`, functional balances, `fn_assert_period_accepts`, tax tags | R2a, R2b |
| ledger | `OpenItemKeys`, chart resources, `ChartOfAccounts.install` (idempotent, KSA) | 4.4, 5 | R2a, R2b, R2c |
| ledger | `GET /api/journals` | `late`, `originalPeriodId` | R2b |
| ledger | `GET /api/open-items` | `keyPrefix`, `itemKey` (if absent) | R2c |
| ledger | go-live importer | `WALLET:` on PLATFORM_WALLET | R2c |
| ledger | `FxRates.record` | if absent | R2c |
| postingrules | system ruleset resources | `r2a.json`, `r2b` tags, `r2c.json` loaded in name order; DSL PartyExpr, CARRYING | R2a, R2b, R2c |
| postingrules | posting worker | enqueue `profitability.events-posted` | R2c |
| postingrules | `posting_ruleset` | simulation columns | R2b |
| commerce | `WebhookProcessor` (Shopify) | `refunds/create`, `orders/paid` | R2a, R2c |
| commerce | new Salla processor, money journey, orders/products DTOs | c 6.3 | R2c |
| commerce | REFUND subject handler | RefundApproved | R2a |
| intake | kinds, routing, canonical lines, templates (CASH_COUNT, CARD, PAYROLL, BALANCE_REPORT, STOCK_SNAPSHOT, WALLET, PAYOUT, MARKETPLACE, AD_SPEND, ISSUED_DOCUMENTS), CAMT053 (no `intake.record-internal-statement`: cash counts go through `POST /api/import-files`, a A5) | R2 additions | R2a, R2b, R2c |
| settlement | `process-statement` | OWN_RIDERS, new kinds; `accrue-expected-fees` | R2a, R2b, R2c |
| banking | auto-match candidates and strategies | payables prefixes, `RUN-` token, PAYOUT_IN_TRANSIT, BANKED on `PAYOUT:` | R2a, R2c |
| banking | bank rules | CODED; RENT CODED in BOOKS | R2a |
| banking | match handlers | enqueue `payables.payments-matched/unmatched` | R2a |
| banking | `ReconcilePeriodHandler` | MATCHED -> RECONCILED | R2b |
| banking | `GET /api/bank-lines`, match groups | `aiSuggestion` (states VALID, REJECTED, NONE, FALLBACK, SUPERSEDED), `?leftover=true`; claim-next `?actorKind=` query parameter (no body); `GET /api/match-groups/{id}` `aiEvidence` read from R1's `match_group.evidence` (no new column) | R3 |
| disputes | handlers, evidence pack | CHARGEBACK, GATEWAY_FEE_MISMATCH, statement recovery | R2c |
| reporting | export SPI, `POST /api/exports` | ZOHO target, scope | R2b |
| reporting | `features/cockpit` | GroupCashTile mount (R2c); refetch on `ledger.posted` (R3) | R2c, R3 |
| reporting | `GET /api/reports/statement-of-account` | accepts SUPPLIER and EMPLOYEE parties (`payables:read`) | R2a |
| ledger | posting worker, `EventHub` | declared SSE topic `ledger` (`ledger:read`), event `ledger.posted {entityId, journals}` after commit | R3 |
| seed | builder | step classes and order of 8.1; seed version bump | R2a, R2b, R2c, R3 |
| e2e | `support/` | `openDemo` scenario option; persona-id assertions | R2b |

---

## 10. R2 build lane plan

### 10.1 Phases

| Phase | Who | Delivers | Exit |
|---|---|---|---|
| C (contracts, once for R2a+R2b+R2c) | integrator | every migration file of 1.2 with DDL, triggers, views and function signatures; job/event payload records; chart resources; Permission/Role/ApprovalSubjectTypes/SqlStateProblems/MODULES; OpenAPI for 7.1 + additive DTO fields, regenerated TS types; `SqlContractTest` rows; empty feature folders with route/message stubs | backend compiles, migrations apply fresh, `ApplicationModules.verify()`, `RowLevelSecurityIT`, `PrincipalIsolationIT` green |
| B (build, all lanes in parallel) | lanes of 10.2 | R2a scope first, then R2b, then R2c inside each lane | per-lane tests green via heavy.sh |
| G (gates) | integrator + E2E | seed build, tours in 8.1 order, ConcurrencyIT (r2a, r2b, r2c), SPEC updates | R2a, R2b, R2c tours green on one seed, R1 tour green |
| R3 | r3 2.1 lanes | after the R2 gate | R3 gate |

### 10.2 Lanes (owned paths; one owner per path; backend under `app/mizan/`, migrations as 1.2)

| Lane | Backend | Migrations | Web |
|---|---|---|---|
| PLAT | `platform/**` (auth, approvals, parties, bank accounts, portal fence, scenarios, audit chain, BalanceGuards) | V9_x, V160-V169 | `features/auth`, `users`, `approvals`, `settings`, `audit` |
| LED | `ledger/**`, `postingrules/**`, chart and rules resources | V19_x, V24_x | `features/ledger`, `postingrules`, `golive` |
| TAX | `tax/**` (e-invoices ETA+KSA, VAT/WHT returns, tie-outs, coverage) | V120-V129 | `features/tax` |
| PAY | `payables/**` incl. portal controllers `payables/portal/**` | V100-V119 | `features/payables`, `portal`, `refunds` (screen; refund backend is COM) |
| COM | `commerce/**`, `intake/**` | V39_x, V49_x | `features/commerce`, `intake` |
| OPS | `settlement/**`, `banking/**`, `disputes/**` | V59_x, V69_x, V79_x | `features/providers`, `banking`, `disputes` |
| CLS | `close/**` | V130-V139 | `features/close` |
| REP | `reporting/**` | V89_x | `features/reports`, `scorecards`, `statements`, `cockpit`, `exports` |
| TRE | `treasury/**` | V140-V149 | `features/treasury` (+ one mount line in cockpit, by REP) |
| PRF | `profitability/**` | V150-V159 | `features/profitability` |
| GEN | `seed/generator/r2a,r2b,r2c/**`, `seed/r2*/**`, builder registration | V99_x | `docs/spec/generator.md` appended sections |
| WEB-D | none | none | shell, kit, router, `src/lib/api`, `src/app/features.ts`, `src/i18n/catalog.ts`, nav, entity switcher, portal shell, landing picker |
| E2E | none | none | `e2e/tours/**`, `e2e/support/**`, CI tour matrix |

Shared files and their single owner: `Permission`, `Role`, `ApprovalSubjectTypes`, `SqlStateProblems`, OpenAPI spec,
`SqlContractTest`, `docs/SPEC.md` -> integrator (phase C/G); `OpenItemKeys`, chart and ruleset resources -> LED;
`features.ts`, `catalog.ts` -> WEB-D; seed builder registration -> GEN. Dependencies: B lanes code against phase C
records and test with upstream rows inserted directly (SPEC 4.1); GEN needs every lane merged; E2E needs GEN.
Heavy commands only through `bash /d/Freelance/_shared/heavy.sh`.

---

## 11. Open questions from the four specs

| Id | Question | Decision |
|---|---|---|
| a N1 | Portal registry names | 4.3: R1 P2 names win; V9_3 adapts |
| a N2, c G11, b 0 | SQLSTATE and slot blocks | 1.2, 2.1 |
| a N3, c G1-G3 | e-invoice names, draft bill, payables views | 4.1, 4.5 |
| a N4 | tax tags on R2a rules, T10 path | 4.4, 4.2 |
| a N5 | WHT codes, TaxPaymentRequest | as r2a (V121, record in tax API) |
| a N6 | `posting.document_date` | V19_3 adds it only if absent |
| a O1 | SOR rent rule in BOOKS | R2 seed RENT = CODED; R1 tests read mode (9) |
| a O2 | pain.001 XSD | **human**: download from the ISO 20022 catalogue; subset XSD until then |
| a O3 | table and endpoint counts | 3, 7 (no deviation) |
| a D25 | endpoint overrun | resolved by 7.1 |
| c G4 | ORIGINAL_PAYMENT refunds | 4.5 (R2a adds) |
| c G5 | dated SA01 bills, SAR policies | 4.5, 2.2 c08-c0f |
| c G6 | tax cash expectations | 4.5 keys |
| c G7, b 3.5 | product cost rule, STOCK_SNAPSHOT shape | 4.5 |
| c G8 | KSA coverage source | 4.5 |
| c G9 | entity switcher, registration | WEB-D (6.4) |
| c G10 | report lines for R2c accounts | R2b (4.5) |
| c G11 | tour names, tax budget, prepaid orders vs R1 tour | 8.1, 7.2, 8.2 |
| c D35 | `features/einvoice-ksa` | moved to `features/tax` (6.4) |
| c D36 | null-column fences | dropped (4.3) |
| c D37 | WALLET money accounts | no seed, no screen; SPEC §14 row (7.4) |
| 3 15.1.9 | Flyway after V170 | M4: fresh DB, point versions V49_9/V69_9 |
| 3 15.5 | BACKTEST creator | `treasury.ForecastRuns.queueBacktest` (4.5) |
| 3 15.8 | tours folder | `playwright.config.ts` already matches `tours/**/*.spec.ts`: no change |
| 3 16 | `match_suggestion`, 8 endpoints, tour name | 3.2, 7.3, 8.1 |
| 3 14 | human tasks (layouts, live key evals, prices, benchmarks, deploy, GIF) | **human**, unchanged |
| b X2 | per-user daily flash preferences | entity setting `dailyFlash.recipientUserIds` (admin-managed) |
