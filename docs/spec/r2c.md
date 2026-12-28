# R2c "cash and margin": milestone contract

> **What this is.** The build contract for milestone R2c (PRODUCT.md section 11, "R2c, cash and margin"; behaviour in
> PRODUCT sections 3, 4.1 "Platform wallets and marketplaces" and "Prepaid variant", 4.4 step 6 "Landed cost", 6, 7 and
> 10). It follows `docs/SPEC.md` exactly (money in minor units, business dates from `:today`, `JdbcClient` and no JPA in
> modules, problem+json, ADR-013 isolation, SPEC 1.2 and 4.1 cross-module rules) and `docs/spec/lanes.md` (lanes,
> heavy.sh, copy-back). Where PRODUCT is ambiguous the choice is recorded in section 15 ("Decisions"), numbered `D1`,
> `D2`, ... and cited inline.
>
> **Cross-milestone decisions.** `docs/spec/r2-integration.md` (cited "integration N") is the single source of truth
> for everything shared with R2a, R2b and R3: migration slots, id and SQLSTATE blocks, the chart of accounts, endpoint
> counts, the portal mechanism, scenarios, tours and lanes. Where this file and the integration file disagree, the
> integration file wins, except where the landed R1 code says otherwise (D39 lists those cases).
>
> **When it starts.** After the R1 gate is green, one contracts phase (integration 10.1, phase C) writes every R2a, R2b
> and R2c migration, record and OpenAPI entry. Then the module lanes build R2a, R2b and R2c scope in parallel.
> Section 14 lists what R2c needs from R2a and R2b, the stand-in each lane tests against, and what the integrator
> checks. R2c migrations may read R2a and R2b objects because all of them exist after phase C. The lanes still test
> with upstream rows inserted directly (SPEC 4.1).
>
> **Tour file.** `e2e/tours/r2c-cash-and-margin.spec.ts` (PRODUCT 11's name; SPEC 11's outline says
> `r2c-group-and-margins.spec.ts`, D1). It runs on the `going-live` scenario (integration 8.1).

## 0. Vocabulary and fixed names

| Name | Meaning |
|---|---|
| `EG01` | The R1 Egyptian entity "Sahra Botanicals Egypt (fictional)", BOOKS mode from R2 (R2a switches it), EGP, calendar `EG` |
| `SA01` | The new KSA entity "Sahra Botanicals Arabia (fictional)" / "صحراء بوتانيكالز العربية (شركة وهمية)", BOOKS mode, SAR, `Asia/Riyadh`, calendar `KSA`, country pack `KSA` (D2) |
| Business date | Unchanged: Wednesday **2 December 2026** for the tenant (both entities; Wednesday is a business day in both calendars) |
| `SALLA` | PLATFORM_WALLET provider "Salla-shaped platform wallet (mock provider)" on SA01; its carriers `FALCON` "Falcon Express KSA (fictional)" and `NAJM` "Najm Parcels (fictional)" |
| `SOUQLY` | MARKETPLACE provider "Souqly marketplace (noon-shaped mock, fictional)" on EG01 (D25) |
| `KEMETPAY` | GATEWAY provider "Kemet Pay card gateway (mock, fictional)" on EG01; `SAHL` "Sahl Instalments (BNPL mock, fictional)" is a second GATEWAY with its own payout layout |
| Money accounts | New `NNB-SAR` "Najd National Bank (fictional)" on SA01 (CSV statements) and `ALX-EGP` "Alexandria Merchant Bank (fictional)" on EG01 (CSV statements, opened 2026-11-02 with balance 0, D3) |
| Hop | One leg of a settlement chain: delivery (carrier holds cash) -> wallet credit or statement -> payout -> bank credit |
| Group currency | The tenant's primary entity's functional currency (EGP) |

Open-item key prefixes added by R2c (SPEC 4.3 rule: `PREFIX:` + a value with no spaces). Each gets a constant and a
builder in R1's `ledger.OpenItemKeys` (one file, LED lane, integration 4.4), plus a `controlAccountOf` case;
`{statementKey}` is always `OpenItemKeys.statementKey(providerCode, statementRef)`:

| Key | Account (system key) | Opened by | Cleared by |
|---|---|---|---|
| `WALLET:{providerCode}` | PLATFORM_WALLET | WalletStatementVerified credits | WalletStatementVerified fees and payouts |
| `PAYOUT:{providerCode}:{payoutRef}` | PAYOUT_IN_TRANSIT | WalletStatementVerified, PayoutVerified, MarketplaceStatementVerified (net > 0) | BankLineMatched |
| `PSPTX:{providerCode}:{transactionRef}` | GATEWAY_CLEARING | PaymentCaptured (debit), GatewayRefundIssued (credit side) | PayoutVerified, WalletStatementVerified (PAYMENT_CREDIT) |
| `DEPOSIT:{orderId}` | CUSTOMER_PREPAYMENTS | PaymentCaptured (credit side) | OrderDelivered (`prepaidMinor`), GatewayRefundIssued |
| `RESERVE:{statementKey}` | MARKETPLACE_RESERVE | MarketplaceStatementVerified (reserve held) | the statement that releases it |
| `CHARGEBACK:{providerCode}:{caseRef}` | CHARGEBACKS_IN_DISPUTE | PayoutVerified (CHARGEBACK line) | PayoutVerified (CHARGEBACK_REVERSAL) or WriteOffApproved (`receivableKey`) |
| `PROVIDER_AP:{statementKey}` (R1 prefix) | PROVIDER_PAYABLE | negative wallet, marketplace or payout statement | carry-forward line of a later statement, or a bank debit |

## 1. Scope

### 1.1 In scope

| # | Feature | Modules (owner of the code) | PRODUCT |
|---|---|---|---|
| S1 | KSA country pack: bilingual KSA chart (same system keys and codes as EG, D4), KSA tax codes (VAT 15%), KSA business calendar 2026-2027 (Friday-Saturday weekend, holidays marked "verify per client"), KSA system posting ruleset, SAR (2 decimals), entity `SA01` in BOOKS mode | ledger, postingrules, tax, platform data (seed) | 3 (module 9), 8.6, 11 R2c |
| S2 | ZATCA evidence for **received** documents: UBL 2.1 XML upload, XXE-safe parse, typed checks, a draft bill through the R2a draft-bill job; QR (TLV, Base64) decoding of Phase 1 tags 1-5 and presence of Phase 2 tags 6-9, compared with the bill; results stored on `tax.e_invoice_document` | tax (+ payables handler, R2a seam G1) | 4.4 step 2, 6, 5.4 |
| S3 | Salla-shaped store connector `SALLA_MOCK` (orders, payment status, platform-label shipments, ZATCA invoice references), PLATFORM_WALLET provider, wallet statements (Salla-shaped CSV), hop-by-hop chain AWB -> carrier -> wallet -> payout -> bank, scheduled payouts Sunday and Wednesday | commerce, intake, settlement, banking | 1, 4.1, 6 |
| S4 | Prepaid variant: `PaymentCaptured`, the deposit applied at delivery, gateway refunds of undelivered orders, gateway payout statements (Kemet Pay CSV) with refunds and chargebacks, `PayoutVerified`, CHARGEBACK and GATEWAY_FEE_MISMATCH exceptions, the BNPL payout layout (`SAHL`) | commerce, intake, settlement, disputes, banking | 4.1, 4.3, 6 |
| S5 | Marketplace statement (noon-shaped XLSX): item-level sales, returns and reimbursements, fees exclusive of VAT with VAT in its own column, reserves (`RESERVE:`), negative weeks (`PROVIDER_AP:`) cleared by the next week's carry-forward line | intake, settlement | 4.1, 6 |
| S6 | Treasury: daily cash position across money accounts, the group cash tile (converted at the day's recorded rate, rate source shown, no eliminations), the 13-week forecast (open items x empirical lag distributions, scheduled outflows), P10/P50/P90 bands, `forecast_run` snapshots (weekly, plus backtests), one scenario type (provider delay, computed on request), accuracy (WAPE) on simulated history | treasury (new) | 3 (module 10), 7, 5.4 |
| S7 | Profitability: `profit.order_margin` maintained incrementally, components with provenance ACTUAL / ESTIMATED / ALLOCATED, RTO two-way shipping with no revenue, margin by channel, provider, carrier, SKU, region and payment method, COD vs prepaid, ROLLUP and CUBE, provenance filters, order drill-down, ad-spend import (AD_SPEND files) allocated by orders within channel x day | profitability (new) | 3 (module 11), 7 |
| S8 | Landed cost: freight, customs and clearance bills carrying a consignment reference are allocated to the goods lines by value or quantity (largest remainder); the SKU's new cost is the quantity-weighted average of the previous cost (on-hand from the latest stock snapshot) and the consignment's landed unit cost; written as `commerce.product_cost` rows with provenance LANDED and a component breakdown | profitability (engine), commerce (writes `product_cost`) | 4.4 step 6, 5.4 |
| S9 | KSA output-document coverage source: Salla's ZATCA invoice references stored on orders and published as a view for R2b's coverage engine (data only; the detectors are R2b's) | commerce | 4.6 step 7, 11 R2c |

### 1.2 Out of scope (and where it lives)

- Issuing e-invoices, reporting or clearing anything with ZATCA, verifying the cryptographic stamp, the XML hash or the
  signatures of Phase 2 QR tags 6-9 (presence only, D5). XML extraction from PDF/A-3 (cut-order item 4: the UBL upload
  stays). Reading QR codes from images (D6: the QR's Base64 text is scanned or pasted, never read from a picture).
- The KSA VAT return build. R2c seeds the KSA tax codes and lists their return boxes for R2b's box mapping (D7); no KSA
  return in the R2c tour. Zakat and corporate income tax (PRODUCT 14).
- Refunds of **delivered** prepaid orders (R2a `customer_refund`); R2c covers refunds of undelivered, cancelled or RTO
  prepaid orders that go back through the gateway (`GatewayRefundIssued`).
- Ad-spend postings: the card charges for ads post through R2a card statements; R2c uses AD_SPEND files only to allocate
  spend to orders for margins (D8).
- Consolidation and eliminations (the group tile converts and adds, PRODUCT 14), optimizers of any kind, forecast
  scenario types other than "provider delay", a second marketplace shape, a second card gateway shape (BNPL is "another
  payout layout", PRODUCT 4.1), live pulls of gateway payouts (upload only, D9), perpetual inventory (landed cost
  changes SKU costs only; on-hand stock is not revalued, D10).
- New portal surface: no R2c table is portal-readable (section 2.12). Mobile-wallet money accounts (D37).

### 1.3 Cut order inside R2c (PRODUCT 10.5, applied to this milestone)

If R2c runs late, cut from the top: (1) the BNPL layout `SAHL`; (2) landed-cost allocation (imported SKU costs stay);
(3) the forecast scenario and WAPE accuracy (the P10/P50/P90 forecast stays); (4) the marketplace statement; (5) the KSA
entity with Salla and the gateway (R2c then ships an Egypt-only forecast and profitability). Never cut: the posting
invariants on the new events, RLS coverage of every new relation, the tour's AI-off assertion.

## 2. Schemas and tables

### 2.0 Ground rules for every R2c migration

- **Fresh databases.** R2c adds migrations inside R1 module ranges (for example `V39_7` in commerce) while later
  versions are already applied. Flyway stays at `outOfOrder=false`; every R2 database is rebuilt from migrations plus
  the seed builder (Testcontainers is always fresh; dev and demo are rebuilt per release, as the seed already is, SPEC
  6.2). Recorded as D11.
- **DDL, views, functions, triggers, clone steps and tenant-independent reference data only.** No R2c migration inserts
  rows that belong to an entity of the seed, except platform rows for `SA01` in `V169` (as `V5` did for `EG01`): module
  migrations (V10-V159) run before `V169`, so the seed builder installs every module's SA01 data, and the R2c chart
  accounts of every entity, through the owners' Java APIs after migration (section 9, D12). No `now()`, `current_date`,
  `current_timestamp` or `localtimestamp` in R2c SQL (`SqlContractTest`): timestamps come from `AppClock` through the
  service, business dates from `:today`.
- **Additive only on R1 objects.** `add column if not exists` with defaults that keep R1 rows valid, new views (R1 views
  keep their exact column lists, so `SqlContractTest` stays green), check constraints widened to union lists (never
  narrowed), no column renamed or dropped. Where R1 already has the object R2c needs, R2c uses it (D39).
- **Union lists.** Enumerated CHECKs that other R2 milestones also widen are replaced with the full PRODUCT list, so
  whichever migration runs last keeps every value (D13). Drop the old constraint by its name and add the new one with an
  explicit name `<table>_<column>_check`.
- **Version numbers** (integration 1, M1-M5). Inside an R1 range R2c uses the point version `_7` on the last number of
  that range (`V19_7`, `V39_7`, `V59_7`, `V79_7`). Flyway reads `V39_7` as 39.7, so the file sorts after R1's
  whole versions and after R2a's `_3` and R2b's `_5` of the same range. In the R2 ranges R2c owns tax `V128`, treasury
  `V140`, profitability `V150` and platform `V168`-`V169`. Fresh databases only, `outOfOrder=false` (D11). R2c may
  read R2a and R2b objects, because phase C creates them all before any lane builds.
- New schemas `treasury` and `profit` get `grant usage on schema <s> to mizan_app` and `alter default privileges in
  schema <s> grant select, insert, update, delete on tables to mizan_app` (docs/spec/platform.md section 2). Every new
  table: `platform_enable_rls`, then `platform_enable_entity_rls` when it has `entity_id`. No portal call: R2a's
  `V9_3` makes `platform_enable_rls` deny portal principals by default (integration 4.3, 2.12). Every new view:
  `with (security_invoker = true)`. Every new `fn_*`: `security invoker`, `stable`.
- New SQLSTATEs use the block **MZ030-MZ039** reserved for R2c (integration 2.1): **MZ030 `allocation_not_balanced`**,
  **MZ031 `forecast_snapshot_invalid`**, **MZ032 `payment_entry_invalid`**. Named constraints mapped to problems:
  section 6.5.

| File | Module (lane) | Content |
|---|---|---|
| `V19_7__ledger_r2c.sql` | ledger (LED) | function `ledger.fn_open_items_as_of`; no new table, no clone step. `ledger.v_fx_rate`, `ledger.v_business_event` (with `payload`) and `business_event_source_idx` already exist in R1 (D39) |
| `V128__tax_ksa_evidence.sql` | tax (TAX) | the evidence indexes and trigger of 2.4, view `tax.v_e_invoice_evidence`. The R2c columns are created by R2a's `V120` (integration 4.1). The `create table if not exists` fallback is a no-op in the merged build (M5) |
| `V39_7__commerce_r2c.sql` | commerce (COM) | additive columns on `sales_order` (payments JSON array, instrument, region, platform invoice) and `product_cost` (LANDED inputs), `product_cost.source` widened with `LANDED`, their triggers, views `v_order_attribute`, `v_payment_transaction`, `v_product_cost_history`, `v_issued_document_ref`, function `fn_unit_cost`; no new table. `commerce.v_order_line` is R1's |
| `V59_7__settlement_r2c.sql` | settlement (OPS) | `provider_contract.kind` union CHECK, additive columns and widened CHECKs on `settlement_line`, views `v_contract_schedule`, `v_order_charge`, function `fn_estimate_fees` |
| `V79_7__disputes_r2c.sql` | disputes (OPS) | `recovery.posted_by` (R1's `exception_item_type_check` already lists GATEWAY_FEE_MISMATCH and CHARGEBACK) |
| `V140__treasury.sql` | treasury (TRE) | schema, `treasury.forecast_run`, triggers, views `v_forecast_run`, `v_lag_sample`, function `fn_forecast_weeks`, clone step 14000 |
| `V150__profit.sql` | profitability (PRF) | schema, `profit.order_margin`, view `v_order_margin`, clone step 15000 |
| `V168__platform_r2c.sql` | platform (PLAT) | `connector.kind` CHECK as a pattern |
| `V169__platform_seed_ksa.sql` | platform (PLAT) | calendar `KSA`, entity `SA01`, parties c01-c0d, SA01 approval policies c01-c14, connectors `SALLA_MOCK` and `FX_MOCK` |

Not created: `V24_7` (R1's `posting_ruleset.country_pack` has no CHECK), `V49_7` (R1's intake kind CHECKs already list
the 15 PRODUCT kinds) and `V69_7` (treasury reads R1's `banking.v_money_account` and `banking.v_money_account_position`;
no new banking view). These slots stay free (D39).

### 2.1 platform (`public`)

`V168__platform_r2c.sql`:

```sql
alter table connector drop constraint connector_kind_check;
alter table connector add constraint connector_kind_check check (kind ~ '^[A-Z][A-Z0-9_]*_MOCK$');
```

Every connector stays a mock (PRODUCT 14: no live APIs); the pattern admits `SALLA_MOCK` (R2c) and the R2a/R2b mocks
(ETA, payroll, ...) without another edit.

`V169__platform_seed_ksa.sql` (fixed ids follow docs/spec/platform.md section 10 and integration 2.2; R2c's parties,
policies and connectors use the block `...000000000cNN`, R2a's use `2xx` and R2b's `3xx`):

| Row | Id | Values |
|---|---|---|
| `business_calendar` `KSA` | `00000000-0000-0000-0001-000000000002` | weekend ISO days `{5,6}` (Friday, Saturday); holidays 2026: 02-22 Founding Day; 03-19..03-23 Eid al-Fitr; 05-25..05-29 Eid al-Adha (Arafat day included); 09-23 National Day. 2027: 02-22 Founding Day; 03-09..03-12 Eid al-Fitr; 05-15..05-19 Eid al-Adha; 09-23 National Day. `verify_note` = "Lunar holiday dates are estimates; verify per client." (D15) |
| `legal_entity` `SA01` | `00000000-0000-0000-0004-000000000002` | `name_en` "Sahra Botanicals Arabia (fictional)", `name_ar` "صحراء بوتانيكالز العربية (شركة وهمية)", `country_pack` KSA, `mode` BOOKS, `functional_currency` SAR, `time_zone` Asia/Riyadh, `calendar_id` KSA, `cut_over_date` 2026-09-01, `opening_period_end` 2026-08-31, `go_live_state` NOT_STARTED (the seed builder takes it to POSTED), `settings` `{"vatNumber": "311223344500003", "numberingPrefix": "SA01", "dimensions": ["channel", "region"]}`, not primary |
| `party` | `...0005-000000000c01` | `SALLA`, PROVIDER, "Salla-shaped platform wallet (mock provider)" / "محفظة منصة على نمط سلة (مزود تجريبي)" |
| `party` | `...0005-000000000c02` | `FALCON`, PROVIDER, "Falcon Express KSA (fictional)" / "فالكون إكسبرس السعودية (شركة وهمية)" |
| `party` | `...0005-000000000c03` | `NAJM`, PROVIDER, "Najm Parcels (fictional)" / "نجم للطرود (شركة وهمية)" |
| `party` | `...0005-000000000c04` | `SOUQLY`, PROVIDER, "Souqly marketplace (noon-shaped mock, fictional)" / "سوقلي (سوق إلكتروني وهمي)" |
| `party` | `...0005-000000000c05` | `KEMETPAY`, PROVIDER, "Kemet Pay card gateway (mock, fictional)" / "كيميت باي لبوابات الدفع (وهمية)" |
| `party` | `...0005-000000000c06` | `SAHL`, PROVIDER, "Sahl Instalments (BNPL mock, fictional)" / "سهل للتقسيط (وهمية)" |
| `party` | `...0005-000000000c07` | `NNB`, BANK, "Najd National Bank (fictional)" / "بنك نجد الوطني (بنك وهمي)" |
| `party` | `...0005-000000000c08` | `ALX`, BANK, "Alexandria Merchant Bank (fictional)" / "بنك الإسكندرية التجاري (بنك وهمي)" |
| `party` | `...0005-000000000c09` | `ZATCA`, TAX_AUTHORITY, "Zakat, Tax and Customs Authority" / "هيئة الزكاة والضريبة والجمارك" (a real authority named only as the integration target, PRODUCT 6) |
| `party` | `...0005-000000000c0a` | `REDSEA-FRT`, SUPPLIER, "Red Sea Freight Lines (fictional)", `tax_id` 300123456700003 |
| `party` | `...0005-000000000c0b` | `JED-CLEAR`, SUPPLIER, "Jeddah Clearance Co. (fictional)", `tax_id` 300987654300003 |
| `party` | `...0005-000000000c0c` | `NAJD-PKG`, SUPPLIER, "Najd Packaging (fictional)", `tax_id` 310555666700003 |
| `party` | `...0005-000000000c0d` | `SAHRA-EG`, SUPPLIER, "Sahra Botanicals Egypt (fictional), export desk" (the intra-group goods supplier of the KSA consignment; no elimination, PRODUCT 14) |
| `approval_policy` x 7 | `...0006-000000000c01` .. `...c07` | SA01 copies of the seven R1 EG01 policies 1-7 (same subject types and levels), effective 2026-09-01, ACTIVE; amounts in SAR: MATCH `autoApproveCeilingMinor` 4000000, WRITE_OFF level 1 `maxAmountMinor` 40000 |
| `approval_policy` x 8 | `...0006-000000000c08` .. `...c0f` | SA01 copies of R2a's policies 201-208 (one per R2a subject type: BILL, EXPENSE_CLAIM, ADVANCE, PAYMENT_RUN, PAYMENT, BANK_ACCOUNT, REFUND, CASH_VARIANCE), same levels, effective 2026-09-01; EGP thresholds converted at 12.5 EGP per SAR, the rule c01-c07 use (MATCH 500,000.00 EGP -> 40,000.00 SAR, WRITE_OFF 5,000.00 -> 400.00), rounded to whole SAR (integration 2.2; the SA01 bills of 9.4 need them, tour step 5) |
| `approval_policy` x 5 | `...0006-000000000c10` .. `...c14` | SA01 copies of R2b's policies 301-305 (MANUAL_JOURNAL, INVENTORY_TRUE_UP, CLOSE_WAIVER, PERIOD_REOPEN, RULESET_ACTIVATION), same levels and `stepUp` flags, thresholds converted as above |
| `connector` | `00000000-0000-0000-0007-000000000c01` | `SALLA_MOCK`, code `SAHRA-SALLA`, "Sahra KSA store (Salla-shaped mock)", ACTIVE, `config` `{"storeDomain": "sahra-ksa.example", "currency": "SAR", "entityId": "00000000-0000-0000-0004-000000000002", "providerCode": "SALLA"}`; secret generated on first signing (as V7) |
| `connector` | `00000000-0000-0000-0007-000000000c02` | `FX_MOCK`, code `FX-FEED`, "FX rates (mock feed)", ACTIVE (R1's V7 seeds no FX connector; R1's kind CHECK already allows `FX_MOCK`) |

Arabic party names for the suppliers: "خطوط البحر الأحمر للشحن (شركة وهمية)", "شركة جدة للتخليص (شركة وهمية)", "نجد
للتغليف (شركة وهمية)", "صحراء بوتانيكالز مصر، قسم التصدير (شركة وهمية)". Clone steps: none new (the platform steps
100-190 clone every row of these tables).

Platform Java (phase C, integration 6): `SqlStateProblems` maps MZ030-MZ032 and the named constraints of 6.5;
`Permission` and `Role` gain the R2c rows of 6.1 and `MODULES` gains `treasury`, `profitability`; `GET /api/auth/me`
returns `entities[{id, code, nameEn, nameAr, countryPack, mode, functionalCurrency, primary}]` (additive if R1 returns
ids only; the R2a change of integration 9 carries it). R2c adds no approval subject type (chargebacks use R1's
WRITE_OFF) and no step-up.

### 2.2 ledger (`ledger`)

**Accounts.** The system key is the contract; codes are the ones of the merged chart (integration 5): R2c owns 1130
(EG01 ALX-EGP; R2a's cash box CASH-HO is 1140), 1220-1240, 1270, 1280, 2310, 4400, 5610-5650 and the header row
**5600** "Platform, gateway and marketplace fees" / "رسوم المنصات والبوابات والأسواق" (no key, not postable). New
accounts exist in both charts unless marked; the KSA chart (D4) is the EG chart with the same codes and system keys,
SAR, and its own bank account names.

| Code | System key | Name (EN / AR) | Type, normal side | Control (key) |
|---|---|---|---|---|
| 1110 (KSA) | (bank) | Najd National Bank current account / الحساب الجاري لدى بنك نجد الوطني | ASSET, DEBIT | no (KSA's 1110; EG's 1110 stays PCB) |
| 1130 (EG only) | (bank) | Alexandria Merchant Bank current account / الحساب الجاري لدى بنك الإسكندرية التجاري | ASSET, DEBIT | no |
| 1220 | `PAYOUT_IN_TRANSIT` | Payouts in transit / تحويلات المنصات قيد الوصول | ASSET, DEBIT | yes (`PAYOUT:`) |
| 1230 | `GATEWAY_CLEARING` | Payment gateway clearing / مقاصة بوابات الدفع | ASSET, DEBIT | yes (`PSPTX:`) |
| 1240 | `PLATFORM_WALLET` | Platform wallet balances / أرصدة محافظ المنصات | ASSET, DEBIT | yes (`WALLET:`) |
| 1270 | `MARKETPLACE_RESERVE` | Marketplace reserves held / احتياطيات محتجزة لدى الأسواق الإلكترونية | ASSET, DEBIT | yes (`RESERVE:`) |
| 1280 | `CHARGEBACKS_IN_DISPUTE` | Chargebacks in dispute / مبالغ مستردة قيد النزاع | ASSET, DEBIT | yes (`CHARGEBACK:`) |
| 2310 | `CUSTOMER_PREPAYMENTS` | Customer prepayments / دفعات مقدمة من العملاء | LIABILITY, CREDIT | yes (`DEPOSIT:`) |
| 4400 | `MARKETPLACE_REIMBURSEMENTS` | Marketplace reimbursements / تعويضات الأسواق الإلكترونية | INCOME, CREDIT | no |
| 5610 | `PLATFORM_FEES` | Platform fees / رسوم المنصات | EXPENSE, DEBIT | no |
| 5620 | `MARKETPLACE_FEES` | Marketplace fees / رسوم الأسواق الإلكترونية | EXPENSE, DEBIT | no |
| 5630 | `GATEWAY_FEES` | Payment gateway fees / رسوم بوابات الدفع | EXPENSE, DEBIT | no |
| 5640 | `CHARGEBACK_FEES` | Chargeback fees / رسوم طلبات الاسترداد | EXPENSE, DEBIT | no |
| 5650 | `CHARGEBACK_LOSSES` | Chargeback losses / خسائر طلبات الاسترداد | EXPENSE, DEBIT | no |

R2b adds the account columns `revalue` and `report_line` (V19_5) and assigns both for every account of the merged chart,
R2c's included, in the one chart resource (integration 4.5, G10). R2c's proposed values, which R2b applies unless its
line list says otherwise (`revalue` = no for all, they are functional-currency accounts): banks 1110 and 1130
`BS.CA.CASH`; PAYOUT_IN_TRANSIT, GATEWAY_CLEARING, PLATFORM_WALLET and MARKETPLACE_RESERVE `BS.CA.COURIER` (provider
money in transit); CHARGEBACKS_IN_DISPUTE `BS.CA.OTHER`; CUSTOMER_PREPAYMENTS `BS.CL.DEPOSITS`;
MARKETPLACE_REIMBURSEMENTS `PL.REV.OTHER`; PLATFORM_FEES and MARKETPLACE_FEES `PL.OPEX.FULFILMENT`; GATEWAY_FEES and
CHARGEBACK_FEES `PL.OPEX.BANK`; CHARGEBACK_LOSSES `PL.OPEX.LOSSES`. SA01 uses the same lines (same codes and system
keys).

`CUSTOMER_PREPAYMENTS` is new instead of turning R1's `CUSTOMER_DEPOSITS` (2300) into a control account, so R1's
`CashCollected` rule and the `depositAppliedMinor` line of R1's delivery rules stay untouched (D16). Platform label fees
post to R1's per-fee-type courier accounts (`SystemAccounts.courierFees`: SHIPPING_LABEL -> `COURIER_FEES_DELIVERY`,
RETURN_LABEL -> `COURIER_FEES_RETURN`; they are carrier costs billed through the platform); COD, payment and
subscription fees of a platform post to `PLATFORM_FEES`.

Accounts are data. All rows of the merged chart live in one resource per country pack, `ledger/chart-eg.json` and
`ledger/chart-ksa.json` (R1's `chart-<pack>.json` pattern), owned by the LED lane and written once in phase C (integration 5). The seed builder installs
them per entity with `ledger.ChartOfAccounts.install(UUID entityId, String countryPack)` (idempotent by system key,
`on conflict (tenant_id, entity_id, system_key) do nothing`, never changing an existing account; LED adds it if R1 has
none, integration 9). The KSA chart has every account of R1, R2a, R2b and R2c with the same code and system key, so
every R2 feature finds its accounts on SA01, with KSA names and SA01's bank account. SA01's chart is installed from the
seed builder (9.3), because SA01 is created by `V169`, after the module migrations.

R1 already publishes what treasury and profitability read from the ledger (D39): `ledger.v_fx_rate` (`id,
base_currency, quote_currency, rate_date, kind, rate, source`: one `base_currency` unit costs `rate` units of
`quote_currency`), `ledger.v_business_event` (with `payload` and `journal_id`) and the index
`business_event_source_idx (entity_id, source_type, source_id)`. `V19_7__ledger_r2c.sql` holds only:

`ledger.fn_open_items_as_of(p_entity uuid, p_as_of date)` (security invoker, stable,
`set search_path = pg_catalog, public`) returns `table (account_id uuid, account_system_key text, item_key text,
key_prefix text, party_id uuid, currency char(3), balance_minor bigint, opened_on date, last_movement_on date)`: every
open-item key whose postings with `document_date <= p_as_of` (journals that were not reversed on or before `p_as_of`; a
reversal counts on its own document date) sum to a non-zero transaction amount. Treasury's backtests use it to rebuild
the open items of a past Sunday. `opened_on` = the first such posting's document date. Reads `ledger.posting`,
`ledger.journal`, `ledger.account` (its own tables). No new ledger table, so no clone step.

### 2.3 postingrules (`posting`)

R2c's rules (section 4) are one resource, `postingrules/r2c.json` (a JSON array of rules in R1's AST format,
docs/spec/ledger.md 12, referring to accounts by system key only, including the additive lines of the extended R1
events of 4.5). R1's EG system ruleset is the resource `postingrules/eg-system.json` (code `EG-SYSTEM`,
`SystemRulesets.EG_SYSTEM`); the installer loads it with R2a's `r2a.json` and R2c's `r2c.json` in name order into the
same ruleset, and R2b's tags apply to the merged text (integration 9; the resource files and their merge belong to the
LED lane). A new **KSA system ruleset** (code `KSA-SYSTEM`, effective 2026-09-01, `countryPack` KSA, ACTIVE,
read-only) holds the same merged rule text (accounts by system key, so one text serves both packs) and is installed for
SA01 by the seed builder (9.3). No `V24_7`: R1's `posting_ruleset.country_pack` is unconstrained text.

### 2.4 tax (`tax`)

**KSA tax codes** (data, same shape as R1's EG codes: `tax.tax_code` rows are tenant rows, `country_pack` KSA is already
allowed by `tax_code_country_check`, and R1's clone step copies them; R1 installs no code by migration, so the seed
builder installs the KSA codes for the tenant through the tax API, 9.3). `source` = "ZATCA VAT Implementing Regulations
[T11*]", `last_verified` 2026-12-01, `effective_from` 2020-07-01 for the 15% codes (the rate since that date) and
2018-01-01 for `KSA-EXEMPT` and `KSA-OUT-OF-SCOPE`:

| Code | Name (EN / AR) | rate_bp | kind | KSA return box (data for R2b's box mapping; R2c stores none) |
|---|---|---|---|---|
| `KSA-VAT-15` | Standard rate 15% (output) / النسبة الأساسية 15% (مخرجات) | 1500 | OUTPUT | `1` |
| `KSA-VAT-15-IN` | Standard rate 15% (input, evidenced) / النسبة الأساسية 15% (مدخلات) | 1500 | INPUT | `7` |
| `KSA-VAT-15-PEND` | Input VAT pending evidence / ضريبة مدخلات بانتظار المستند | 1500 | INPUT_PENDING | none |
| `KSA-EXEMPT` | Exempt / معفاة | 0 | EXEMPT | `5` (sales), `11` (purchases) |
| `KSA-RC-15` | Reverse charge 15% (imported services) / الاحتساب العكسي 15% | 1500 | REVERSE_CHARGE | `9` |
| `KSA-OUT-OF-SCOPE` | Out of scope, nothing reclaimable / خارج نطاق الضريبة | 0 | EXEMPT (as R2a's `EG-OUT-OF-SCOPE`) | none |

**E-invoice evidence.** `tax.e_invoice_document` is R2a's table (PRODUCT 10.2), created complete by R2a's `V120`: the
base columns of docs/spec/r2a.md 2.5 plus the R2c columns below (integration 4.1, one column list; R2b adds none).
R2a's clone step `12000 clone_tax_e_invoice_document` copies every column. `V128__tax_ksa_evidence.sql` keeps a
`create table if not exists` fallback with that full column list (integration M5): it is a no-op in the merged build and
never registers a second clone step or RLS call. V128 adds only the R2c indexes and trigger below and the view
`tax.v_e_invoice_evidence`. Seam G1 in section 14.

Base columns as R2c fills them (SA01 rows; R2c never updates a base column, so R2a's `e_invoice_document_immutable`
applies unchanged):

| Base column | UBL upload (E5 with `file`) | QR check (E5 with `billId` and `qrText`) |
|---|---|---|
| `direction`, `country_pack`, `source` | RECEIVED, KSA, UPLOAD | RECEIVED, KSA, UPLOAD |
| `external_uuid` | `cbc:UUID` (unique per entity and direction: `e_invoice_document_uuid_key`) | null (r2a.md allows null only for KSA QR-only rows) |
| `internal_id` | `cbc:ID` | the bill's `vendor_invoice_number` |
| `document_type` | 388 INVOICE, 381 CREDIT_NOTE, 383 DEBIT_NOTE | the bill's kind (INVOICE, CREDIT_NOTE, DEBIT_NOTE) |
| `type_version`, `status`, `status_checked_at` | `UBL-2.1`, null, null (Mizan never queries ZATCA) | `TLV`, null, null |
| `issuer_tax_id`, `issuer_name` | seller `cac:PartyTaxScheme/cbc:CompanyID`, `cac:PartyLegalEntity/cbc:RegistrationName` | QR tags 2 and 1 (empty strings when the QR does not decode) |
| `receiver_tax_id`, `receiver_name` | buyer `CompanyID` and name | SA01's `settings.vatNumber` and name |
| `counterparty_party_id` | the SUPPLIER or TAX_AUTHORITY party whose `tax_id` = issuer VAT | the bill's `supplier_party_id` |
| `issued_on`, `received_at` | `cbc:IssueDate`, upload time | the date of tag 3 in Asia/Riyadh (else the bill date), check time |
| `currency`, `net_minor`, `vat_minor`, `total_minor` | `DocumentCurrencyCode`, `TaxExclusiveAmount`, `TaxTotal/TaxAmount`, `TaxInclusiveAmount` | the bill's currency; total = tag 4, VAT = tag 5, net = total - VAT (all 0 when the QR does not decode) |
| `lines` | r2a.md's line shape from the UBL lines (`itemCode` = the seller's item id, a SKU for goods) | `[]` |
| `payload` | the canonical `tax.ReceivedDocument` (3.4) | `{}` |
| `referenced_uuids` | `BillingReference/InvoiceDocumentReference/cbc:UUID` values | `[]` |
| `raw_document_id` | the XML stored as an UPLOAD document | the QR text stored as an UPLOAD document (`text/plain`) |
| `bill_id` | set by R2a's `tax.link-bill` job after `payables.create-draft-bill` | the checked bill, set at creation through `ReceivedDocuments.linkBill` |
| `created_by` | the uploading user | the checking user |

R2c columns:

| Column | Type | Notes |
|---|---|---|
| `source_format` | text not null default 'ETA_JSON' check in (`ETA_JSON`, `UBL_2_1`, `QR_TLV`, `RECEIPT_CSV`) (`e_invoice_document_source_format_check`) | R2c writes `UBL_2_1` (UBL upload) and `QR_TLV` (QR check); R2a's ETA rows keep the default, R2a's receipt rows use `RECEIPT_CSV` |
| `type_code` | text null | UBL `InvoiceTypeCode` (388, 381, 383) |
| `invoice_subtype` | text null | its `name` attribute (`0100000` standard, `0200000` simplified) |
| `consignment_ref` | text null | UBL `cac:OrderReference/cbc:ID` when it matches `^CN-[A-Z]{2}-\d{4}-\d{3}$` (CHECK `e_invoice_document_consignment_ref_check`) |
| `qr_text` | text null | the Base64 TLV as received (max 1,000 chars, CHECK `e_invoice_document_qr_text_check`) |
| `qr_fields` | jsonb null | `{"1": "...", ..., "5": "...", "presentTags": [1,2,3,4,5,6,7,8,9]}` |
| `checks` | jsonb not null default '[]' | array of `{code, outcome (PASS/WARN/FAIL/NOT_APPLICABLE), expected, actual}` in the fixed order of section 7.2 |
| `evidence_status` | text null check in (`VALID`, `VALID_WITH_WARNINGS`, `MISMATCH`, `INVALID`) (`e_invoice_document_evidence_status_check`) | null on EG rows |
| `sha256_hex` | text null | of the uploaded XML or the QR text |

Indexes:

- unique `(tenant_id, entity_id, sha256_hex) where source_format = 'UBL_2_1'` (`e_invoice_document_sha_key`: a
  byte-identical re-upload returns the existing row, 200 `duplicateOf`);
- unique `(tenant_id, entity_id, counterparty_party_id, internal_id, document_type) where source_format = 'UBL_2_1'`
  (`e_invoice_document_ksa_number_key`: 409 `duplicate_document` when another file carries the same supplier, number and
  type);
- `(tenant_id, entity_id, consignment_ref) where consignment_ref is not null`.

R2c's columns are written once, at insert: R2a's `e_invoice_document_immutable` checks base columns only (integration
4.1), so V128 adds trigger `e_invoice_evidence_immutable` (BEFORE UPDATE OF `source_format, type_code, invoice_subtype,
consignment_ref, qr_text, qr_fields, checks, evidence_status, sha256_hex`), which raises MZ008 `immutable` when one
changes. View `tax.v_e_invoice_evidence` (section 3.1) publishes R2c's rows with their checks;
R2a's `tax.v_e_invoice_document` stays as R2a defines it.

### 2.5 commerce (`commerce`), `V39_7__commerce_r2c.sql`

**Prepaid payments.** No new table: PRODUCT 10.2 keeps commerce at six tables, so the captures and refunds a store
connector reports are a JSON array on the order, the way R1 keeps the COD history as a JSON array on the shipment (D38).
View `commerce.v_payment_transaction` (3.1) unnests it.

**Additive columns on R1 tables:**

| Table | Column | Type | Rule |
|---|---|---|---|
| `sales_order` | `channel` | (R1) | R1's CHECK is a code pattern, so `SALLA` needs no change |
| `sales_order` | `payment_method` | (R1) | R1's `COD` / `PREPAID` is the payment class; unchanged (D40) |
| `sales_order` | `payment_instrument` | text null check in (`CARD`, `WALLET`, `BNPL`) | CHECK `sales_order_payment_instrument_check`: `(payment_method = 'COD') = (payment_instrument is null)`; set by the order processors from the gateway's payment type |
| `sales_order` | `ship_region` | text null | normalized region code (EG governorates `CAIRO`, `GIZA`, `ALEXANDRIA`, ...; KSA `RIYADH`, `MAKKAH`, `EASTERN`, `MADINAH`, `QASSIM`, `ASIR`, `OTHER`); set by the order processors (from the R1 zone when the payload has no region) |
| `sales_order` | `ship_city` | text null | canonicalized city |
| `sales_order` | `gateway_party_id` | uuid null references `party (id)` | the party that captured the payment |
| `sales_order` | `payments` | jsonb not null default '[]' | array, in arrival order, of `{kind (CAPTURE/REFUND), providerPartyId, providerCode, paymentMethod (CARD/WALLET/BNPL), transactionRef (the provider's id, e.g. KP-TX-88213401), parentTransactionRef (REFUND only), amountMinor (> 0), currency, occurredAt, occurredOn (entity time zone), sourceInboxId}` |
| `sales_order` | `captured_minor`, `refunded_minor` | bigint not null default 0 | set by trigger `sales_order_payments_guard` from `payments` (sums of CAPTURE and REFUND amounts); CHECK `sales_order_payment_check` (`refunded_minor >= 0 and captured_minor >= refunded_minor`) |
| `sales_order` | `platform_invoice_number`, `platform_invoice_uuid` | text null | Salla's ZATCA invoice reference (topic `invoice.created`) |
| `sales_order` | `platform_invoice_issued_at` | timestamptz null | |
| `product_cost` | `source` CHECK | | R1's `product_cost_source_check` (`SEED`, `IMPORT`, `MANUAL`, `GO_LIVE`) widened with `LANDED` |
| `product_cost` | `components` | jsonb null | LANDED: section 3.2 shape |
| `product_cost` | `trigger_event_id` | uuid null | LANDED: the id of the posted R2a business event (`BillApproved`, `CreditNoteApproved` or `BillVoided`) that triggered the row; `source_ref` (R1) = its event key |
| `product_cost` | `consignment_ref` | text null | |
| `product_cost` | `previous_cost_minor`, `on_hand_qty`, `consignment_qty`, `landed_unit_cost_minor` | bigint null | the inputs of the weighted average (CHECK `product_cost_landed_inputs_check`: all four and `trigger_event_id` not null when `source = 'LANDED'`) |

The tie-break between two rows of one product with the same `effective_from` is R1's `revision` (R1's
`commerce.v_product_cost` already keeps the highest revision per date): a LANDED row takes `revision` = 1 + the
highest revision of that product and date, so a same-day LANDED row wins (integration 4.5 cost rule, D39). If R2b's
`commerce.fn_sku_costs_at` (`V39_5`) neither reads `v_product_cost` nor orders by `(effective_from, revision)`,
`V39_7` re-creates its body with that order (integration 1.2).

Trigger `sales_order_payments_guard` (BEFORE INSERT OR UPDATE OF `payments`): raises **MZ008** (rule
`payments_append_only`) when an element of `old.payments` is changed or removed (the new array must start with the old
one, element by element); raises **MZ032** `payment_entry_invalid` (detail `{"rule", "transactionRef"}`) when an element
lacks a member above, has `amountMinor <= 0`, is a REFUND without `parentTransactionRef` or whose parent is not a
CAPTURE of the same order, or repeats a `transactionRef` of the order; then sets `captured_minor` and `refunded_minor`.
A replayed webhook is a no-op: the processor locks the order row (`for update`) and skips a `transactionRef` already in
the array. A reference reused on another order fails at `BusinessEvents.submit`
(`PaymentCaptured:{providerCode}:{transactionRef}` is a unique event key), so the inbox row goes to FAILED for review.

**One refund topic, two owners.** Shopify `refunds/create` (and Salla's `order.refunded`, 9.5) is also R2a's trigger for
a `customer_refund` (r2a.md 7.5). The commerce processor handles it once: for a prepaid order it appends the gateway
REFUND entries to `payments` (R2c); then, when the order has no delivered FORWARD shipment, it submits
`GatewayRefundIssued` (R2c, reason CANCELLED, RTO or UNDELIVERED); when it has one, it creates R2a's REQUESTED refund
(R2a; for a prepaid order with the method of seam G4). A COD order's refund is R2a's only.

Unique index `product_cost_landed_source_key` on `(tenant_id, entity_id, product_id, trigger_event_id) where source =
'LANDED'` (one LANDED row per SKU per triggering event; a replay is a no-op, a REST-visible conflict is 409
`landed_cost_already_applied`). Trigger `product_cost_landed_check` (BEFORE INSERT when `new.source = 'LANDED'`)
raises **MZ030** `allocation_not_balanced` (detail `{"rule", "sku"}`) unless `components.landedValueMinor =
goods.valueMinor + sum(allocations[].allocatedMinor)` (rule `landed_value`), `consignment_qty = goods.qty` (rule
`quantity`) and `unit_cost_minor` equals the weighted average of 3.2 computed in `numeric` with HALF_UP (rule
`weighted_average`). Trigger `product_cost_landed_immutable` (BEFORE UPDATE OR DELETE when `old.source = 'LANDED'`,
MZ008, detail `{"table": "commerce.product_cost", "id": ...}`). In R1 `commerce.product` is tenant-wide (one SKU per
tenant) and `commerce.product_cost` is entity-owned, so SA01 and EG01 keep separate costs for the same SKU.

### 2.6 intake (`intake`), no migration

R1's `import_template.kind`, `import_file.kind` and `statement.kind` CHECKs already list the 15 PRODUCT 3 kinds
(`REMITTANCE, WALLET, PAYOUT, MARKETPLACE, BANK, CARD, CASH_COUNT, COURIER_RESPONSE, OPENING_TB, OPENING_ITEMS, PAYROLL,
STOCK_SNAPSHOT, AD_SPEND, ISSUED_DOCUMENTS, BALANCE_REPORT`), so R2c adds no `V49_7` (integration 1.2 lists it as a
no-op). No new table; the canonical line payloads of the new kinds are in section 3.3.

### 2.7 settlement (`settlement`), `V59_7__settlement_r2c.sql`

- `provider_contract.kind` CHECK: union (`COURIER`, `AGGREGATOR`, `OWN_RIDERS`, `PLATFORM_WALLET`, `MARKETPLACE`,
  `GATEWAY`) (`provider_contract_kind_check`; OWN_RIDERS belongs to another milestone and is listed so no migration
  drops it). The `terms` JSON of the new kinds: section 3.5.
- Additive columns on `settlement_line` (one row per verified statement line, as R1). R1's columns keep their meaning:
  `order_number` holds the order number or the marketplace order id, `charged_fees_minor` / `charged_vat_minor` /
  `expected_fees_minor` the fee of a fee line, `net_minor` the line's signed effect on the provider balance (+ owed to
  the merchant), `line_role` PARCEL for lines with an AWB and OTHER otherwise.

| Column | Type | Rule |
|---|---|---|
| `line_kind` | text not null default 'REMITTANCE' | check (`settlement_line_line_kind_check`) in `REMITTANCE, COD_CREDIT, PAYMENT_CREDIT, FEE, PAYOUT, CAPTURE, REFUND, CHARGEBACK, CHARGEBACK_REVERSAL, CHARGEBACK_FEE, SALE, RETURN, REIMBURSEMENT, RESERVE_HELD, RESERVE_RELEASED, CARRY_FORWARD, ADJUSTMENT` |
| `transaction_ref`, `case_ref`, `payout_ref` | text null | |
| `sku`, `qty` | text null, int null | marketplace item lines |
| `item_net_minor`, `item_vat_minor`, `cost_minor` | bigint null | SALE and RETURN lines: item net, VAT and cost (4.4) |
| `open_item_key` | text null | the key the line posts against (e.g. `PSPTX:KEMETPAY:KP-TX-88213401`) |

- Widened R1 CHECKs on `settlement_line` (union lists, D13): `settlement_line_match_method_check` + `TRANSACTION_REF`
  (payout lines matched in `commerce.v_payment_transaction`) and `STATEMENT_REF` (RESERVE_RELEASED and CARRY_FORWARD
  lines matched to an earlier statement key); `settlement_line_exception_types_check` + `GATEWAY_FEE_MISMATCH`,
  `CHARGEBACK`, `STATEMENT_GAP`. R1's `settlement_line_match_check` stays as it is (the new methods carry no
  `shipment_id`).

- New views and function (section 3.1): `settlement.v_contract_schedule`, `settlement.v_order_charge`,
  `settlement.fn_estimate_fees`. No new table, no new clone step (R1's steps copy the new columns: OPS checks that R1's
  clone functions list columns explicitly and adds them).

### 2.8 banking (`banking`), no migration

No DDL and no new view: treasury reads R1's `banking.v_money_account` and `banking.v_money_account_position` (last
statement, closing balance, unmatched and proposed counts and sums; D39), so no `V69_7`. Java: the auto-match candidate
filter (`account_system_key in ('REMITTANCE_IN_TRANSIT', 'PROVIDER_PAYABLE')` in docs/spec/banking.md, plus whatever R2a
adds in r2a.md 2.7) gains `PAYOUT_IN_TRANSIT`, so `PAYOUT:` items are candidates like `REMIT:` and `PROVIDER_AP:`;
`XFER:` handling unchanged.

### 2.9 disputes (`disputes`), `V79_7__disputes_r2c.sql`

- `exception_item.type`: no change. R1's `exception_item_type_check` already lists `GATEWAY_FEE_MISMATCH` and
  `CHARGEBACK`.
- `recovery.posted_by` text not null default 'CLAIM_RECOVERED' check in (`CLAIM_RECOVERED`, `STATEMENT`)
  (`recovery_posted_by_check`): a STATEMENT recovery was already posted by the statement's own event (a chargeback
  reversal or a fee refund on a payout), so disputes submits no `ClaimRecovered` for it.
- No new table.

### 2.10 treasury (`treasury`, new), `V140__treasury.sql`

**`treasury.forecast_run`** (the one treasury table, PRODUCT 10.2): a stored forecast is an immutable snapshot. Only the
weekly snapshots and the backtests are stored; a scenario is computed on request from the live ledger and never stored
(6.2, D17).

| Column | Type and constraint |
|---|---|
| `id` | uuid primary key |
| `tenant_id`, `entity_id` | uuid not null, FKs to `tenant` (cascade), `legal_entity` |
| `kind` | text not null check in (`SNAPSHOT`, `BACKTEST`) |
| `as_of` | date not null (the business date it was computed for; BACKTEST: a past Sunday) |
| `horizon_weeks` | int not null default 13 check (`horizon_weeks = 13`) |
| `currency` | char(3) not null (the entity's functional currency) |
| `seed` | bigint not null (the sampling seed, 3.6) |
| `simulations` | int not null check (`simulations between 100 and 10000`) |
| `state` | text not null default 'QUEUED' check in (`QUEUED`, `RUNNING`, `COMPLETED`, `FAILED`) |
| `requested_at` | timestamptz not null (set by the service from `AppClock.instant()`; no `now()` default) |
| `completed_at` | timestamptz null |
| `failure` | text null (a problem code, never a stack trace) |
| `inputs` | jsonb null (3.6) |
| `weeks` | jsonb null (3.6; 13 elements once COMPLETED) |
| `items` | jsonb null (3.6; at most 5,000 elements, the rest summarized) |
| `accuracy` | jsonb null (3.6; written by `treasury.evaluate-accuracy`, the only column that changes after COMPLETED) |
| `snapshot_sha256` | text null (SHA-256 of the canonical JSON of `inputs`, `weeks`, `items`; set at completion) |
| `version` | int not null default 0 |

Constraints and triggers:
- Unique `(tenant_id, entity_id, as_of) where kind = 'SNAPSHOT'` (`forecast_run_snapshot_key`) and
  `(tenant_id, entity_id, as_of) where kind = 'BACKTEST'` (`forecast_run_backtest_key`): one weekly snapshot and one
  backtest per date (409 `forecast_snapshot_exists` if a second is attempted).
- `forecast_run_validate` (BEFORE UPDATE when `new.state = 'COMPLETED'`): raises **MZ031** `forecast_snapshot_invalid`
  (detail `{"runId", "rule"}`) unless `weeks` has exactly 13 elements with `week` 1..13 in order, week 1 starts at
  `as_of`, every week ends on a Saturday and the next starts the following day, and for every week and every band
  `p10Minor <= p50Minor <= p90Minor` (inflows, net, closing). Rules: `week_count`, `week_contiguity`, `band_order`.
- `forecast_run_immutable` (BEFORE UPDATE OR DELETE): once `old.state = 'COMPLETED'`, any change except to `accuracy`
  and `version` raises **MZ008** `immutable`; DELETE of a COMPLETED run raises MZ008. QUEUED/RUNNING/FAILED rows can
  move only along the state machine (7.1; otherwise MZ008 with rule `state_transition`).
- RLS: `platform_enable_rls`, `platform_enable_entity_rls` (portal: DENY by default, 2.12). Clone step
  `14000 clone_treasury_forecast_run` (ordinal 14000 = 100 x 140; copies every row, ids remapped with `remap_id`).

Views and functions: section 3.1.

### 2.11 profitability (`profit`, new), `V150__profit.sql`

**`profit.order_margin`** (the one profitability table, PRODUCT 10.2). Grain: one row per order line x component (order-
level amounts are split to lines by largest remainder on line gross, D18). The rows of one order are always rewritten
together from their sources (incremental unit = one order, 5.1), so an incremental update equals a full rebuild.

| Column | Type and constraint |
|---|---|
| `id` | uuid primary key |
| `tenant_id`, `entity_id` | uuid not null, FKs to `tenant` (cascade), `legal_entity` |
| `order_key` | text not null: `ORDER:{orderId}` (commerce orders), `MKT:{providerCode}:{orderRef}` (marketplace), `UNALLOCATED:{channel}:{yyyy-mm-dd}` (ad spend of a day without orders) |
| `order_id` | uuid null (commerce order; no FK: other schema) |
| `order_number` | text null |
| `line_key` | text not null: the order line id, the marketplace item key `{orderRef}:{lineNo}`, or `-` (UNALLOCATED rows) |
| `sku` | text null (null only for UNALLOCATED) |
| `component` | text not null check in (`REVENUE`, `RETURNS`, `COGS`, `SHIPPING_FEE`, `RETURN_FEE`, `COD_FEE`, `PAYMENT_FEE`, `PLATFORM_FEE`, `MARKETPLACE_FEE`, `CHARGEBACK`, `AD_SPEND`, `OTHER`) |
| `provenance` | text not null check in (`ACTUAL`, `ESTIMATED`, `ALLOCATED`); CHECK `order_margin_provenance_check`: `ALLOCATED` exactly for `AD_SPEND` |
| `amount_minor` | bigint not null, signed (+ adds to margin); CHECK `order_margin_sign_check`: `REVENUE` >= 0 and `AD_SPEND` <= 0 (other components are nets of several sources and may change sign, e.g. a refunded fee) |
| `currency` | char(3) not null |
| `channel` | text not null check in (`SHOPIFY`, `SALLA`, `SOUQLY`) |
| `provider_party_id` | uuid null (courier, aggregator, platform or marketplace that carried or sold it) |
| `carrier_party_id` | uuid null (the carrier behind an aggregator or platform label) |
| `payment_method` | text not null check in (`COD`, `CARD`, `WALLET`, `BNPL`, `MARKETPLACE`) |
| `payment_class` | text not null check in (`COD`, `PREPAID`) |
| `region` | text null |
| `outcome` | text not null check in (`PENDING`, `DELIVERED`, `PARTIAL`, `EXCHANGE`, `RTO`, `LOST`, `CANCELLED`) |
| `order_date` | date not null (entity time zone) |
| `outcome_date` | date null |
| `qty`, `delivered_qty` | int not null default 0 |
| `sources` | jsonb not null default '[]' (array of `{type, ref, amountMinor}`: event keys, statement line ids, ad-spend line ids) |
| `computed_at` | timestamptz not null |

Unique `(tenant_id, entity_id, order_key, line_key, component)` (`order_margin_grain_key`). Indexes:
`(tenant_id, entity_id, order_date)`, `(tenant_id, entity_id, sku)`, `(tenant_id, entity_id, order_id)`. RLS:
`platform_enable_rls`, `platform_enable_entity_rls` (portal: DENY by default, 2.12). Clone step
`15000 clone_profit_order_margin` (ordinal 15000 = 100 x 150).

### 2.12 Portal isolation

No R2c table or view is readable through the portal: no portal endpoint reads them, and R2c's tables carry no party
column a portal user could own. One mechanism serves all of R2 (integration 4.3): R2a's `V9_3` makes
`platform_enable_rls` deny portal principals by default, and a table becomes portal-readable only through
`platform_enable_portal_fence(tbl, party_column, user_column, include_team)` or `platform_enable_portal_reference(tbl)`,
both recorded in `platform_portal_table`. `V9_3` runs before every R2 table, so `treasury.forecast_run` and
`profit.order_margin` are DENY with no call of their own; `tax.e_invoice_document` is R2a's and DENY as well. The R1
tables R2c extends keep R1's and R2a's portal handling; views run as the caller, so they inherit it.
`PrincipalIsolationIT` (R1, extended by R2a) asserts every R2c relation is empty for a portal principal (section 12.5,
D36). The R1 registry (`platform_portal_table`, `platform_enable_portal_fence`) is still being added by the R1 build;
if its final names differ, R2a's `V9_3` adapts and R2c is unaffected (it makes no call).

## 3. SQL contract (new views and functions) and data shapes

All views are `with (security_invoker = true)` and carry `tenant_id` (and `entity_id` where the source has it) besides
the columns listed; all functions are `security invoker`, `stable` unless marked, and
`set search_path = pg_catalog, public`. `SqlContractTest` (P2) gains every row of 3.1 and asserts the exact column
lists. A view never reads a schema whose migration range comes later (a module that needs later schemas reads them with
runtime SQL in Java, D19).

### 3.1 Views and functions

| Relation | Columns (beyond tenant/entity) | Reads | Read by |
|---|---|---|---|
| `ledger.v_fx_rate` (R1, unchanged) | `id, base_currency, quote_currency, rate_date, kind, rate, source` (tenant-wide, no entity; treasury uses `kind = 'SPOT'`) | `ledger.fx_rate` | treasury |
| `ledger.v_business_event` (R1, unchanged) | `id, event_type, event_key, document_date, source_module, source_type, source_id, status, attempts, last_error, journal_id, created_at, posted_at, payload` | `ledger.business_event` | profitability |
| `ledger.fn_open_items_as_of(p_entity uuid, p_as_of date)` | `account_id, account_system_key, item_key, key_prefix, party_id, currency, balance_minor, opened_on, last_movement_on` | `ledger.posting, journal, account` | treasury (backtests) |
| `commerce.v_order_line` (R1, unchanged) | `id, order_id, line_no, external_id, product_id, sku, title, qty, unit_price_minor, discount_minor, gross_minor, net_minor, vat_minor, tax_code, vat_rate_bp, currency, shipped_qty, delivered_qty, returned_qty` | `commerce.sales_order_line` | profitability |
| `commerce.v_order_attribute` | `order_id, order_number, channel, payment_method (R1: COD/PREPAID, the payment class), payment_instrument, ship_region, ship_city, gateway_party_id, captured_minor, refunded_minor, ordered_on, status, reference_only` | `commerce.sales_order`, `legal_entity` (time zone for `ordered_on`) | profitability, settlement |
| `commerce.v_payment_transaction` | `order_id, order_number, seq (position in the array, from 1), provider_party_id, provider_code, kind, payment_method, transaction_ref, parent_transaction_ref, amount_minor, currency, occurred_on, reference_only (the order's)` | `commerce.sales_order` (`jsonb_to_recordset(payments) with ordinality`) | settlement, profitability |
| `commerce.v_product_cost_history` | `id, product_id, sku, effective_from, revision, unit_cost_minor, currency, source, source_ref, components, trigger_event_id, consignment_ref, previous_cost_minor, on_hand_qty, consignment_qty, landed_unit_cost_minor` (every revision, unlike R1's `v_product_cost`) | `commerce.product_cost`, `product` | profitability, settlement |
| `commerce.fn_unit_cost(p_entity uuid, p_sku text, p_on date)` returns bigint | the cost in force on `p_on`: the row with the greatest `effective_from <= p_on`, then the greatest `revision`; null when none | `commerce.product_cost`, `product` | settlement (marketplace COGS), profitability |
| `commerce.v_issued_document_ref` | `order_id, order_number, channel, document_kind ('ZATCA_INVOICE'), document_number, document_uuid, issued_on, total_minor, currency, ordered_on` (orders with a platform invoice reference) | `commerce.sales_order` | R2b's coverage engine (KSA source) |
| `tax.v_e_invoice_evidence` | `id, source_format, external_uuid, internal_id, document_type, issuer_tax_id, issuer_name, receiver_tax_id, issued_on, currency, net_minor, vat_minor, total_minor, counterparty_party_id, raw_document_id, bill_id, type_code, invoice_subtype, consignment_ref, qr_fields, checks, evidence_status, sha256_hex, created_by, created_at` (rows with `source_format` in (`UBL_2_1`, `QR_TLV`)) | `tax.e_invoice_document` | payables (R2a), reporting, R2b screen 34 |
| `settlement.v_contract_schedule` | `provider_party_id, provider_code, provider_kind, contract_id, version, effective_from, effective_to, currency, payout_cycle (PER_STATEMENT/WEEKLY), payout_days text[] (e.g. {SUN,WED}), cycle_end_day, payout_offset_days, minimum_payout_minor, reserve_rate_bp, reserve_hold_weeks, remits_to_money_account_code` (one row per contract version; nulls where a kind has no such term) | `settlement.provider_contract` (`terms`) | treasury |
| `settlement.v_order_charge` | `statement_id, statement_line_id, statement_key, provider_party_id, provider_kind, carrier_party_id, line_kind, shipment_id, awb, order_id, order_ref, transaction_ref, case_ref, sku, qty, fee_type, net_minor, vat_minor, cost_minor, amount_minor, document_date` (one row per fee of a courier line, from R1's `fees` JSON, and one row per R2c line; only statements in POSTED, BANKED or CLOSED) | `settlement.settlement_line`, `intake.v_statement`, `intake.v_statement_line` | profitability |
| `settlement.fn_estimate_fees(p_entity uuid, p_provider uuid, p_carrier uuid, p_zone text, p_weight_grams int, p_cod_minor bigint, p_gross_minor bigint, p_outcome text, p_on date)` | `fee_type, net_minor, vat_minor`: the fees the contract in force on `p_on` would charge for `p_outcome` in (`DELIVERED`, `RTO`, `REFUSED`, `CAPTURE`); same rules as the Java fee audit (R1 rate card, COD % with min and max, rounding; R2c label rates, COD fee, payment and capture fees), parity-tested (12.3) | `settlement.provider_contract`, `rate_card_line` | profitability (ESTIMATED fees) |
| `banking.v_money_account`, `banking.v_money_account_position` (R1, unchanged) | R1 columns: code, name, kind, currency, ledger account, last statement id and end date, last closing balance, unmatched and proposed counts and sums | `banking.money_account`, `bank_line` | treasury (no new banking view, D39) |
| `treasury.v_forecast_run` | `id, kind, as_of, horizon_weeks, currency, state, requested_at, completed_at, inflow_p50_total_minor, outflow_total_minor, closing_p50_week13_minor, overdue_minor, wape_bp, weeks_scored` (totals from the JSON; nulls until COMPLETED) | `treasury.forecast_run` | reporting (cockpit), R3 |
| `treasury.v_lag_sample` | `provider_party_id, hop (DELIVERY_TO_STATEMENT/STATEMENT_TO_BANK/PAYOUT_TO_BANK), item_key, opened_on, closed_on, lag_bd, amount_minor` (closed items only; `lag_bd` = `platform_business_days_between(platform_entity_calendar(entity_id), opened_on, closed_on)`) | `ledger.v_open_item` (prefixes `SHIPMENT`, `REMIT`, `PAYOUT`), `commerce.v_shipment` (provider of an AWB when the item has no party), `party` (provider code inside `REMIT:{providerCode}:...` and `PAYOUT:{providerCode}:...`) | treasury |
| `treasury.fn_forecast_weeks(p_as_of date)` (immutable) | `week int, start_date date, end_date date`: week 1 = `p_as_of` .. the next Saturday (or `p_as_of` itself if it is a Saturday); weeks 2..13 Sunday..Saturday | none | treasury, its trigger tests |
| `profit.v_order_margin` | every column of `profit.order_margin` except `sources` | `profit.order_margin` | reporting, R3 |

**Cash-expectation contract (published by R2a and R2b, read by treasury).** Treasury reads `payables.v_cash_expectation`
and `tax.v_cash_expectation` with runtime SQL, each only when `to_regclass(...)` is not null (D19). Both must have these
columns (beyond `tenant_id`, `entity_id`):

| Column | Meaning |
|---|---|
| `expectation_key` text | unique per entity; R2c's own estimates use the same keys so the published row wins. R2b (integration 4.5): `VAT:{entityCode}:{periodCode}` and `WHT:{entityCode}:{periodCode}`, where `periodCode` = `yyyy-mm` for EG monthly VAT and `yyyy-Qn` (for example `2026-Q4`) for WHT and KSA quarterly VAT. R2a as r2a.md 3 lists them: `BILL:{billId}`, `RUN:{runId}`, `CHEQUE:{paymentId}`, `PAYROLL:{entityCode}:{yyyy-mm}`, `PAY:{paymentId}` |
| `category` text | `SUPPLIER_BILL`, `PAYMENT_RUN`, `CHEQUE`, `PAYROLL`, `VAT`, `WITHHOLDING`, `OTHER` |
| `direction` text | `OUT` or `IN` |
| `due_date` date | the date cash moves (a payment run's value date, a cheque's maturity, a payroll's pay date, a return's due date) |
| `amount_minor` bigint | > 0, in `currency` |
| `currency` char(3) | |
| `counterparty_party_id` uuid null | |
| `reference` text | the open-item key the row settles (`BILL:...`, `TAX:{authority}:{period}`, `WHT:...`); shown in the forecast drill-down and used to remove duplicates across the two views |
| `status` text | `APPROVED`, `SCHEDULED`, `ISSUED`, `LOCKED`, `ESTIMATED` |

Rows of a bill already inside a payment run appear once (the run's row); a paid item disappears. When a row of
`payables.v_cash_expectation` and a row of `tax.v_cash_expectation` carry the same `reference` (a tax payment already
in a payment run), treasury keeps the payables row (integration 4.5). These are the only
columns treasury reads; R2a and R2b may add more.

### 3.2 Landed cost row (`commerce.product_cost.components`, `source` LANDED)

```json
{
  "consignmentRef": "CN-SA-2026-007",
  "goods": {"billId": "<uuid>", "billNumber": "SBE-EXP-2026-031", "lineNo": 1, "qty": 240,
            "unitCostMinor": 3000, "valueMinor": 720000},
  "allocations": [
    {"component": "FREIGHT",   "method": "QUANTITY", "componentNetMinor": 545000, "allocatedMinor": 218000,
     "bills": [{"billId": "<uuid>", "billNumber": "RSF-INV-2026-1187", "kind": "INVOICE", "netMinor": 545000}]},
    {"component": "CUSTOMS",   "method": "VALUE",    "componentNetMinor": 231000, "allocatedMinor": 103048,
     "bills": [{"billId": "<uuid>", "billNumber": "CUS-SA-2026-4471", "kind": "INVOICE", "netMinor": 231000}]},
    {"component": "CLEARANCE", "method": "VALUE",    "componentNetMinor": 120000, "allocatedMinor": 53532,
     "bills": [{"billId": "<uuid>", "billNumber": "JCC-5521", "kind": "INVOICE", "netMinor": 120000}]}
  ],
  "landedValueMinor": 1094580,
  "base": {"previousCostMinor": 3840, "previousCostRowId": "<uuid>", "onHandQty": 85,
           "snapshotStatementId": "<uuid>", "snapshotDate": "2026-11-21"},
  "newCostMinor": 4372,
  "rounding": "HALF_UP"
}
```

Rules (also 5.3): goods `unitCostMinor` = `round_half_up(valueMinor / qty)`, for display. One allocation per component
with a non-zero total; `bills[].netMinor` is the sum of that bill's lines of the component (negative for a CREDIT_NOTE)
and `componentNetMinor` their sum. Methods by component are fixed in R2c: FREIGHT by QUANTITY, CUSTOMS by VALUE,
CLEARANCE by VALUE, OTHER by VALUE (a bill line's `costComponent`, 3.4). `newCostMinor = round_half_up((onHandQty *
previousCostMinor + landedValueMinor) / (onHandQty + qty))` in exact integer arithmetic; `landed_unit_cost_minor`
(column) = `round_half_up(landedValueMinor / qty)`, for display only. The base never includes a LANDED row of the same
consignment.

### 3.3 Canonical line payloads of the new intake kinds (`intake.v_statement_line.payload`)

Java records in `app.mizan.intake.lines` (the sealed canonical-line interface, PRODUCT 3 module 4), serialized as the
`payload` JSON; `amount_minor` of the statement line = the signed effect on the counterparty balance (+ = owed to the
merchant), so the R1 oracles (footer, running balance) work unchanged.

| Kind | Record | Members |
|---|---|---|
| WALLET | `WalletLine` | `lineType (COD_CREDIT, PAYMENT_CREDIT, FEE, PAYOUT, ADJUSTMENT, CARRY_FORWARD_DEFICIT), txnDate, orderRef, awb, carrierCode, transactionRef, feeType (SHIPPING_LABEL, RETURN_LABEL, COD_FEE, PAYMENT_FEE, SUBSCRIPTION, OTHER), netMinor, vatMinor, payoutRef, balanceAfterMinor` |
| PAYOUT | `PayoutLine` | `lineType (CAPTURE, REFUND, CHARGEBACK, CHARGEBACK_REVERSAL, CHARGEBACK_FEE, ADJUSTMENT, CARRY_FORWARD_DEFICIT), txnDate, orderRef, transactionRef, parentTransactionRef, caseRef, grossMinor (signed), feeMinor, feeVatMinor, netMinor (signed), reference` |
| MARKETPLACE | `MarketplaceLine` | `lineType (SALE, RETURN, REIMBURSEMENT, FEE, RESERVE_HELD, RESERVE_RELEASED, CARRY_FORWARD, ADJUSTMENT), txnDate, orderRef, lineNo, sku, qty, grossMinor (VAT-inclusive, SALE/RETURN), feeType (REFERRAL, FULFILMENT, STORAGE, OTHER), feeNetMinor, feeVatMinor, reference (the statement key a RESERVE_RELEASED or CARRY_FORWARD line refers to)` |
| AD_SPEND | `AdSpendLine` | `spendDate, platform (META, TIKTOK, GOOGLE), campaign, channel (SHOPIFY, SALLA), spendMinor, currency` |
| STOCK_SNAPSHOT | (R2b's line) | r2b.md 3.5's payload `{"sku", "location", "qtyOnHand"}`; R2c only reads it (5.3), seam G7 |

Statement headers use R1's columns: `statement_ref` (`SAL-PO-20261129`, `KP-PO-20261201`, `SQ-20261122`,
`ADS-META-EG-2026-11`, ...), `statement_key` = `{providerCode}:{statementRef}`, `period_start/end`, `statement_date`
(the payout or statement day), `opening_balance_minor` / `closing_balance_minor` (WALLET: required; the running-balance
oracle checks `opening + sum(amount) = closing` and `balanceAfterMinor` per line), `declared_net_minor` (the payout
amount; PAYOUT and MARKETPLACE: the footer or summary "net payable", negative allowed).

### 3.4 Received document (`app.mizan.tax.ReceivedDocument`, the `payload` of `tax.e_invoice_document`)

```
ReceivedDocument(String sourceFormat, String internalId, String externalUuid, LocalDate issuedOn,
                 String issueTime, String typeCode, String invoiceSubtype, Party seller, Party buyer, String currency,
                 long netMinor, long vatMinor, long totalMinor, String consignmentRef, List<Line> lines)
Party(String name, String vatNumber, String crNumber, String city, String countryCode)
Line(int lineNo, String description, String itemCode, String sku, BigDecimal quantity, String unitType,
     long unitPriceMinor, long discountMinor, long netMinor, String taxCategory, String taxCode, int vatRateBp,
     long vatMinor, String costComponent)
```

Line fields use the names of R2a's `lines` JSON (docs/spec/r2a.md 2.5) where the concept is the same: `itemCode` =
`cac:Item/cac:SellersItemIdentification/cbc:ID`; `sku` = `itemCode` when it is a SKU of the entity's catalog, else null;
`unitType` = the `unitCode` attribute of `cbc:InvoicedQuantity`; `discountMinor` = the line's allowances
(`cac:AllowanceCharge` with `ChargeIndicator` false), 0 when none; `taxCategory` = `cac:ClassifiedTaxCategory/cbc:ID`
(S, Z, E, O); `taxCode` = the Mizan code (S at 15% -> `KSA-VAT-15-IN`, E -> `KSA-EXEMPT`, Z and O ->
`KSA-OUT-OF-SCOPE`), which R2a's draft-bill job copies to the bill line.

`costComponent` is `GOODS` (a line with a SKU from the entity's catalog), `FREIGHT`, `CUSTOMS`, `CLEARANCE` or `OTHER`;
the UBL parser derives it from the supplier party's `settings.costComponent` (seeded: REDSEA-FRT = FREIGHT, JED-CLEAR =
CLEARANCE, ZATCA = CUSTOMS) unless the line has a SKU. `BigDecimal` exists only at the parse boundary (quantity from
`cbc:InvoicedQuantity`); amounts are converted with `RoundingMode.UNNECESSARY` (a UBL amount with more decimals than the
currency fails `UBL_AMOUNT_SCALE`). R2a's ETA parser produces the same record for ETA documents (docs/spec/r2a.md 2.5),
so R2a's draft-bill job reads one shape for both countries (seam G1).

### 3.5 Contract `terms` of the new provider kinds (`settlement.provider_contract.terms`)

Common members as R1 (currency, VAT, rounding, tolerance, claim windows, liability rule, response time, calendar,
`expectedLagBd`, `graceBd`). Kind-specific members:

```json
// PLATFORM_WALLET (SALLA, contract version 1, effective 2026-09-01)
{"labelRates": [{"zone": "RIYADH", "maxGrams": 1000, "amountMinor": 2100}, {"zone": "WESTERN", "maxGrams": 1000,
  "amountMinor": 2400}, {"zone": "EASTERN", "maxGrams": 1000, "amountMinor": 2400}, {"zone": "OTHER", "maxGrams": 1000,
  "amountMinor": 2900}], "extraKgMinor": 300, "returnLabel": "OUTBOUND_ZONE_RATE",
 "codFee": {"flatMinor": 500}, "paymentFee": {"bp": 220, "flatMinor": 100}, "vatBp": 1500,
 "payout": {"cycle": "PER_STATEMENT", "days": ["SUN", "WED"], "minimumMinor": 10000, "remitsTo": "NNB-SAR"},
 "carrierHandOverLagBd": 2, "graceBd": 1}
// GATEWAY (KEMETPAY, effective 2026-11-01)
{"captureFee": {"bp": 275, "flatMinor": 250}, "refundFee": {"bp": 0, "flatMinor": 0}, "chargebackFeeMinor": 15000,
 "vatBp": 1400, "payout": {"cycle": "WEEKLY", "cycleEndDay": "SAT", "payoutDay": "TUE", "minimumMinor": 0,
 "remitsTo": "ALX-EGP"}, "tolerance": {"minor": 100, "bp": 0}}
// GATEWAY (SAHL, BNPL layout, effective 2026-11-01)
{"captureFee": {"bp": 450, "flatMinor": 0}, "vatBp": 1400, "payout": {"cycle": "WEEKLY", "cycleEndDay": "SAT",
 "payoutDay": "THU", "minimumMinor": 0, "remitsTo": "ALX-EGP"}}
// MARKETPLACE (SOUQLY, effective 2026-11-01)
{"referralBp": 1000, "fulfilmentPerItemMinor": 1200, "vatBp": 1400, "pricesIncludeVat": true,
 "reserve": {"bp": 500, "holdWeeks": 3}, "payout": {"cycle": "WEEKLY", "cycleEndDay": "SAT", "statementOffsetDays": 3,
 "payoutOffsetDays": 5, "remitsTo": "ALX-EGP"}}
```

Fees are computed exclusive of VAT; each fee's VAT = `round_half_up(fee * vatBp / 10000)`, as R1. Weekly cycles run
Sunday-Saturday; a payout day that is not a business day of the provider's calendar moves to the next business day.

### 3.6 Treasury JSON (`forecast_run`)

```json
// scenario (request parameters of GET /api/treasury/forecast and echoed in its response; the only type in R2c)
{"type": "PROVIDER_DELAY", "providerPartyId": "<uuid>", "delayBusinessDays": 5}

// inputs
{"asOf": "2026-12-02", "entityId": "<uuid>", "currency": "EGP", "simulations": 2000, "seed": 7262193811,
 "opening": [{"moneyAccountId": "<uuid>", "code": "PCB-EGP", "bookMinor": 0}],
 "lagModels": [{"providerPartyId": "<uuid>", "hop": "DELIVERY_TO_STATEMENT", "source": "HISTORY", "sampleSize": 412,
                "p10Bd": 2, "p50Bd": 4, "p90Bd": 6, "maxBd": 9}],
 "schedules": [{"providerPartyId": "<uuid>", "payoutCycle": "PER_STATEMENT", "payoutDays": ["SUN", "WED"]}],
 "expectationSources": [{"relation": "payables.v_cash_expectation", "rows": 41}],
 "estimates": [{"key": "VAT:EG01:2026-11", "amountMinor": 0, "dueDate": "2026-12-31", "basis": "LEDGER_VAT_BALANCE"}],
 "overdue": {"count": 3, "amountMinor": 0}}

// weeks[i]
{"week": 2, "start": "2026-12-06", "end": "2026-12-12",
 "inflows": {"p10Minor": 0, "p50Minor": 0, "p90Minor": 0, "meanMinor": 0,
             "byProvider": [{"providerPartyId": "<uuid>", "providerCode": "NILE", "category": "COURIER_REMITTANCE",
                             "p10Minor": 0, "p50Minor": 0, "p90Minor": 0, "meanMinor": 0}]},
 "outflows": {"totalMinor": 0, "byCategory": [{"category": "PAYROLL", "amountMinor": 0, "count": 1}]},
 "net": {"p10Minor": 0, "p50Minor": 0, "p90Minor": 0},
 "closing": {"p10Minor": 0, "p50Minor": 0, "p90Minor": 0}}

// items[j]
{"source": "OPEN_ITEM", "key": "SHIPMENT:NE300112345", "category": "COURIER_REMITTANCE", "providerPartyId": "<uuid>",
 "amountMinor": 0, "ageBd": 2, "p10Date": "2026-12-06", "p50Date": "2026-12-08", "p90Date": "2026-12-10",
 "p50Week": 2, "overdue": false}

// accuracy (written by treasury.evaluate-accuracy)
{"scoredThrough": "2026-11-28", "weeks": [{"week": 1, "actualMinor": 0, "p50Minor": 0, "absErrorMinor": 0,
 "withinBand": true}], "wapeBp": 0, "coverageBp": 0, "label": "SIMULATED_HISTORY"}
```

Inflow categories: `COURIER_REMITTANCE` (COURIER, AGGREGATOR, OWN_RIDERS), `PLATFORM_PAYOUT`, `GATEWAY_PAYOUT`,
`MARKETPLACE_PAYOUT`. Outflow categories: those of 3.1 plus `PROVIDER_PAYABLE` (a `PROVIDER_AP:` item expected to be
paid in cash rather than netted). Seed of a run = the first 8 bytes of SHA-256 over `entityId|asOf|kind|scenario`
(`kind` = SNAPSHOT, BACKTEST or LIVE; `scenario` = the canonical scenario JSON or `null`) read as a signed long, so a
rerun gives the same numbers. `items` carries every item of the run up to 5,000 (largest amounts first);
`inputs.overdue` and per-week totals always cover all items. Every `...Minor` is an integer in `currency`.

## 4. Business events and posting rules

Rows to add to SPEC 4.3. Account names are system keys (codes in 2.2). Every line that touches a control account carries
the key shown; a line whose amount is 0 is skipped (R1's AST drops zero NORMAL lines, docs/spec/ledger.md 12.3).
Statement events use R1's key form `{type}:{statementId}` (`BusinessEventDraft.of`); the payment events use the
canonical `BusinessEventDraft` constructor with the key below and the order as source (`sourceType` `sales_order`,
`sourceId` the order id). Amounts are minor units in the entity's functional currency (SAR for SA01, EGP for EG01); no
R2c event crosses currencies. The same rules are installed in the EG and KSA system rulesets (2.3); VAT amounts always
come from the payload (producers compute them with the contract's `vatBp` and HALF_UP), so the rules carry no rate.

### 4.1 New events

| Event type (producer) | Event key | Payload members | Posts |
|---|---|---|---|
| `PaymentCaptured` (commerce) | `PaymentCaptured:{providerCode}:{transactionRef}` | `orderId, orderNumber, providerPartyId, providerCode, transactionRef, paymentMethod, capturedOn, amountMinor` | Dr GATEWAY_CLEARING [`PSPTX:{providerCode}:{transactionRef}`] / Cr CUSTOMER_PREPAYMENTS [`DEPOSIT:{orderId}`] |
| `GatewayRefundIssued` (commerce) | `GatewayRefundIssued:{providerCode}:{transactionRef}` | `orderId, orderNumber, providerPartyId, providerCode, transactionRef, parentTransactionRef, refundedOn, amountMinor, reason (CANCELLED/RTO/UNDELIVERED)` | Dr CUSTOMER_PREPAYMENTS [`DEPOSIT:{orderId}`] / Cr GATEWAY_CLEARING [`PSPTX:{providerCode}:{transactionRef}`] (a credit-side item the payout's REFUND line clears) |
| `WalletStatementVerified` (settlement) | `WalletStatementVerified:{statementId}` | `statementId, statementKey, providerPartyId, providerCode, statementDate, periodStart, periodEnd, openingMinor, closingMinor, credits[{lineId, kind (COD_CREDIT/PAYMENT_CREDIT), awb, shipmentId, orderId, transactionRef, amountMinor}], fees[{lineId, feeType, feeAccountKey, awb, orderId, netMinor, vatMinor}], payouts[{lineId, payoutRef, payoutDate, amountMinor}], carryForward[{lineId, fromStatementKey, amountMinor}], deficitMinor` | see 4.2 |
| `PayoutVerified` (settlement) | `PayoutVerified:{statementId}` | `statementId, statementKey, providerPartyId, providerCode, payoutRef, statementDate, payoutDate, netMinor (signed), captures[{lineId, transactionRef, orderId, grossMinor, feeMinor, feeVatMinor}], refunds[{lineId, transactionRef, parentTransactionRef, orderId, grossMinor, feeMinor, feeVatMinor}], chargebacks[{lineId, caseRef, transactionRef, orderId, amountMinor}], chargebackReversals[{lineId, caseRef, orderId, amountMinor}], chargebackFees[{lineId, caseRef, orderId, feeMinor, feeVatMinor}], feeRefunds[{lineId, reference, feeMinor, feeVatMinor}], carryForward[{lineId, fromStatementKey, amountMinor}]` | see 4.3 |
| `MarketplaceStatementVerified` (settlement) | `MarketplaceStatementVerified:{statementId}` | `statementId, statementKey, providerPartyId, providerCode, statementDate, periodStart, periodEnd, payoutRef, netMinor (signed), sales[{lineId, orderRef, lineNo, sku, qty, grossMinor, netMinor, vatMinor, taxCode, costMinor}], returns[same members], reimbursements[{lineId, orderRef, amountMinor}], fees[{lineId, orderRef, feeType, netMinor, vatMinor}], reserveHeld[{lineId, amountMinor}], reserveReleased[{lineId, fromStatementKey, amountMinor}], carryForward[{lineId, fromStatementKey, amountMinor}]` | see 4.4 |

### 4.2 `WalletStatementVerified`

| Payload part | Debit | Credit |
|---|---|---|
| credit COD_CREDIT | PLATFORM_WALLET [`WALLET:{providerCode}`] | CASH_AT_COURIER [`SHIPMENT:{awb}`], overflow `OVERPAY:{statementKey}` (R1 mechanism) |
| credit PAYMENT_CREDIT | PLATFORM_WALLET [`WALLET:{providerCode}`] | GATEWAY_CLEARING [`PSPTX:{providerCode}:{transactionRef}`], overflow `OVERPAY:{statementKey}` |
| fee | `feeAccountKey` net (`COURIER_FEES_DELIVERY` for SHIPPING_LABEL, `COURIER_FEES_RETURN` for RETURN_LABEL, PLATFORM_FEES otherwise); INPUT_VAT_PENDING vat [`FEEINV:{providerCode}:{yyyy-mm of statementDate}`] | PLATFORM_WALLET gross [`WALLET:{providerCode}`] |
| payout | PAYOUT_IN_TRANSIT [`PAYOUT:{providerCode}:{payoutRef}`] | PLATFORM_WALLET [`WALLET:{providerCode}`] |
| carryForward (a previous statement's deficit recovered from this cycle) | PROVIDER_PAYABLE [`PROVIDER_AP:{fromStatementKey}`] | PLATFORM_WALLET [`WALLET:{providerCode}`] |
| `deficitMinor` > 0 (closing balance below zero) | PLATFORM_WALLET [`WALLET:{providerCode}`] | PROVIDER_PAYABLE [`PROVIDER_AP:{statementKey}`] |

Fee VAT of every new provider kind waits on `FEEINV:` like R1's courier fees (D27). Settlement computes
`deficitMinor = max(0, -closingMinor)` and checks before submitting that the ledger's `WALLET:{providerCode}` balance
plus the statement's net movement equals `max(closingMinor, 0)`; a difference raises STATEMENT_GAP (the R1 type) and
posts nothing (D20).

### 4.3 `PayoutVerified` (card gateway and BNPL payouts)

| Payload part | Debit | Credit |
|---|---|---|
| `netMinor` > 0 | PAYOUT_IN_TRANSIT net [`PAYOUT:{providerCode}:{payoutRef}`] | |
| `netMinor` < 0 | | PROVIDER_PAYABLE -net [`PROVIDER_AP:{statementKey}`] |
| capture | GATEWAY_FEES fee; INPUT_VAT_PENDING feeVat [`FEEINV:{providerCode}:{yyyy-mm}`] | GATEWAY_CLEARING gross [`PSPTX:{providerCode}:{transactionRef}`], overflow `OVERPAY:{statementKey}` |
| refund | GATEWAY_CLEARING gross [`PSPTX:{providerCode}:{transactionRef}`]; GATEWAY_FEES fee, INPUT_VAT_PENDING feeVat (if any) | |
| chargeback | CHARGEBACKS_IN_DISPUTE [`CHARGEBACK:{providerCode}:{caseRef}`] | |
| chargeback reversal | | CHARGEBACKS_IN_DISPUTE [`CHARGEBACK:{providerCode}:{caseRef}`] |
| chargeback fee | CHARGEBACK_FEES fee; INPUT_VAT_PENDING feeVat [`FEEINV:{providerCode}:{yyyy-mm}`] | |
| fee refund (a GATEWAY_FEE_MISMATCH recovered on a later payout) | | GATEWAY_FEES fee; INPUT_VAT_PENDING feeVat [`FEEINV:{providerCode}:{yyyy-mm}`] |
| carryForward | PROVIDER_PAYABLE [`PROVIDER_AP:{fromStatementKey}`] | |

A refund line whose key has no credit-side item (a delivered order refunded at the gateway) stays an open debit item on
`PSPTX:{providerCode}:{refundRef}` until R2a's customer refund credits it (seam G4). Balance: net = captures - fees -
fee VAT - refunds - chargebacks - chargeback fees - their VAT + reversals + fee refunds - carry-forward, which
settlement checks against the file's footer before submitting (else DOES_NOT_FOOT, R1).

### 4.4 `MarketplaceStatementVerified`

| Payload part | Debit | Credit |
|---|---|---|
| `netMinor` > 0 | PAYOUT_IN_TRANSIT [`PAYOUT:{providerCode}:{payoutRef}`] (`payoutRef` = the statement ref) | |
| `netMinor` < 0 | | PROVIDER_PAYABLE -net [`PROVIDER_AP:{statementKey}`] |
| sale | COGS costMinor | SALES net; OUTPUT_VAT vat; INVENTORY costMinor |
| return | SALES_RETURNS net; OUTPUT_VAT vat; INVENTORY costMinor | COGS costMinor |
| reimbursement | | MARKETPLACE_REIMBURSEMENTS |
| fee | MARKETPLACE_FEES net; INPUT_VAT_PENDING vat [`FEEINV:{providerCode}:{yyyy-mm}`] | |
| reserve held | MARKETPLACE_RESERVE [`RESERVE:{statementKey}`] | |
| reserve released | | MARKETPLACE_RESERVE [`RESERVE:{fromStatementKey}`] |
| carryForward | PROVIDER_PAYABLE [`PROVIDER_AP:{fromStatementKey}`] | |

Settlement derives, per item line: `vatMinor = round_half_up(grossMinor * vatBp / (10000 + vatBp))`,
`netMinor = grossMinor - vatMinor`, `taxCode` = the entity's standard output code (`EG-VAT-14`), `costMinor = qty *
commerce.fn_unit_cost(entity, sku, txnDate)` (0 with a warning on the statement when no cost exists). Marketplace sales
are recognized on the statement (Souqly owns the customer order; there is no commerce order, D21).

### 4.5 Extended R1 events (additive members; R1 producers send the defaults)

| Event | Added members (default) | Posting change |
|---|---|---|
| `OrderDelivered`, `PartialDelivery`, `ExchangeDelivered` (commerce) | `prepaidMinor` (0), `paymentMethod` ("COD"), `channel` ("SHOPIFY") | new line Dr CUSTOMER_PREPAYMENTS `prepaidMinor` [`DEPOSIT:{orderId}`]; `codFinalMinor` is 0 for a fully prepaid order (its CASH_AT_COURIER line is skipped). `prepaidMinor = min(captured - refunded, delivered gross)`; a prepayment exceeding the delivered gross stays on `DEPOSIT:` until a refund (D22) |
| `WriteOffApproved` (disputes) | `component` value `CHARGEBACK`; R1's optional `receivableKey` carries `CHARGEBACK:{providerCode}:{caseRef}` | `component = CHARGEBACK`: Dr CHARGEBACK_LOSSES / Cr `keyOf(receivableKey)` = CHARGEBACKS_IN_DISPUTE [`receivableKey`] |
| `ClaimRecovered` (disputes) | `allocations[].feeAccountKey` (default `COURIER_FEES_{feeType}`, R1's rule) | fee allocations credit `feeAccountKey` (GATEWAY_FEES for a gateway claim) instead of `COURIER_FEES_{feeType}` |

`GATEWAY_FEE_MISMATCH` exceptions book no receivable (fees post as charged, like R1's FEE_OVERCHARGE), so their
write-off posts nothing and their recovery credits GATEWAY_FEES (on a payout: `feeRefunds`; by credit note:
`ClaimRecovered`). Landed cost and ad-spend allocation post no journal (landed cost changes the SKU cost used by later
deliveries; the bills themselves post through R2a; ad spend posts through R2a's card statements, D8).

### 4.6 Revisions of the new statement kinds

Not posted in R2c: when a WALLET, PAYOUT or MARKETPLACE statement with revision > 1 is published, settlement posts
nothing, keeps every `settlement_line` of the revision in R1's status `HELD` and leaves the statement
PUBLISHED; the statement detail says a manual journal is needed. The seed plants no such revision (D23).

## 5. Jobs

Rows to add to SPEC 4.2. Payload records live in the API package named in the payload column; every handler is
idempotent (a retry or a duplicate job changes nothing the second time).

| Job type | Enqueued by | Handled by | Payload (record) |
|---|---|---|---|
| `settlement.process-statement` (R1, widened) | intake on publish, kinds REMITTANCE, WALLET, **PAYOUT, MARKETPLACE** | settlement, dispatching by kind (5.4) | `intake.StatementPublished` (R1) |
| `profitability.process-ad-spend` | intake on publish, kind AD_SPEND | profitability (5.2) | `intake.StatementPublished` |
| `profitability.orders-changed` | commerce, after every committed change to an order, its shipments or its payment transactions (plain `enqueue`, one job per processed webhook) | profitability (5.1) | `commerce.OrdersChanged(UUID entityId, List<UUID> orderIds)` |
| `profitability.events-posted` | the posting worker (postingrules), once per posted batch and entity that contains an event of the list below, in the batch's transaction | profitability (5.1, 5.3) | `ledger.EventsPosted(UUID entityId, List<UUID> businessEventIds)` (a ledger record, so postingrules needs no new dependency) |
| `profitability.rebuild` | seed builder (after loading), tests | profitability: recompute every order with `order_date` in range and every ad-spend day in range | `profitability.RebuildMargins(UUID entityId, LocalDate from, LocalDate to)` |
| `commerce.apply-landed-cost` | profitability's landed-cost engine (5.3) | commerce: insert the LANDED `product_cost` rows (a unique-key conflict = already applied, success) | `commerce.LandedCostApplication(UUID entityId, String consignmentRef, UUID triggerEventId, LocalDate effectiveFrom, List<LandedCostRow> rows)`; `LandedCostRow(String sku, long newCostMinor, long previousCostMinor, UUID previousCostRowId, long onHandQty, long consignmentQty, long landedValueMinor, long landedUnitCostMinor, JsonNode components)` |
| `treasury.run-forecast` | treasury: its `ClockAdvanceListener` (SNAPSHOT) and the public API `treasury.ForecastRuns.queueBacktest(UUID entityId, LocalDate sunday)` (BACKTEST: inserts the QUEUED row, unique per date, and enqueues; called by the seed builder and by R3, r3.md 15.5; integration 4.5) | treasury forecast engine (5.5) | `treasury.RunForecast(UUID forecastRunId)` |
| `treasury.evaluate-accuracy` | treasury (`ClockAdvanceListener`, after each run completes; `enqueueOnce` key `{entityId}`) | treasury (5.6) | `treasury.EvaluateAccuracy(UUID entityId)` |
| `disputes.raise-exceptions` (R1) | settlement: new types CHARGEBACK, GATEWAY_FEE_MISMATCH, and R1's FEE_OVERCHARGE, UNKNOWN_SHIPMENT, STATEMENT_GAP for the new kinds | disputes | `disputes.RaiseExceptions` (R1) |
| `disputes.record-statement-recovery` | settlement, for CHARGEBACK_REVERSAL lines and fee refunds that cite an exception | disputes (7.3) | `disputes.StatementRecovery(UUID entityId, String evidenceKey, UUID statementId, UUID statementLineId, long amountMinor, String currency, LocalDate documentDate)` |
| `payables.create-draft-bill` (R2a's job, r2a.md 5.1; seam G1) | tax, after a UBL document parses (E5) | payables (R2a): links or drafts the bill, then enqueues R2a's `tax.link-bill`, which sets `bill_id` | R2a's `tax.ReceivedDocumentParsed(entityId, documentId, sourceFormat, documentType, status, counterpartyPartyId, issuerTaxId, issuerName, internalId, issuedOn, currency, document)`; R2c fills `sourceFormat` UBL_2_1, `status` null, `document` = the 3.4 record |

The event types that trigger `profitability.events-posted` (a constant list in postingrules,
`ProfitabilityFeed.EVENT_TYPES`): OrderDelivered, PartialDelivery, ExchangeDelivered, RefusalFeeCollected,
ReturnPickupRefundPaidByCourier, CashCollected, RemittanceVerified, StatementRevised, ClaimRecovered, WriteOffApproved,
PaymentCaptured, GatewayRefundIssued, WalletStatementVerified, PayoutVerified, MarketplaceStatementVerified, and R2a's
BillApproved, CreditNoteApproved and BillVoided (landed cost). This follows SPEC 4.1's rule of the build: modules talk
through views, functions, jobs, `BusinessEvents.submit` and platform SPIs only, so no ledger-level listener SPI is
introduced (D24).

### 5.1 Order margin computation (`profitability.orders-changed`, `profitability.events-posted`)

1. Resolve the affected order keys: `orderIds` directly; for events, read `ledger.v_business_event` by id and
   take `orderId` (commerce events, PaymentCaptured, GatewayRefundIssued), `shipmentId`/`awb` mapped through
   `commerce.v_shipment` (R1 statement events), `credits/captures/refunds/chargebacks[].orderId` (R2c settlement
   events), `MKT:{providerCode}:{orderRef}` for every item of a MarketplaceStatementVerified.
2. For each key, in order-key order, compute all rows from the sources (no locks), then in one statement delete the
   key's rows that are no longer produced and upsert the rest on `order_margin_grain_key`. Two jobs computing the same
   order converge (same sources, same result); the later commit wins with identical content.
3. Sources for `ORDER:{orderId}`: `commerce.v_order_attribute`, `v_order_line`, `v_shipment`, `v_shipment_line`,
   `v_payment_transaction`; posted commerce events of its shipments and payment transactions
   (`ledger.v_business_event` by `source_type`/`source_id`, index `business_event_source_idx`); posted charges
   in `settlement.v_order_charge` by `order_id` and `awb`; `disputes.v_exception` for write-offs and recoveries by AWB
   (ACTUAL OTHER).
4. Components (amounts in functional currency; fees always net of VAT, because fee VAT is recoverable input VAT):

| Component | ACTUAL from | ESTIMATED when |
|---|---|---|
| REVENUE | delivered lines' `netMinor` + shipping income net + refusal-fee net (posted commerce events) | outcome PENDING: order lines' net + shipping net (the order as placed) |
| RETURNS | returned lines of ExchangeDelivered and ReturnPickupRefund (negative net) | never |
| COGS | `-costMinor` of delivered lines, `+costMinor` of returned lines (posted events) | PENDING or LOST: `-qty x commerce.fn_unit_cost(entity, sku, order_date)` |
| SHIPPING_FEE, RETURN_FEE, COD_FEE | `settlement.v_order_charge` fee rows (fee types DELIVERY/SHIPPING_LABEL -> SHIPPING_FEE; RETURN/RETURN_LABEL/REFUSAL -> RETURN_FEE; COD/COD_FEE -> COD_FEE) | no posted charge yet and the shipment was picked up: `settlement.fn_estimate_fees` for the shipment's provider, carrier, zone, weight, COD and outcome (RTO: outbound + return fee: two-way shipping, no revenue) |
| PAYMENT_FEE | gateway capture and refund fees, Salla PAYMENT_FEE (v_order_charge) | prepaid order with a capture and no payout yet: `settlement.fn_estimate_fees` on the gateway contract (outcome `CAPTURE`) |
| PLATFORM_FEE, MARKETPLACE_FEE | v_order_charge (platform SUBSCRIPTION/OTHER, marketplace REFERRAL/FULFILMENT/STORAGE) | never |
| CHARGEBACK | `-amount - fee + reversal` from v_order_charge | never |
| AD_SPEND (ALLOCATED) | the order's share from 5.2 | n/a |
| OTHER | COD write-offs (`-`), claim recoveries allocated to the AWB (`+`) | never |

5. Order-level amounts are split to the order's lines with `Allocation.largestRemainder(amount, line gross weights)`
   (line order = `line_no`; D18), so SKU roll-ups add up to order totals exactly. Dimensions: `channel`,
   `payment_method` (= `coalesce(payment_instrument, payment_method)`, D40), `payment_class` (= R1's `payment_method`),
   `region` (`ship_region`), `order_date` from the order; `provider_party_id`,
   `carrier_party_id` from the first forward shipment; `outcome` from the shipments (DELIVERED, PARTIAL, EXCHANGE, RTO =
   returned undelivered, LOST, CANCELLED = cancelled before pickup, else PENDING); `outcome_date` = delivered/returned
   date. Reference-only orders get no rows.
6. `MKT:{providerCode}:{orderRef}` rows come only from `settlement.v_order_charge` (SALE -> REVENUE net and COGS
   `-cost_minor`, RETURN -> RETURNS and `+cost_minor`, fees -> MARKETPLACE_FEE, REIMBURSEMENT -> OTHER `+`), channel
   SOUQLY, payment method MARKETPLACE, class PREPAID, outcome DELIVERED, region null, all ACTUAL.
7. Property (test 12.2): after any sequence of jobs, `order_margin` equals the result of `profitability.rebuild` over
   all dates, row for row (ignoring `id` and `computed_at`).

### 5.2 Ad-spend allocation (`profitability.process-ad-spend`)

For each `(channel, spendDate)` touched by the statement: `S` = the sum of `spendMinor` of every PUBLISHED-or-later
AD_SPEND line of the entity for that channel and day (all files, so a second file for the same day adds); the orders are
the entity's non-reference-only commerce orders of that channel with `ordered_on = spendDate` (cancelled ones included:
they consumed the spend), ordered by `order_number`. Each order gets `Allocation.largestRemainder(S, 1 per order)`; its
share is split to lines as in 5.1 step 5. No orders: one row `UNALLOCATED:{channel}:{spendDate}`, line `-`, component
AD_SPEND, provenance ALLOCATED, amount `-S`. An order created later for a day that has spend re-runs the day's
allocation (5.1 step 1 adds the day when an order's `ordered_on` has spend). A file whose currency differs from the
entity's functional currency is REJECTED by intake's template (`currency` constant), D8.

### 5.3 Landed cost (`profitability.events-posted` on BillApproved, CreditNoteApproved, BillVoided)

Allocation methods and the recompute-from-one-base rule: D31.

1. Read the bill and its lines (`payables.v_bill`, `payables.v_bill_line`, runtime SQL guarded by `to_regclass`, the
   columns of seam G2). No `consignment_ref` -> nothing.
2. Collect every bill of the entity with that consignment ref that is approved and not voided
   (`approved_on is not null and voided_on is null`) and in the entity's functional currency (another currency: skipped,
   audit `landed_cost.skipped` with the reason). Goods lines = lines with `cost_component = 'GOODS'` and a `sku` on
   bills of kind INVOICE or DEBIT_NOTE (several goods bills combine in `(bill_date, bill id, line_no)` order); cost
   lines = `FREIGHT`, `CUSTOMS`, `CLEARANCE`, `OTHER` on any kind, a CREDIT_NOTE's lines counting negative. A
   CREDIT_NOTE with a GOODS line skips the consignment (audit `landed_cost.skipped`; supplier returns of goods are out
   of scope). No goods line yet -> nothing (the goods bill's approval recomputes later).
3. Base per SKU: the `commerce.v_product_cost_history` row with the greatest `(effective_from, revision)` where
   `effective_from <=` the first goods bill's `bill_date` and `consignment_ref is distinct from` this consignment;
   on-hand = the sum of `qtyOnHand` (r2b.md's STOCK_SNAPSHOT payload) for the SKU in the entity's latest STOCK_SNAPSHOT
   statement (`intake.v_statement`, state PUBLISHED or later) with `period_end <=` that date, 0 when there is none (then
   the new cost is the landed unit cost).
4. A goods line's value is its `net_minor` and its quantity its `quantity` (a whole number; a fractional goods quantity
   skips the consignment with audit `landed_cost.skipped`). Cost lines are summed per component first; each component
   total is allocated over the goods lines with `Allocation.largestRemainder`: weights = quantities (FREIGHT) or values
   (CUSTOMS, CLEARANCE, OTHER); a negative component total skips the consignment (audit `landed_cost.skipped`); the
   engine asserts the sums before enqueueing.
5. Per goods line: `landedValueMinor = value + allocations`, new cost per 3.2, one `LandedCostRow` per SKU (a SKU on two
   goods lines: lines summed first). Enqueue `commerce.apply-landed-cost` with `effectiveFrom` = the event's document
   date (the approval or void date; never retroactive) and `triggerEventId` = the business event id.
6. BillVoided of a cost bill recomputes without it, and CreditNoteApproved recomputes with the credit (new LANDED rows;
   nothing is deleted).

### 5.4 Statement processing for the new kinds (`settlement.process-statement`)

Common: load the statement and its lines (`intake.v_statement_line`), the provider's contract in force on the statement
date, write `settlement_line` rows (match results, expected fees, variance, `line_kind`, refs, `open_item_key`), raise
exceptions, submit the event, move the statement PUBLISHED -> MATCHED -> POSTED (`intake.transition-statement`).

| Kind | Matching | Checks and exceptions |
|---|---|---|
| WALLET (Salla) | COD_CREDIT by AWB (exact, then normalized; carrier from `carrierCode`); PAYMENT_CREDIT by `transactionRef` in `commerce.v_payment_transaction` (provider SALLA); FEE by AWB or order number | label fee vs the contract's zone rate and weight (`labelRates`, `extraKgMinor`), COD fee, payment fee -> FEE_OVERCHARGE beyond tolerance; COD credit vs final COD -> SHORT_COLLECTION; unknown AWB -> UNKNOWN_SHIPMENT; opening balance vs the ledger -> STATEMENT_GAP (4.2) |
| PAYOUT (Kemet Pay, Sahl) | CAPTURE and REFUND by `transactionRef`; CHARGEBACK by `transactionRef` and `caseRef` | capture fee vs `captureFee` -> GATEWAY_FEE_MISMATCH when `abs(charged - expected) > tolerance` (exposure = difference + its VAT, evidence key `GWFEE:{providerCode}:{transactionRef}`); every CHARGEBACK line -> CHARGEBACK (exposure = amount + fee + fee VAT, evidence key `CHARGEBACK:{providerCode}:{caseRef}`); unknown transaction -> UNKNOWN_SHIPMENT with `transactionRef` evidence |
| MARKETPLACE (Souqly) | items by `orderRef` + `lineNo` (no commerce order: the statement is the source); RESERVE_RELEASED and CARRY_FORWARD by `reference` = an earlier statement key of the same provider | referral and fulfilment fees vs contract -> FEE_OVERCHARGE; a RESERVE_RELEASED or CARRY_FORWARD whose key has no open item -> STATEMENT_GAP; a reserve held != `round_half_up(sales gross x reserve bp)` -> FEE_OVERCHARGE with fee type RESERVE |

A CHARGEBACK_REVERSAL or a fee refund line citing an open exception enqueues `disputes.record-statement-recovery`. A
chargeback notice is the CHARGEBACK line of the payout file; there is no separate notice file (D26).

### 5.5 Forecast engine (`treasury.run-forecast`)

1. Move the run QUEUED -> RUNNING (compare-and-set on `version`). Weeks = `treasury.fn_forecast_weeks(as_of)`. The same
   engine (class `ForecastEngine`, pure Java over a `ForecastInputs` record loaded by `ForecastInputsLoader`) serves the
   live computation of 6.2 with `as_of = :today` and nothing written.
2. Opening = the book balance of each of the entity's money accounts (`banking.v_money_account`, ledger account) from
   `ledger.fn_account_balances(entity, as_of)`.
3. Open items: `ledger.v_open_item` with `closed_on is null` (SNAPSHOT and the live computation of 6.2) or
   `ledger.fn_open_items_as_of(entity, as_of)` (BACKTEST). Forecast prefixes: `SHIPMENT`, `REMIT`, `PAYOUT`, `WALLET`,
   `PSPTX` (debit items; credit items reduce the same payout), `RESERVE`, `PROVIDER_AP` (netted against the provider's
   next payout). Excluded: `CHARGEBACK`, `OVERPAY`, `DEPOSIT`, every other prefix. Provider: the item's `party_id`, else
   the shipment's provider (SHIPMENT), else the code inside the key.
4. Lag models (`treasury.v_lag_sample`, only `closed_on <= as_of` and `opened_on > as_of - 365`): per provider and hop,
   HISTORY when at least 30 samples, else CONTRACT = uniform over `[expectedLagBd, expectedLagBd + graceBd]` of
   `settlement.v_contract_terms` (for PAYOUT_TO_BANK without contract terms: 1 business day). Schedules from
   `settlement.v_contract_schedule`.
5. Monte Carlo (D28): `simulations` = 2,000, `java.util.SplittableRandom(seed)`; items in key order; per simulation and
   item one cash date in business days of the entity calendar:
   - courier `SHIPMENT`: age `a` = BD from `opened_on` to `as_of`; draw `d1` from the DELIVERY_TO_STATEMENT samples with
     `d1 > a` (none -> the item is OVERDUE: excluded from weeks, counted in `inputs.overdue`); statement date =
     `opened_on + d1`; draw `d2` (STATEMENT_TO_BANK); cash date = statement date + `d2`.
   - platform-wallet `SHIPMENT`: hand-over draw as `d1` (contract `carrierHandOverLagBd` + grace when no history);
     payout = the first contract payout day after the credit date whose cycle total reaches `minimumMinor` (cycle total
     = the simulated credits of that cycle plus the current wallet balance for the first cycle); cash date = payout + a
     PAYOUT_TO_BANK draw.
   - `REMIT`, `PAYOUT`: conditional draw on their age from STATEMENT_TO_BANK / PAYOUT_TO_BANK.
   - `WALLET`: the current balance leaves at the next payout day after `as_of` (minimum applies) + a bank draw.
   - `PSPTX`: the capture's Sunday-Saturday cycle pays on the contract payout day after the cycle end (if that day is
     not after `as_of`, the next business day) + a bank draw.
   - `RESERVE:{statementKey}`: released in the statement of the week `holdWeeks` after the holding statement's period
     end, paid on that statement's payout day + a bank draw.
   - `PROVIDER_AP:{statementKey}`: subtracted on the provider's next simulated payout date.
   - Scenario PROVIDER_DELAY (live computation only, 6.2): every cash date of the scenario provider's items moves by
     `delayBusinessDays` business days of the entity calendar.
   - Cash dates after week 13's end are dropped (counted in `inputs`).
6. Bands: per week (and per provider within the week) the 2,000 simulated inflow totals are sorted; P10/P50/P90 =
   nearest rank `ceil(p x N)` (1-based), mean = sum / N rounded HALF_UP. Items: p10/p50/p90 dates the same way.
7. Outflows (deterministic, identical in every simulation): rows of `payables.v_cash_expectation` and
   `tax.v_cash_expectation`, direction OUT; a `tax` row whose `reference` equals a `payables` row's is dropped (the
   payables row wins, integration 4.5); due before `as_of` -> week 1; after week 13 -> dropped. Treasury's own VAT
   estimate for every VAT period with no published row under its key (`VAT:{entityCode}:{periodCode}`, `periodCode`
   `yyyy-mm` for EG01, `yyyy-Qn` for SA01)
   and a due date inside the horizon: amount = minus the sum of `functional_amount_minor` of postings on the accounts
   with system keys OUTPUT_VAT (2200) and INPUT_VAT (1400, evidenced input VAT; INPUT_VAT_PENDING is left out because it
   is not reclaimable until evidenced) with `document_date` in the period (`ledger.v_posting` + `ledger.v_account`;
   skipped when not positive). Due rules from `classpath:/treasury/due-rules/{eg,ksa}.json`: EG monthly, due the last
   day of the next month; KSA quarterly (D30), due the last day of the month after the quarter; a due date that is not a
   business day moves to the previous business day. BACKTEST runs use inflows only (outflow sources are current-state),
   stated in `inputs`.
8. Closing band per simulation = opening + cumulative (inflows - outflows); P10/P50/P90 per week as in step 6. Write
   `inputs`, `weeks`, `items`, `snapshot_sha256`, `completed_at`, state COMPLETED (the trigger validates, MZ031). Any
   failure -> FAILED with `failure` = the problem code; the job does not retry a FAILED run.

### 5.6 Accuracy (`treasury.evaluate-accuracy`)

For every COMPLETED SNAPSHOT and BACKTEST run of the entity with a week that ended before the business date and is not
yet in `accuracy.weeks`: actual inflow of a week = the sum of `banking.v_match_item.amount_minor` (side OPEN_ITEM, key
prefix `REMIT`, `PAYOUT` or `PROVIDER_AP`) of `banking.v_match_group` rows in state APPROVED whose bank line
(`banking.v_bank_line`, through the group's BANK_LINE item) has `amount_minor > 0` and `value_date` in the week.
Forecast = the week's `inflows.p50Minor`. `wapeBp = round_half_up(10000 x sum|A - F| / sum|A|)` over scored weeks (null
when `sum|A| = 0`), `coverageBp` = share of scored weeks with `p10 <= A <= p90`, `label` = `SIMULATED_HISTORY` (every
number in the seed is generated; PORTFOLIO honesty rule).

### 5.7 Clock advance (treasury's `ClockAdvanceListener`)

For each entity: when `(from, to]` contains a Sunday, insert one SNAPSHOT run (QUEUED) as of the last Sunday in that
range (unique per date, so a repeated advance adds nothing) and enqueue `treasury.run-forecast`; always enqueue
`treasury.evaluate-accuracy`.

## 6. REST endpoints, permissions and problems

Conventions as SPEC 2: JSON money as `...Minor` integers with a `currency` sibling, dates ISO, the current entity from
`X-Mizan-Entity` (else the primary entity), problem+json errors, cursor pagination (`cursor`, `limit` <= 200, default
50), OpenAPI-first with generated TypeScript types. R2c adds **4 endpoints** (D33; integration 7.1-7.2: treasury 2 of
2, profitability 2 of 2). Its KSA evidence upload is a form of R2a's tax endpoint `POST /api/e-invoices` (tax #2,
counted for R2a), and every other R2c need extends an R1 endpoint additively (6.3).

### 6.1 Permissions and roles

| Permission (module) | owner | finance_manager | accountant | analyst | treasurer | auditor | admin |
|---|---|---|---|---|---|---|---|
| `treasury:read` (treasury) | x | x | x | x | x | x | |
| `profitability:read` (profitability) | x | x | x | x | | x | |
| `tax:read` (tax; R2a's row, integration 6.1) | x | x | x | x | x | x | |
| `tax:prepare` (tax; R2a's row, widened by R2b, integration 6.1) | | x | x | | | | |

None is an approval or money permission (`isApproval`, `isMoney` false). `Permission.MODULES` gains `treasury` and
`profitability` (R1 already has `tax`); `Permissions` gains the string constants; `RolesTest` encodes the rows. The KSA
evidence screen reads with `tax:read` and uploads with `tax:prepare`, so R2c adds no tax permission of its own;
identical wire names merge (integration 6.1). Existing permissions used by R2c: `commerce:read` (money journey,
products and costs), `settlement:read`, `contracts:manage` (contracts of the new kinds), `moneyaccounts:manage`
(NNB-SAR, ALX-EGP), `intake:upload` (all new file kinds), `claims:manage`, `writeoffs:request`, `writeoffs:approve`
(chargebacks).

### 6.2 New endpoints

| # | Method and path | Permission | Request | Response | Problems |
|---|---|---|---|---|---|
| E1 | `GET /api/treasury/cash-position` | `treasury:read` | none | 200 `CashPositionDto` | none beyond SPEC 2 (treasury and profitability exist in both modes, PRODUCT 1) |
| E2 | `GET /api/treasury/forecast` | `treasury:read` | query `runId` (uuid, optional: default the latest COMPLETED SNAPSHOT of the entity), `delayProviderPartyId` + `delayBusinessDays` (1..20, both or neither) | 200 `ForecastDto` | 404 `forecast_not_found` (no snapshot yet or unknown run), 400 `invalid_scenario` (provider without a contract for the entity, delay out of range, only one of the pair) |
| E3 | `GET /api/profitability/margins` | `profitability:read` | query `from`, `to` (required, at most 366 days), `dateBasis` (ORDER/OUTCOME, default ORDER), `dims` (1..3 of `channel, provider, carrier, sku, region, paymentMethod, paymentClass, outcome, month`), `mode` (GROUP/ROLLUP/CUBE, default GROUP), `provenance` (multi, default all), `outcome` (multi), `channel`, `providerPartyId`, `sku`, `paymentClass` | 200 `MarginCubeDto` | 400 `invalid_dimension`, 400 `invalid_range` |
| E4 | `GET /api/profitability/orders/{orderKey}` | `profitability:read` | path `orderKey` URL-encoded (`ORDER:{uuid}` or `MKT:{code}:{ref}`) | 200 `OrderMarginDto` | 404 `order_margin_not_found` |
| E5 (not a new path: R2a's tax endpoint #2, integration 7.1) | `POST /api/e-invoices` (Idem), multipart forms owned by R2c | `tax:prepare` | multipart, exactly one KSA form: part `file` (UBL XML, <= 2 MB), or fields `billId` (uuid) and `qrText` (1..1000 chars); R2a's JSON body `{"action": "SYNC"}` (ETA, 202) is the endpoint's other form | 201 `EInvoiceEvidenceDto`; 200 with `duplicateOf` for a byte-identical file or the same QR text on the same bill; a QR that does not decode still creates a row (status INVALID) | 400 `validation_failed` (both KSA forms or neither, or a KSA form on an entity whose country pack is not KSA), 400 `xml_doctype_forbidden` (any DOCTYPE: nothing stored), 400 `not_a_ubl_invoice` (well-formed XML whose root is not UBL 2.1 `Invoice`), 404 `bill_not_found`, 409 `duplicate_document` (same supplier, number and type, other bytes), 413 `file_too_large`, 415 `unsupported_media_type`, 422 `idempotency_key_reused`, 404 when the entity is FINANCE_OPS (`@RequiresMode(BOOKS)`) |

**DTOs** (records in each module's `web` package; field names are the JSON names):

- `CashPositionDto {asOf, entityId, entityCode, currency, accounts[{moneyAccountId, code, name, kind, bankName,
  ledgerAccountCode, bookMinor, bankClosingMinor, bankStatementEnd, unmatchedCount, unmatchedMinor, differenceMinor}],
  totalBookMinor, group{currency, totalMinor, eliminations: "NONE", entities[{entityId, code, name, currency, cashMinor,
  rate, rateDate, rateSource, convertedMinor, primary}], missingRates[entityCode]}}`. `cashMinor` = the sum of the
  entity's money accounts' book balances; `rate` = the latest `ledger.v_fx_rate` row of kind `SPOT` with `base_currency`
  = the entity currency, `quote_currency` = the group currency and `rate_date <= :today` (same currency: rate 1, source
  `SAME_CURRENCY`); `convertedMinor = round_half_up(cashMinor x rate)` (both currencies have 2 decimals; the code uses
  `Currencies.minorUnits` for the general case); a missing rate leaves `convertedMinor` null, lists the entity in
  `missingRates` and excludes it from `totalMinor`. `group.entities` lists the entities in the session scope (RLS).
  Group currency and rate rule: D29.
- `ForecastDto {run{id, kind, asOf, state, currency, completedAt, snapshotSha256, inputs, weeks[], items[] (first 500 by
  amount), itemsTruncated, accuracy}, runs[{id, kind, asOf, state, inflowP50TotalMinor, outflowTotalMinor,
  closingP50Week13Minor, overdueMinor, wapeBp, coverageBp, weeksScored, label}] (the entity's last 30 SNAPSHOT and all
  BACKTEST runs, newest first), scenario{type, providerPartyId, providerCode, delayBusinessDays, asOf, base{weeks[]},
  varied{weeks[]}, seed} | null}`. With scenario parameters the engine runs twice synchronously on the live ledger (base
  and varied, same seed, `kind` LIVE; p95 <= 2 s on the seed) and stores nothing; `run` stays the stored snapshot.
- `MarginCubeDto {currency, from, to, dateBasis, dims[], mode, rows[{keys{<dim>: value}, grouping{<dim>: boolean},
  orders, units, revenueMinor, returnsMinor, cogsMinor, shippingFeeMinor, returnFeeMinor, codFeeMinor, paymentFeeMinor,
  platformFeeMinor, marketplaceFeeMinor, chargebackMinor, adSpendMinor, otherMinor, contributionMinor, marginBp,
  estimatedMinor, allocatedMinor}], totals{same measures}, rowCap: 2000, truncated}`. SQL is built in Java from a
  whitelist of dimension columns (`month` = `date_trunc('month', order_date)`), `GROUP BY` / `ROLLUP (...)` /
  `CUBE (...)` with `GROUPING(col)` for the flags; `orders` = `count(distinct order_key)` without UNALLOCATED keys;
  `units` = `sum(delivered_qty) filter (where component = 'REVENUE')`; `contributionMinor` = sum of all components;
  `marginBp = round_half_up(10000 x contribution / (revenue + returns))`, null when that denominator is not positive;
  `estimatedMinor` / `allocatedMinor` = sums of the absolute amounts with that provenance. Provider and carrier keys
  return `{id, code}`.
- `OrderMarginDto {orderKey, orderId, orderNumber, channel, paymentMethod, paymentClass, region, outcome, orderDate,
  outcomeDate, provider{id, code}, carrier{id, code}, currency, lines[{lineKey, sku, qty, deliveredQty,
  components[{component, provenance, amountMinor, sources[{type, ref, amountMinor}]}], contributionMinor}],
  totals{<component>Minor..., contributionMinor, marginBp}, provenanceSummary{actualMinor, estimatedMinor,
  allocatedMinor}}`.
- `EInvoiceEvidenceDto {id, sourceFormat, internalId, externalUuid, issuedOn, documentType, typeCode, invoiceSubtype,
  counterparty{partyId, code, name} | null, issuerTaxId, issuerName, receiverTaxId, currency, netMinor, vatMinor,
  totalMinor, consignmentRef, evidenceStatus, checks[{code, outcome, expected, actual}], qrFields, billId,
  draftBillRequested, rawDocumentId, duplicateOf, createdAt, createdBy}`. Field names are the camelCase of the columns
  (r2a.md 2.5), so R2a's `EInvoiceDocument` can carry the same fields for KSA rows.

### 6.3 Additive changes to R1 endpoints (no new paths)

| Endpoint (owner) | Change |
|---|---|
| `GET /api/shipments/{id}/money-journey` (commerce) | `hops[]` gains kinds `WALLET_CREDIT`, `PAYOUT`, `CAPTURE`, `DEPOSIT_APPLIED`, `REFUND`; each hop `{kind, date, amountMinor, openItemKey, journalId, journalNumber, reference, state (DONE/PENDING)}` built from `ledger.v_posting` and `ledger.v_journal` only (7.6) |
| `GET /api/orders/{id}` (commerce) | adds `payment{class (R1 `paymentMethod` COD/PREPAID), instrument, gateway{id, code}, capturedMinor, refundedMinor, transactions[{kind, transactionRef, amountMinor, occurredOn}]}`, `platformInvoice{number, uuid, issuedAt}`, `region` |
| `GET /api/orders` (commerce) | filters `channel`, `paymentMethod` (R1 values COD/PREPAID) |
| `GET /api/products` (commerce) | `include=costs` adds `costHistory[{effectiveFrom, revision, unitCostMinor, source, consignmentRef, components}]`; filter `costSource=LANDED` (products with a LANDED row; the landed-cost tab of screen 38) |
| `GET /api/statements/{id}/settlement` (settlement) | rows add `lineKind, transactionRef, caseRef, payoutRef, sku, qty, openItemKey` (the order or marketplace order id stays in R1's `orderNumber`) |
| `GET /api/providers`, `PUT /api/providers/{id}/contract` (settlement) | the new kinds and their `terms` (3.5), validated per kind |
| `GET /api/open-items` (ledger) | filters `keyPrefix`, `itemKey` (if R1 lacks them) |
| `GET /api/auth/me` (platform) | `entities[{id, code, nameEn, nameAr, countryPack, mode, functionalCurrency, primary}]` |
| `GET /api/e-invoices` (R2a's tax endpoint #1, the one e-invoice list path, integration 4.2; seam G1) | filters `countryPack`, `evidenceStatus` (and R2a's `id` for a single full row; there is no detail path); KSA rows carry the R2c fields of `EInvoiceEvidenceDto` |

### 6.4 Idempotency and concurrency

E5 is `@Idempotent` (replay returns the first response; another body under the same key gives 422). The UBL upload is
also deduplicated by SHA-256 per entity (200 with `duplicateOf`). No R2c endpoint updates a versioned row, so no new
If-Match; ETags on E2 (`W/"{runId}-{version}"`) and E4 (hash of the rows' `computed_at`) allow 304s.

### 6.5 Problem types added to `SqlStateProblems`

| Source | Status, type | Whitelisted members |
|---|---|---|
| MZ030 | 409 `/problems/allocation-not-balanced` | `rule`, `sku` |
| MZ031 | 409 `/problems/forecast-snapshot-invalid` | `runId`, `rule` |
| constraint `product_cost_landed_source_key` | 409 `/problems/landed-cost-already-applied` | none |
| constraint `forecast_run_snapshot_key`, `forecast_run_backtest_key` | 409 `/problems/forecast-snapshot-exists` | none |
| constraints `e_invoice_document_ksa_number_key`, `e_invoice_document_uuid_key` (R2a's, if R2a maps it differently R2a's mapping wins) | 409 `/problems/duplicate-document` | none |
| MZ032 | 409 `/problems/payment-entry-invalid` | `rule`, `transactionRef` |
| constraint `sales_order_payment_check` | 409 `/problems/refund-exceeds-capture` | none |

## 7. State machines

Every transition is audited through `AuditLog.recordForEntity` (actor = the user, or `system()` for jobs). Each machine
gets a replay test (section 12.4).

### 7.1 Forecast run (`treasury.forecast_run.state`)

| From | To | Trigger | Audit action (data) |
|---|---|---|---|
| (none) | QUEUED | treasury `ClockAdvanceListener` (SNAPSHOT), seed builder (SNAPSHOT, BACKTEST) | `forecast.queued` (`kind`, `asOf`) |
| QUEUED | RUNNING | `treasury.run-forecast` | none (transient) |
| RUNNING | COMPLETED | `treasury.run-forecast`; trigger validates (MZ031) | `forecast.completed` (`kind`, `asOf`, `snapshotSha256`, `inflowP50TotalMinor`) |
| RUNNING | FAILED | `treasury.run-forecast` on error | `forecast.failed` (`failure`) |

Any other change raises MZ008 (rule `state_transition`). After COMPLETED only `accuracy` (and `version`) change, by
`treasury.evaluate-accuracy` (audit `forecast.scored`, data `weeksScored`, `wapeBp`). A FAILED run is not retried; the
next Sunday's snapshot is a new row.

### 7.2 E-invoice evidence (`tax.e_invoice_document.evidence_status`, R2c rows)

Set once when the row is created (E5) from the checks below; no later transition in R2c. The bill link is `bill_id`:
R2a's `tax.link-bill` job sets it for a UBL row after the draft-bill job; a QR row gets the checked bill at creation.
Audit: `einvoice.ubl_received` (`internalId`, `evidenceStatus`, `sha256`), `einvoice.qr_checked` (`billId`,
`evidenceStatus`).

Status: **INVALID** if a check with severity INVALID fails; else **MISMATCH** if a MISMATCH check fails; else
**VALID_WITH_WARNINGS** if a WARN check fails; else **VALID**. A draft bill is requested for VALID, VALID_WITH_WARNINGS
and MISMATCH UBL documents (the bill shows the mismatch; nothing is hidden), never for INVALID.

| # | Check code | Applies to | Rule | Severity on FAIL |
|---|---|---|---|---|
| 1 | `UBL_PROFILE` | UBL | `cbc:ProfileID` = `reporting:1.0` | WARN |
| 2 | `UBL_TYPE_CODE` | UBL | `cbc:InvoiceTypeCode` in 388, 381, 383 and its `name` matches `^0[12][0-9]{5}$` | INVALID |
| 3 | `UBL_AMOUNT_SCALE` | UBL | every amount has at most the currency's decimals | INVALID |
| 4 | `CURRENCY` | UBL | `cbc:DocumentCurrencyCode` = the entity's functional currency | MISMATCH |
| 5 | `SELLER_VAT_FORMAT` | UBL, QR | 15 digits, first and last `3` (UBL: seller `cac:PartyTaxScheme/cbc:CompanyID`; QR: tag 2) | INVALID |
| 6 | `BUYER_VAT_MATCHES_ENTITY` | UBL | buyer `CompanyID` = `legal_entity.settings.vatNumber` | MISMATCH |
| 7 | `VENDOR_KNOWN` | UBL | seller VAT = `tax_id` of a SUPPLIER or TAX_AUTHORITY party | WARN |
| 8 | `LINE_SUM` | UBL | sum of line `cbc:LineExtensionAmount` = `LegalMonetaryTotal/cbc:LineExtensionAmount` | MISMATCH |
| 9 | `TAX_SUM` | UBL | `TaxTotal/cbc:TaxAmount` = sum of `TaxSubtotal/cbc:TaxAmount`, and each subtotal = `round_half_up(TaxableAmount x Percent / 100)` | MISMATCH |
| 10 | `TOTALS_CONSISTENT` | UBL | `TaxExclusiveAmount + TaxAmount = TaxInclusiveAmount`; `PayableAmount = TaxInclusiveAmount - PrepaidAmount` | MISMATCH |
| 11 | `TAX_RATE_KNOWN` | UBL | every subtotal `Percent` is the rate of a KSA tax code in force on the issue date | MISMATCH |
| 12 | `QR_PRESENT` | UBL | `AdditionalDocumentReference[cbc:ID='QR']` has an embedded binary object | WARN |
| 13 | `QR_DECODES` | UBL, QR | Base64 (RFC 4648, padding optional) then TLV (1-byte tag, 1-byte length, UTF-8 value) to the end; tags 1-5 present once each | UBL: MISMATCH; QR: INVALID |
| 14 | `QR_MATCHES_XML` | UBL | tag 2 = seller VAT, date of tag 3 (Asia/Riyadh) = `IssueDate`, tag 4 = `TaxInclusiveAmount`, tag 5 = `TaxTotal/TaxAmount` | MISMATCH |
| 15 | `QR_SELLER_MATCHES_VENDOR` | QR | tag 2 = the bill's supplier `tax_id` | MISMATCH |
| 16 | `QR_TOTAL_MATCHES_BILL` | QR | tag 4 (decimal, exact) = the bill's total | MISMATCH |
| 17 | `QR_VAT_MATCHES_BILL` | QR | tag 5 = the bill's VAT | MISMATCH |
| 18 | `QR_DATE_MATCHES_BILL` | QR | date of tag 3 (Asia/Riyadh) = the bill's supplier invoice date | MISMATCH |
| 19 | `QR_SELLER_NAME` | QR | tag 1, `ArabicText.normalizeForMatch`, equals the party's `name_en` or `name_ar` | WARN |
| 20 | `PHASE2_FIELDS_PRESENT` | UBL, QR | tags 6-8 present (and 9 when the subtype is simplified, `02xxxxx`): PASS; absent: NOT_APPLICABLE (a Phase 1 QR is normal before a taxpayer's wave); `actual` lists the tags found. Never verified cryptographically (D5) | never fails |
| 21 | `CONSIGNMENT_REF_FORMAT` | UBL | an `OrderReference/cbc:ID` present matches `^CN-[A-Z]{2}-\d{4}-\d{3}$` (else not used for landed cost) | WARN |

Checks that cannot run (a QR that did not decode) record NOT_APPLICABLE. XXE safety: the parser is a namespace-aware
StAX reader with `SUPPORT_DTD=false`, `IS_SUPPORTING_EXTERNAL_ENTITIES=false`, and the upload is refused (400
`xml_doctype_forbidden`) when a DOCTYPE appears at all; size cap 2 MB; element depth cap 64.

### 7.3 Exceptions (disputes, R1 machine extended)

| Type | Added transitions | Trigger | Audit |
|---|---|---|---|
| CHARGEBACK | OPEN -> RECOVERED; IN_CLAIM -> RECOVERED | `disputes.record-statement-recovery` for the case's CHARGEBACK_REVERSAL line (IN_CLAIM: a recovery row of kind STATEMENT_ADJUSTMENT, `posted_by` STATEMENT, allocated to the exception) | `exception.recovered_by_statement` (`statementLineId`, `amountMinor`) |
| CHARGEBACK | OPEN -> DISMISSED is refused | analyst | R1's 409 `illegal_transition` with `from`, `to` (the transition is not listed for this type: the money sits on `CHARGEBACKS_IN_DISPUTE`; only RECOVERED or WRITTEN_OFF closes it) |
| CHARGEBACK | WRITE_OFF_REQUESTED -> WRITTEN_OFF (R1 path) | `writeoffs:approve` | R1 action; `WriteOffApproved` with `component` CHARGEBACK and `receivableKey` `CHARGEBACK:{providerCode}:{caseRef}` |
| GATEWAY_FEE_MISMATCH | as R1's FEE_OVERCHARGE, plus OPEN -> RECOVERED by a fee refund on a later payout | `disputes.record-statement-recovery` | `exception.recovered_by_statement` |

Claimable amount for both types: the contract's liability rule does not apply (it is about parcels); claimable =
exposure. Deadlines: `claimWindows.CHARGEBACK` = 10 business days and `claimWindows.GATEWAY_FEE_MISMATCH` = 30 business
days in KEMETPAY's and SAHL's terms.

### 7.4 Statements of the new kinds (intake machine, R1, unchanged states)

| From | To | Trigger |
|---|---|---|
| PUBLISHED | MATCHED -> POSTED | settlement after the event is submitted (5.4) |
| POSTED | BANKED | banking, when a match closes `PAYOUT:{statementKey}` (the payout ref is the statement ref for every R2c provider, D32) |
| POSTED | CLOSED | settlement, for a negative statement, when a later statement's carry-forward closes `PROVIDER_AP:{statementKey}` |
| BANKED | CLOSED | R1 rule (all keys of the statement closed) |

Audited by intake's `intake.transition-statement` handler as in R1. A revision of these kinds stays PUBLISHED (4.6).

### 7.5 SA01 go-live (R1 machine `legal_entity.go_live_state`)

NOT_STARTED -> IMPORTED -> TIED_OUT -> APPROVED -> POSTED, run by the seed builder through the R1 services with SA01's
files (9.3): the accountant persona prepares, the finance manager approves (segregation of duties as R1).

### 7.6 Derived states (no stored machine)

- Order payment state (commerce, shown on screens 5 and 6): `NONE` (COD), `CAPTURED` (captured > 0, refunded = 0),
  `PARTIALLY_REFUNDED`, `REFUNDED` (refunded = captured).
- Money-journey hop state: DONE when the hop's journal exists, PENDING otherwise. The hops follow open-item keys through
  `ledger.v_posting`: `SHIPMENT:{awb}` opened by the delivery journal and closed by a statement journal; the same
  statement journal debits `WALLET:{code}` (platform) or `REMIT:{key}` (courier); a wallet credit's payout is the first
  `PAYOUT:{code}:{ref}` debited by a journal of that provider dated on or after the credit (pooled wallet, labelled
  "next payout after credit"); the bank hop is the journal that credits that `PAYOUT:` or `REMIT:` key (`source_type` =
  the match group). Prepaid orders: `PSPTX:` debited by `PaymentCaptured`, credited by the payout journal that debits
  `PAYOUT:`, then the bank hop; `DEPOSIT:` debited at delivery (DEPOSIT_APPLIED).

## 8. Screens and routes

Design contract: `docs/spec/design.md` (kit components, StatusChip = tone + icon + word, every chart has its figures in
text, test ids `<feature>-<element>[-<qualifier>]` listed in each feature's `TESTIDS.md`, strings in `messages.ts` in
English and Arabic, RTL-safe). Money renders with `MoneyCell` in the row's currency. Provenance chips: ACTUAL = neutral
"Actual", ESTIMATED = warning "Estimated", ALLOCATED = info "Allocated". Every page shows the entity's currency in its
header.

### 8.1 New feature folders

| Folder (lane) | Feature id | Routes (under `/app`) | Nav entry (section, permission) |
|---|---|---|---|
| `web/src/features/treasury` (TRE) | `treasury` | `treasury` (Position), `treasury/forecast`, `treasury/forecast/:runId`, `treasury/accuracy` | "Cash and forecast" (section `banking`, `treasury:read`, shortcut `g f`) |
| `web/src/features/profitability` (PRF) | `profitability` | `profitability` (explorer), `profitability/orders/:orderKey` (drawer over the explorer), `profitability/landed-costs` | "Profitability" (section `reports`, `profitability:read`, shortcut `g m`) |
| `web/src/features/tax` (TAX lane, R2b's folder; D35) | `tax` (R2b's feature id) | `e-invoices/ksa` | "KSA e-invoices" (section `close`, "Close and tax", integration 6.4; `tax:read`; visible only when the current entity's country pack is KSA and mode BOOKS) |

No new sidebar section: treasury sits with banking (cash), profitability in `reports`, and KSA e-invoices next to R2b's
screen 34 (`/app/e-invoices`, its tie-out and coverage tabs) in R2b's `close` section.

### 8.2 Screen 37, Treasury forecast (`features/treasury`)

| Route | Data | Content and actions | Key test ids |
|---|---|---|---|
| `/app/treasury` | E1 | Position: one row per money account (code, bank, book balance, last statement end and closing, unmatched count and amount, difference), total; the group cash panel (same as the tile, expanded) | `treasury-cash-table`, `treasury-cash-row-{code}`, `treasury-cash-total` |
| `/app/treasury/forecast[/:runId]` | E2 | The latest snapshot (or the run): 13 weekly columns, a band chart (P10-P90 area, P50 line, closing balance) with a figures table; inflows by provider and outflows by category per week; a drawer per week listing its items (`items[]`, overdue items in their own group "Overdue, not forecast"); a run picker (`runs[]`); the scenario panel: provider select + business days (default 5) -> "Compare" calls E2 with the scenario parameters and shows base vs varied per week for that provider, with the difference | `treasury-forecast-chart`, `treasury-week-{n}`, `treasury-week-{n}-inflow-p50`, `treasury-outflow-{category}-week-{n}`, `treasury-scenario-provider`, `treasury-scenario-days`, `treasury-scenario-compare`, `treasury-scenario-week-{n}-base`, `treasury-scenario-week-{n}-varied` |
| `/app/treasury/accuracy` | E2 (`runs[]`) | Snapshots and backtests with as-of date, weeks scored, WAPE, P10-P90 coverage; a "Simulated history" label on every row whose `label` says so; a per-run drill-down to actual vs P50 by week | `treasury-accuracy-table`, `treasury-accuracy-row-{asOf}`, `treasury-simulated-history` |
| Cockpit tile (component `GroupCashTile`, exported by `features/treasury`, mounted on screen 2) | E1 `group` | Each entity's cash in its currency, the rate, its date and source ("FX_MOCK, 2 Dec 2026"), the converted total in the group currency and the line "No eliminations: entities are added, not consolidated"; missing rates listed | `treasury-group-tile`, `treasury-group-entity-{code}`, `treasury-group-rate-source-{code}`, `treasury-group-total` |

### 8.3 Screen 38, Profitability explorer (`features/profitability`)

| Route | Data | Content and actions | Key test ids |
|---|---|---|---|
| `/app/profitability` | E3 | Filters (date range, date basis, channel, provider, payment class, outcome), up to 3 dimensions (ordered chips), mode GROUP/ROLLUP/CUBE, provenance toggles; a table of the measures with subtotal rows styled by `grouping` flags and the margin %, a bar of contribution per first-dimension value; a banner "Includes estimated amounts" with the estimated share when `estimatedMinor > 0`; COD vs prepaid preset (dims `paymentClass`) and courier x payment-method preset (dims `provider, paymentMethod`) | `profitability-filters`, `profitability-dims`, `profitability-mode`, `profitability-provenance-{value}`, `profitability-table`, `profitability-row-{keys}`, `profitability-preset-cod-prepaid`, `profitability-preset-courier-method` |
| `/app/profitability/orders/:orderKey` | E4 | Drawer: order header (number, channel, payment, provider and carrier, outcome), per line the components with provenance chips and sources (event keys, statement refs, ad-spend file), totals and margin; links to screen 6 (money journey) for commerce orders | `profitability-order-drawer`, `profitability-order-component-{component}`, `profitability-order-provenance-{component}` |
| `/app/profitability/landed-costs` | `GET /api/products?include=costs&costSource=LANDED` | Consignments with their LANDED rows: SKU, previous cost, on-hand, consignment qty, allocations by component and bill, new cost; "Effective from" date | `profitability-landed-table`, `profitability-landed-row-{sku}` |

### 8.4 KSA e-invoice evidence (screen 34 family, `features/tax`, route `e-invoices/ksa`)

Route `/app/e-invoices/ksa`: a UBL upload zone (E5 `file`; shows status chip, checks table, the draft-bill link once R2a
links it); a QR check form (bill select of the entity's bills from R2a's bill list, a textarea that accepts a
keyboard-wedge scanner's Base64 or a paste; E5 `billId` + `qrText`); the evidence list (R2a's `GET
/api/e-invoices?countryPack=KSA`, seam G1) with a drawer per document showing decoded QR fields 1-5 and the presence of
6-9. R2b's screen 34 links here as its "KSA" tab. Test ids (feature `tax`, listed in `features/tax/TESTIDS.md`):
`tax-ksa-upload`, `tax-ksa-status`, `tax-ksa-check-{code}`, `tax-ksa-qr-bill`, `tax-ksa-qr-text`, `tax-ksa-qr-submit`,
`tax-ksa-list`, `tax-ksa-row-{internalId}`.

### 8.5 Changes to R1 screens

| Screen | Owner folder (lane) | Change | Test ids |
|---|---|---|---|
| 2 Cockpit | `features/cockpit` (REP mounts TRE's component, integration 10.2) | mounts `GroupCashTile` when the session holds `treasury:read` | `treasury-group-tile` |
| 5 Orders and shipments | `features/commerce` (COM) | channel and payment-class filters and columns; SAR orders | `commerce-filter-payment-class`, `commerce-filter-channel` |
| 6 Order money journey | `features/commerce` (COM) | renders the new hop kinds (7.6) with states; payment block; platform invoice reference | `commerce-journey-hop-{kind}`, `commerce-journey-hop-{kind}-state` |
| 9 Statement detail | `features/intake` (COM) | line kinds, refs and `openItemKey` columns for the new kinds | `intake-statement-line-kind` |
| 10 Providers and contracts | `features/providers` (OPS) | the new kinds and their terms (read view; edit through a validated JSON editor per kind) | `providers-kind-{kind}` |
| 12 Money accounts | `features/banking` (OPS) | none beyond data (NNB-SAR, ALX-EGP) | |
| 14 Exceptions | `features/disputes` (OPS) | labels and evidence rendering for CHARGEBACK (case ref, transaction) and GATEWAY_FEE_MISMATCH (charged vs expected) | `disputes-exception-type-{type}` |
| Shell | WEB-D | entity switcher (seam G9) | `shell-entity-switcher`, `shell-entity-option-{code}` |

## 9. Seed additions

### 9.1 The story continues

The business date stays **Wednesday 2 December 2026**. Sahra Botanicals opened a Saudi company on 1 September 2026 and
sells there through a Salla-shaped store whose platform labels ship with two carriers; the platform wallet credits
collected COD and pays out on Sundays and Wednesdays to Najd National Bank. In Egypt, November brought card payments
through Kemet Pay (and instalments through Sahl), a marketplace storefront on Souqly, and a new account at Alexandria
Merchant Bank that receives both. On 22 November Egypt shipped consignment `CN-SA-2026-007` to the Saudi company; its
customs and clearance bills are approved, and the sea-freight invoice arrives during the tour. Every name and number is
fictional; screens say "Simulated data" as in R1.

### 9.2 Generator (lane GEN, `app.mizan.seed.generator.r2c`)

- A separate `R2cWorldGenerator.generate(R2cConfig)` with its own seed (`R2cConfig.defaults()`: seed `20261202`) and its
  own `SplittableRandom` streams; `R2cFiles.render(world)` writes everything under `r2c/` plus `r2c/labels-r2c.json`
  (same format as R1's `labels.json`, section 8 of docs/spec/generator.md, with `plantedCases` ids `R2C-01`..). R1's
  `WorldGenerator` and its files stay **byte-identical** (a test hashes R1's output before and after);
  `heldOutDefaults()` gets an R2c twin with shifted AWBs and days for R3.
- Classpath data: `seed/catalog/products-ksa.json` (12 SKUs sold in KSA: the four of 9.4 with explicit prices and costs,
  plus 8 others with `priceMinor = round_half_up(egPriceMinor / 348) * 100` and
  `unitCostMinor = round_half_up(egUnitCostMinor / 3.45)`), `seed/contracts/SALLA.json`, `KEMETPAY.json`, `SAHL.json`,
  `SOUQLY.json` (the terms of 3.5) and their rows in `providers.json`; `KsaCalendar.INSTANCE` (the V169 calendar).
- Byte-identical rendering, LF JSON, fixed zip times, as R1 (docs/spec/generator.md decision 1).

| File | Role | Intake kind | Content |
|---|---|---|---|
| `r2c/salla-webhooks.jsonl` | SEED_REPLAY | (webhooks) | SA01 Salla orders 1 Sep - 2 Dec: ~1,050 orders `#SA-10001`.., COD 80% / card 20%; carriers FALCON 60% (AWB `FX6` + 8 digits), NAJM 40% (AWB `NJ7` + 8 digits); regions RIYADH 45%, MAKKAH 25%, EASTERN 15%, others 15%; delivered 88%, RTO 9%, cancelled before pickup 3%; free shipping (all orders over 200.00 SAR in the seed); topics of 9.5; no SALLA orders on Friday 27 Nov (store paused for a catalogue migration, R2C-12) |
| `r2c/salla-wallet-YYYY-MM-DD.csv` (one per payout day, 2 Sep - 29 Nov) | SEED_UPLOAD | WALLET | Salla-shaped wallet statement per cycle (credits, fees, payout, opening/closing balance) |
| `r2c/salla-wallet-2026-12-02.csv` | TOUR_SAMPLE | WALLET | cycle Sun 29 Nov - Tue 1 Dec, payout `SAL-PO-20261202` (tour step 1) |
| `r2c/nnb-statement-2026-09.csv`, `-10.csv`, `-11.csv` | SEED_UPLOAD | BANK | NNB-SAR monthly CSV (English, signed amounts, running balance): payouts on the next business day, rent and salaries (categorized "booked in the system of record") |
| `r2c/sa01-opening-tb.csv`, `r2c/sa01-opening-items-pending-cod.csv`, `-wallet.csv`, `-bank.csv` | SEED_UPLOAD | OPENING_TB, OPENING_ITEMS | SA01 cut-over 1 Sep 2026: Cash at courier (August deliveries not yet credited, per AWB), Platform wallet (`WALLET:SALLA`), NNB balance, offset Opening balance clearing |
| `r2c/sa01-stock-2026-10-31.csv`, `r2c/sa01-stock-2026-11-21.csv` | SEED_UPLOAD | STOCK_SNAPSHOT | SA01 counts; 21 Nov: SB-SRM-001 85, SB-SRM-002 64, SB-MST-002 40, SB-SUN-001 22 |
| `r2c/sa01-bills.json` | SEED_API | (R2a bills) | the four SA01 bills of 9.4 and their approval dates (loaded through R2a's API, seam G5) |
| `r2c/shopify-prepaid-webhooks.jsonl`, `r2c/courier-feed-prepaid.jsonl` | SEED_REPLAY | (webhooks) | EG01 prepaid orders `#SB9001`-`#SB9160` (card, KEMETPAY) and `#SB9161`-`#SB9180` (BNPL, SAHL), 2-30 Nov, topics `orders/paid`, `refunds/create`, fulfilments and courier statuses through SWIFT, NILE, SHIPHUB with COD 0 |
| `r2c/kemetpay-payout-2026-11-10.csv`, `-11-17.csv`, `-11-24.csv` | SEED_UPLOAD | PAYOUT | weekly payouts (captures Sun-Sat, paid Tuesday) |
| `r2c/kemetpay-payout-2026-12-01.csv` | TOUR_SAMPLE | PAYOUT | captures 22-28 Nov with R2C-06, R2C-07, R2C-08 (tour step 3) |
| `r2c/sahl-payout-2026-11-12.csv`, `-19.csv`, `-26.csv` | SEED_UPLOAD | PAYOUT | the BNPL layout (other column names, instalment plan id, fee only, paid Thursday) |
| `r2c/souqly-statement-2026-11-01.xlsx`, `-11-08.xlsx`, `-11-15.xlsx` | SEED_UPLOAD | MARKETPLACE | noon-shaped weekly statements (item sheet + summary sheet, fees exclusive of VAT with a VAT column, reserve lines) |
| `r2c/souqly-statement-2026-11-22.xlsx` | TOUR_SAMPLE | MARKETPLACE | week 22-28 Nov with the carry-forward and the reserve release (tour step 4) |
| `r2c/alx-statement-2026-11.csv` | SEED_UPLOAD | BANK | ALX-EGP 2-30 Nov: Kemet Pay, Sahl and Souqly credits with references |
| `r2c/alx-statement-2026-12-01.csv` | TOUR_SAMPLE | BANK | ALX-EGP 1-2 Dec: the `KP-PO-20261201` credit valued 2 Dec (tour step 3) |
| `r2c/ads-meta-eg-2026-11.csv` | SEED_UPLOAD | AD_SPEND | EG01, channel SHOPIFY, 1-30 Nov, total 41,250.00 EGP |
| `r2c/ads-tiktok-sa-2026-11.csv` | SEED_UPLOAD | AD_SPEND | SA01, channel SALLA, 1-30 Nov, total 9,870.00 SAR (27 Nov: 410.00) |
| `r2c/rsf-inv-2026-1187.xml` | TOUR_SAMPLE | (UBL, E5) | the freight invoice of 9.4 (tour step 2) |
| `r2c/jcc-5521-qr.txt`, `r2c/np-88213-qr.txt` | TOUR_SAMPLE | (QR text, E5) | Base64 TLV of 9.4 (tour step 2) |
| `r2c/fx-sar-egp.csv` | SEED_API | (ledger FX API) | SAR->EGP for every EG business day 1 Sep - 2 Dec 2026, source `FX_MOCK`; 2 Dec: 13.0425 |
| `r2c/labels-r2c.json` | DATA | - | ground truth (9.6) |

`SEED_REPLAY` files go through `WebhookIntake` exactly like R1's webhooks; `SEED_API` files are loaded through the
owner's Java API. Tour samples are stored as SAMPLE documents and listed at `GET /api/demo/files`, as R1.

### 9.3 Seed builder steps (the R1 seed builder gains an `R2cSeedSteps` class)

Order (integration 8.1, one build, one seed version): R1 steps -> `R2aSeedSteps` -> R2b's going-live part (chart rows,
report lines, V165 policies) -> **`R2cSeedSteps`** -> promote scenario `going-live` (tenant `...0000-000000000001`,
business date 2 Dec 2026) -> clone -> `R2bSeedSteps` -> promote `month-end`. SA01 lives in `going-live`; there is no
separate KSA scenario. Every step binds with `EntityScope.runWithAll` (SYSTEM principal, all entities). Constraints
from the R1 tour (integration 8.2): EG01's go-live state stays `IMPORTED` (R1 posting is not gated on go-live, so the
R2c EG01 postings below go through; SA01's go-live is a separate entity); R2c leaves no PROPOSED match group on EG01's
PCB-EGP and DTB-EGP (its EG01 bank lines are on ALX-EGP) and no PENDING approval of an R1 subject type (no write-off
request is seeded; R2c adds no subject type).

1. Platform rows for SA01 and the `FX_MOCK` connector come from `V169`. Install SA01's chart
   (`ChartOfAccounts.install(SA01, "KSA")`) and EG01's R2c accounts (`install(EG01, "EG")`, `on conflict ... do
   nothing`), the KSA tax codes for the tenant through the tax API (2.4), the KSA system ruleset `KSA-SYSTEM`; money
   accounts NNB-SAR (SA01, ledger 1110, opening date 2026-09-01) and ALX-EGP (EG01, ledger 1130, opening date
   2026-11-02, opening balance 0); contracts of 3.5; ACTIVE built-in templates for the 10 new layouts (Salla wallet CSV,
   Kemet Pay CSV, Sahl CSV, Souqly XLSX, NNB CSV, ALX CSV, Meta ads CSV, TikTok ads CSV, stock snapshot CSV, SA01
   go-live CSVs reusing R1's); FX rates through `FxRates.record` (kind SPOT, source `FX_MOCK`).
2. SA01 go-live: upload the SA01 go-live files, tie out, approve, post (7.5).
3. Replay `r2c/salla-webhooks.jsonl` and EG01's prepaid webhooks in timestamp order.
4. Upload in date order: SA01 wallet statements and NNB statements; EG01 Kemet Pay and Sahl payouts, Souqly statements,
   ALX November; ad-spend files; stock snapshots. Settlement posts, banking auto-matches.
5. SA01 bills through R2a's `PayablesSeed.createApproved(bill, approvedOn)` under `SeedClock.at(date)` (integration
   4.5 G5), in date order, approved under SA01 policies c08-c0f. Landed cost runs from the posted events (5.3).
6. `profitability.rebuild` for each entity (1 Sep - 2 Dec); then the incremental-equals-rebuild check runs once (12.2).
7. Treasury: BACKTEST runs through `treasury.ForecastRuns.queueBacktest(entityId, sunday)` as of every Sunday from four
   weeks after each entity's cut-over to 29 Nov (SA01: 4 Oct .. 29 Nov, 9 runs; EG01: 8 .. 29 Nov, 4 runs; EG01's
   first weeks have little history, so its early runs use contract lags, which `inputs.lagModels[].source` shows), one
   SNAPSHOT per entity as of 2 Dec, then `treasury.evaluate-accuracy`.
8. Detectors and invariants as R1. `SeedTemplateBuilder.isReady()` stays false until the whole order above has run, so
   the sandbox pool never hands out a partial R2 seed.

### 9.4 Planted data (exact values; amounts in minor units where marked)

**SA01 Salla chain.**
- Order A `#SA-10482`, COD, carrier FALCON, AWB `FX600104821`, Riyadh: SB-SRM-001 x1 at 129.00 + SB-MST-002 x1 at 99.00
  = 228.00 SAR (VAT 29.74: lines 16.83 + 12.91). Delivered Tue 24 Nov; wallet COD credit Thu 26 Nov (hand-over 2 BD);
  fees label RIYADH 21.00 + COD fee 5.00, VAT 3.90; cycle Wed 25 - Sat 28 Nov, payout `SAL-PO-20261129` on Sun 29 Nov;
  NNB credit valued Mon 30 Nov, matched in the seed. Fully reconciled.
- Order B `#SA-10517`, COD, carrier NAJM, AWB `NJ700105171`, Jeddah (zone WESTERN): SB-SRM-002 x2 at 115.00 = 230.00 SAR
  (VAT 30.00). Delivered Sun 29 Nov; credited Tue 1 Dec; label 24.00 + COD fee 5.00, VAT 4.35; payout `SAL-PO-20261202`
  on Wed 2 Dec in the tour sample; the bank hop stays PENDING (value date Thu 3 Dec is in the future).

**SA01 consignment `CN-SA-2026-007`** (SAR):

| Bill (party) | Date, approved | Lines | Net | VAT | Total |
|---|---|---|---|---|---|
| `SBE-EXP-2026-031` (SAHRA-EG, goods) | 22 Nov, 22 Nov | SB-SRM-001 240 x 30.00; SB-SRM-002 180 x 26.00; SB-MST-002 120 x 23.00; SB-SUN-001 60 x 25.00 | 16,140.00 | 0 (export, zero-rated at source; import VAT outside R2c) | 16,140.00 |
| `CUS-SA-2026-4471` (ZATCA, customs duty) | 29 Nov, 30 Nov | CUSTOMS 2,310.00 | 2,310.00 | 0 | 2,310.00 |
| `JCC-5521` (JED-CLEAR, clearance) | 30 Nov, 1 Dec | CLEARANCE 1,200.00 | 1,200.00 | 180.00 | 1,380.00 |
| `RSF-INV-2026-1187` (REDSEA-FRT, sea freight) | 29 Nov, approved in the tour | FREIGHT sea freight 4,800.00 + port handling 650.00 | 5,450.00 | 817.50 | 6,267.50 |

Tax codes: goods and customs lines `KSA-OUT-OF-SCOPE`, clearance and freight lines `KSA-VAT-15-IN`. Previous costs (in
force on 22 Nov) and on-hand (snapshot 21 Nov): SB-SRM-001 38.40 / 85; SB-SRM-002 33.10 / 64; SB-MST-002 29.80 / 40;
SB-SUN-001 31.60 / 22. Allocations: freight by quantity 2,180.00 / 1,635.00 / 1,090.00 / 545.00; customs by value
1,030.48 / 669.82 / 395.02 / 214.68; clearance by value 535.32 / 347.96 / 205.20 / 111.52. LANDED rows (unit cost,
minor): after goods (22 Nov) 3220 / 2786 / 2470 / 2677; after customs (30 Nov) 3537 / 3061 / 2717 / 2939; after
clearance (1 Dec) **3701 / 3203 / 2845 / 3075**; after freight (tour, 2 Dec) **4372 / 3873 / 3526 / 3740**.

**SA01 e-invoices.** SA01 VAT number `311223344500003`. The freight UBL (`RSF-INV-2026-1187`, UUID
`7f3c2a10-5b8e-4d21-9c4a-2e6f81d0b187`, profile `reporting:1.0`, type 388 name `0100000`, issue 2026-11-29, seller
REDSEA-FRT `300123456700003`, buyer SA01, two lines at 15%, `OrderReference/cbc:ID` = `CN-SA-2026-007`, an embedded QR
whose tags 1-5 match the XML) -> VALID -> draft bill. QR of `JCC-5521`: tags 1 "Jeddah Clearance Co. (fictional)", 2
"300987654300003", 3 "2026-11-30T09:40:00Z", 4 "1380.00", 5 "180.00" -> VALID against the bill. QR of `NP-88213`
(NAJD-PKG, bill 25 Nov, approved 26 Nov: net 9,000.00, VAT 1,350.00, total 10,350.00): tags 4 "10530.00" and 5 "1530.00"
-> MISMATCH (`QR_TOTAL_MATCHES_BILL`, `QR_VAT_MATCHES_BILL` FAIL; the other checks PASS).

**EG01 Kemet Pay payout `KP-PO-20261201`** (Tue 1 Dec, captures Sun 22 - Sat 28 Nov, ALX credit valued Wed 2 Dec):
- `#SB9087` captured Mon 23 Nov 1,249.00 (`KP-TX-90870001`), cancelled before pickup Tue 24 Nov, refunded the same day
  (`KP-RF-90870001`, `GatewayRefundIssued`); the payout lists the capture (fee 36.85, VAT 5.16) and the refund; all of
  the order's `PSPTX:` and `DEPOSIT:` keys close and its only cost is the capture fee (R2C-06).
- `#SB9031` delivered Mon 9 Nov (captured Sun 8 Nov, paid in `KP-PO-20261110`): chargeback case `CB-2026-0457` dated 26
  Nov, 899.00 + chargeback fee 150.00 + VAT 21.00 -> CHARGEBACK exception, exposure 1,070.00, deadline 10 BD after 1 Dec
  (R2C-07).
- `#SB9104` captured Thu 26 Nov 1,560.00 (`KP-TX-91040001`), delivered by NILE Sun 29 Nov (no courier statement lists it
  yet): fee charged 61.00 (3.75% + 2.50) vs contract 45.40 (2.75% + 2.50) -> GATEWAY_FEE_MISMATCH, exposure 17.78 (15.60
  plus VAT 2.18) (R2C-08). Its margin shows ACTUAL revenue, COGS and payment fee and an ESTIMATED delivery fee (tour
  step 7).

**EG01 Souqly.** `SQ-20261101` and `SQ-20261108` posted and banked (ALX, Thu 12 and 19 Nov); each holds a 5% reserve.
`SQ-20261115` (15-21 Nov, statement Tue 24 Nov): returns and a storage fee exceed sales, net **-2,318.40** ->
`PROVIDER_AP:SOUQLY:SQ-20261115` (seeded, posted). `SQ-20261122` (22-28 Nov, statement Tue 1 Dec, tour sample):
CARRY_FORWARD -2,318.40 referencing `SOUQLY:SQ-20261115`, RESERVE_RELEASED of `SQ-20261101`'s reserve, net
**+6,904.15**, payout Thu 3 Dec (a future inflow in forecast week 1) (R2C-09, R2C-10).

**Rates.** SAR->EGP 13.0425 on 2 Dec 2026 (FX_MOCK). The group tile shows EG01 in EGP and SA01 converted at that rate.

### 9.5 Salla-shaped connector topics (`SALLA_MOCK`, commerce `WebhookProcessor`)

`order.created`, `order.updated` (status), `order.payment.updated` (card: `transactionId`, amount; becomes
`PaymentCaptured` with provider SALLA), `shipment.created` (platform label: carrier, AWB, weight, zone),
`shipment.updated` (IN_TRANSIT, OUT_FOR_DELIVERY, DELIVERED, RETURNED, LOST), `order.refunded`, `invoice.created` (ZATCA
invoice number, UUID, issue time: stored as the platform invoice reference, the KSA coverage source). Payload shapes
follow Salla's public webhook docs loosely (fields renamed where needed; documented in the generator); signatures as
R1's mock connectors (HMAC with the connector secret). Shopify mock additions: `orders/paid` (gateway, transaction id)
and `refunds/create`.

### 9.6 Planted cases (`r2c/labels-r2c.json`)

| Id | Category | Facts the tour and tests assert |
|---|---|---|
| R2C-01 | CHAIN | Order A: hops DELIVERY 24 Nov, WALLET_CREDIT 26 Nov, PAYOUT `SAL-PO-20261129` 29 Nov, BANK 30 Nov, all DONE |
| R2C-02 | CHAIN | Order B: DELIVERY 29 Nov, WALLET_CREDIT 1 Dec, PAYOUT `SAL-PO-20261202` 2 Dec (after step 1), BANK PENDING |
| R2C-03 | EINVOICE | `RSF-INV-2026-1187` VALID, consignment `CN-SA-2026-007`, draft bill net 5,450.00 VAT 817.50 |
| R2C-04 | EINVOICE | `JCC-5521` QR VALID |
| R2C-05 | EINVOICE | `NP-88213` QR MISMATCH on total and VAT |
| R2C-06 | GATEWAY | `#SB9087` capture and refund on `KP-PO-20261201`; `DEPOSIT:` and its `PSPTX:` keys close |
| R2C-07 | EXCEPTION | CHARGEBACK `CHARGEBACK:KEMETPAY:CB-2026-0457`, exposure 1,070.00 |
| R2C-08 | EXCEPTION | GATEWAY_FEE_MISMATCH `GWFEE:KEMETPAY:KP-TX-91040001`, exposure 17.78 |
| R2C-09 | MARKETPLACE | `PROVIDER_AP:SOUQLY:SQ-20261115` 2,318.40 open before step 4, closed after |
| R2C-10 | MARKETPLACE | `RESERVE:SOUQLY:SQ-20261101` closed by `SQ-20261122` |
| R2C-11 | LANDED_COST | the four SKU costs before and after the freight bill (9.4) |
| R2C-12 | AD_SPEND | `UNALLOCATED:SALLA:2026-11-27` -410.00 SAR |
| R2C-13 | FORECAST | EG01 scenario NILE +5 BD: week-2 NILE P50 falls and week-3 NILE P50 rises versus base |
| R2C-14 | GROUP_CASH | SA01 converted at 13.0425, source FX_MOCK, rate date 2026-12-02 |

## 10. Acceptance tour (`e2e/tours/r2c-cash-and-margin.spec.ts`)

Runs on a fresh sandbox of the `going-live` scenario (`openDemo(page, persona, { scenario: 'going-live' })`,
integration 6.4 and 8.1) of the merged R2 seed, AI off (stack A). Steps 2, 5 and 6 need R2a's bills and payroll (D34);
the VAT outflow of step 6 is R2b's `tax.v_cash_expectation` row when one exists, else treasury's own estimate
`VAT:EG01:2026-11` (5.5 step 7), shown under the same category. Every step asserts through the UI and, where noted,
through the API with the same session. Personas as R1 (docs/spec/platform.md section 10). The entity is switched with
`shell-entity-switcher` (requests carry `X-Mizan-Entity`). Approvals go through R1's
`POST /api/approval-requests/{id}/decisions`.

| Step | PRODUCT 11 R2c | Persona, entity | Screen and actions | Assertions (screen, endpoint) |
|---|---|---|---|---|
| 0 | AI off | any | landing, then `/app` | `GET /api/meta/ai` = `{"mode":"off"}`; no element with `data-ai-control` |
| 1 | KSA order reconciles hop by hop | analyst Amir, SA01 | screen 5 filter channel SALLA -> `#SA-10482` -> screen 6; then screen 7 upload `salla-wallet-2026-12-02.csv`; then `#SA-10517` -> screen 6 | R2C-01: four hops DONE with dates 24 Nov, 26 Nov, 29 Nov (`SAL-PO-20261129`, a Sunday), 30 Nov (`commerce-journey-hop-*`, `GET /api/shipments/{id}/money-journey`); the upload reaches POSTED (`GET /api/statements/{id}` state POSTED, statement date 2026-12-02, a Wednesday); R2C-02: WALLET_CREDIT and PAYOUT DONE, BANK PENDING |
| 2 | UBL to draft bill; QR match; planted mismatch | accountant Nadia, SA01 | `/app/e-invoices/ksa`: upload `rsf-inv-2026-1187.xml`; QR form: bill `JCC-5521` + contents of `jcc-5521-qr.txt`; then bill `NP-88213` + `np-88213-qr.txt` | R2C-03: status VALID, every check PASS or NOT_APPLICABLE, consignment `CN-SA-2026-007`; R2a's bill list has a DRAFT bill `RSF-INV-2026-1187` net 5,450.00 VAT 817.50 (seam G1); R2C-04: VALID; R2C-05: MISMATCH with `tax-ksa-check-QR_TOTAL_MATCHES_BILL` and `-QR_VAT_MATCHES_BILL` FAIL (E5 responses of `POST /api/e-invoices`) |
| 3 | Card payout matched to orders and bank; chargeback exception | analyst Amir, EG01 | screen 7 upload `kemetpay-payout-2026-12-01.csv`, then `alx-statement-2026-12-01.csv`; screen 11; screen 14 | every CAPTURE line matched to a `#SB9xxx` order (`GET /api/statements/{id}/settlement`); the ALX credit auto-matched by reference to `PAYOUT:KEMETPAY:KP-PO-20261201` and the statement BANKED; R2C-06 keys closed (`GET /api/open-items?itemKey=...`); R2C-07 CHARGEBACK exposure 1,070.00 and R2C-08 GATEWAY_FEE_MISMATCH exposure 17.78 on screen 14 |
| 4 | Marketplace negative week clears | analyst Amir, EG01 | `GET /api/open-items?keyPrefix=PROVIDER_AP` before; screen 7 upload `souqly-statement-2026-11-22.xlsx`; screen 9 | before: `PROVIDER_AP:SOUQLY:SQ-20261115` balance 231840 credit; after: closed, statement `SQ-20261115` CLOSED, `SQ-20261122` POSTED with net 690415 on `PAYOUT:SOUQLY:SQ-20261122`; R2C-10 reserve key closed |
| 5 | Freight bill changes SKU costs | accountant Nadia submits (`POST /api/bills/{id}/transitions` `{to: SUBMITTED}`), finance manager Tarek approves (R1 decisions endpoint, SA01 BILL policy from c08-c0f), SA01 | R2a's bill screen 27 for `RSF-INV-2026-1187`; then `/app/profitability/landed-costs` | before approval the four SKUs cost 37.01 / 32.03 / 28.45 / 30.75; after: LANDED rows effective 2026-12-02 at 43.72 / 38.73 / 35.26 / 37.40 with freight allocations 2,180.00 / 1,635.00 / 1,090.00 / 545.00 (`profitability-landed-row-*`, `GET /api/products?include=costs&costSource=LANDED`) |
| 6 | 13-week forecast with payroll and VAT; scenario | treasurer Rania, EG01 | `/app/treasury/forecast`; scenario panel NILE, 5 business days, Compare | the 2 Dec SNAPSHOT: 13 weeks, week 1 = 2-5 Dec, week 2 = 6-12 Dec, week 3 = 13-19 Dec, week 13 ends 27 Feb 2027; each week `p10 <= p50 <= p90` (figures table); outflow categories include PAYROLL and VAT (`treasury-outflow-PAYROLL-week-*`, `treasury-outflow-VAT-week-*`); R2C-13: week 2 NILE varied P50 < base P50 and week 3 varied P50 > base P50 (`treasury-scenario-week-2-*`, `-week-3-*`, E2 response) |
| 7 | Profitability by courier and payment method; drill-down; group tile | owner Laila, EG01 | `/app/profitability` preset courier x payment method; open `#SB9104`; cockpit | the table has a row per provider x payment method with non-null margin; the drawer for `#SB9104` shows REVENUE, COGS, PAYMENT_FEE as ACTUAL and SHIPPING_FEE as ESTIMATED; R2C-14: the cockpit tile names `FX_MOCK` and 2 Dec 2026 for SA01, shows the converted amount, and says no eliminations |
| 8 | Closing checks | auditor Hossam | screen 19 (trial balance) per entity | `GET /api/invariants` returns zero violations for EG01 and SA01; the trial balance of each entity balances |

## 11. Changes needed in R1 modules (minimal, additive)

Each row is owned by the R2c lane named; R1 behaviour and R1 tests stay as they are.

| Module | File or object | Change | Why |
|---|---|---|---|
| platform (phase C, then PLAT) | `V168__platform_r2c.sql`, `V169__platform_seed_ksa.sql` | 2.1 | `SALLA_MOCK`; SA01 and its parties |
| platform (phase C, then PLAT) | `Permission`, `Role`, `Permissions`, `RolesTest` | 6.1 rows, `MODULES` + treasury, profitability | new endpoints |
| platform (phase C, then PLAT) | `SqlStateProblems` | 6.5 | MZ030-MZ032, named constraints |
| platform (phase C, then PLAT) | `GET /api/auth/me` DTO | `entities[]` objects (6.3) | the entity switcher |
| platform (phase C, then PLAT) | module flags (P2's mode-to-module map) | treasury and profitability in both modes; the KSA forms of `POST /api/e-invoices` are BOOKS-only like the rest of R2a's tax endpoints (`@RequiresMode(BOOKS)`) | PRODUCT 1 modes |
| ledger (LED) | `V19_7__ledger_r2c.sql` | `fn_open_items_as_of` (R1's `v_fx_rate`, `v_business_event` and `business_event_source_idx` are reused) | treasury backtests |
| ledger (LED) | chart resources and `ChartOfAccounts.install` | R2c accounts (2.2), `ksa.json`, idempotent installer | SA01 chart, new control accounts |
| ledger (LED) | go-live importer | accept the `WALLET:` prefix on PLATFORM_WALLET in OPENING_ITEMS and tie it out like the other control accounts | SA01 opening wallet balance |
| ledger (LED) | `FxRates` API | `record(date, from, to, rate, source)` if R1 has none | seed rates |
| ledger (LED) | `GET /api/open-items` | `keyPrefix`, `itemKey` filters if absent | tour steps 3-4 |
| ledger (LED) | `EventsPosted` record (API package) | new record | job payload of `profitability.events-posted` |
| postingrules (LED) | system-rules resources and installer | `r2c.json`, load all files in name order, KSA system ruleset | 4.1-4.5 |
| postingrules (LED) | posting worker | after a batch, enqueue `profitability.events-posted` per entity with the batch's events of the listed types | 5 |
| postingrules (LED) | OrderDelivered, PartialDelivery, ExchangeDelivered, WriteOffApproved, ClaimRecovered rules | the additive lines of 4.5 | prepaid deposits, chargebacks, gateway fee recoveries |
| tax (TAX) | `V128__tax_ksa_evidence.sql`, KSA tax codes | 2.4 | KSA pack, evidence |
| commerce (COM) | `V39_7__commerce_r2c.sql` | 2.5 | payments, regions, platform invoices, LANDED costs |
| commerce (COM) | Shopify `WebhookProcessor` | topics `orders/paid`, `refunds/create` -> `sales_order.payments`, `PaymentCaptured`, `GatewayRefundIssued` | prepaid variant |
| commerce (COM) | new `WebhookProcessor` for `SALLA_MOCK` | 9.5 | KSA store |
| commerce (COM) | delivery events | `prepaidMinor`, `paymentMethod`, `channel` members | 4.5 |
| commerce (COM) | after each committed order, shipment or payment change | enqueue `profitability.orders-changed` | 5.1 |
| commerce (COM) | job handler `commerce.apply-landed-cost` | insert LANDED rows | 5.3 |
| commerce (COM) | money journey, `GET /api/orders/{id}`, `GET /api/orders`, `GET /api/products` | 6.3 | screens 5, 6, 38 |
| intake (COM) | canonical lines, built-in templates, publish routing | 3.3; WALLET running-balance oracle (reuse R1's bank continuity code if present); route PAYOUT and MARKETPLACE to `settlement.process-statement`, AD_SPEND to `profitability.process-ad-spend`; STOCK_SNAPSHOT publishes without a downstream job in R2c (R2b adds its own) | new kinds |
| settlement (OPS) | `V59_7__settlement_r2c.sql` | 2.7, 3.1 | new kinds, profitability inputs |
| settlement (OPS) | `process-statement` | 5.4; negative statements move to CLOSED when a carry-forward closes their `PROVIDER_AP:` key | new kinds |
| settlement (OPS) | contract validation | per-kind JSON validation of 3.5 terms | screen 10 |
| banking (OPS) | auto-match candidates (no migration) | candidates include PAYOUT_IN_TRANSIT; BANKED transition when a `PAYOUT:` key closes | payouts reach the bank |
| disputes (OPS) | `V79_7__disputes_r2c.sql` | 2.9 | CHARGEBACK, GATEWAY_FEE_MISMATCH, statement recoveries |
| disputes (OPS) | handlers and evidence pack | `disputes.record-statement-recovery`; DISMISSED refused for CHARGEBACK; evidence-pack rows for the new types (case ref, transaction, charged vs expected fee); `WriteOffApproved` with `openItemKey` | 7.3 |
| reporting (REP) | `features/cockpit` | mount `GroupCashTile` (one import, one element) | screen 2 |
| seed (GEN) | builder | `R2cSeedSteps` (9.3) | R2 seed |

## 12. Tests required

Heavy runs (Maven verify, Testcontainers, Spring contexts, Playwright) go through `bash /d/Freelance/_shared/heavy.sh`
in the background (docs/spec/lanes.md section 2).

### 12.1 Unit (no Spring, no database)

- `LandedCostCalculatorTest`: the 9.4 consignment stage by stage (all four LANDED stages exact); ties to the lower
  index; zero on-hand; two goods lines of one SKU; a cost bill before the goods bill (no rows); void recomputation; a
  freight credit note lowering the freight total; a credit note with a goods line and a negative component total (both
  skipped).
- `TlvDecoderTest`: the two planted QRs; truncated length, length past the end, a repeated tag, a missing tag 1-5,
  invalid UTF-8, unpadded and padded Base64, tags 6-9 present, unknown tag 10 (ignored, recorded).
- `UblParserTest` and `UblChecksTest`: the freight invoice golden file (VALID); one file per failing check of 7.2
  (table-driven, expected status per file); DOCTYPE, external entity and entity expansion attempts are refused before
  any parse; amounts with three decimals fail `UBL_AMOUNT_SCALE`.
- `ForecastEngineTest`: same inputs and seed give identical JSON; percentiles by nearest rank on known samples;
  conditional lag draws never produce a date on or before `as_of`; an item older than every sample is OVERDUE; a
  PROVIDER_DELAY of `n` moves every draw of that provider by exactly `n` business days and nothing else;
  `fn_forecast_weeks` twin in Java (week 1 partial, Saturday edge); WAPE and coverage on a hand-computed example.
- `OrderMarginCalculatorTest`: each component mapping of 5.1 with provenance; RTO has two-way shipping and no revenue;
  line split sums to the order amount; ESTIMATED replaced by ACTUAL when the charge posts; marketplace keys.
- `AdSpendAllocatorTest`: equal shares with largest remainder by order number; a day without orders -> UNALLOCATED; a
  late order re-splits the day.
- Posting-rule tests (postingrules' R1 harness) for each event of 4.1-4.5 with the 9.4 payloads: balanced in functional
  and transaction currency, every control-account line keyed, overflow and deficit branches, zero lines skipped.
- Contract terms validation per kind (valid 3.5 examples pass; missing members give 400 `validation_failed`).

### 12.2 Property tests (jqwik if R1 uses it, else seeded JUnit repetitions; seeds printed on failure)

1. **Incremental equals rebuild:** random sequences of order changes and posted events applied through the two jobs in
   random order produce the same `order_margin` rows as `profitability.rebuild` (5.1 step 7).
2. **Landed cost is order-independent:** approving the same set of consignment bills in any order ends with the same
   last LANDED cost per SKU; allocations always sum to the cost bills' nets; each SKU's allocation is within one minor
   unit of its exact share.
3. **Forecast bands:** random open-item sets and samples give `p10 <= p50 <= p90` for inflows, net and closing in every
   week, and the trigger accepts every engine output.
4. **Wallet posting:** random wallet statements (credits, fees, payouts, deficits, carry-forwards) keep `WALLET:` and
   `PROVIDER_AP:` keys from crossing zero and leave the ledger wallet balance equal to `max(closing, 0)`.

### 12.3 Integration (Testcontainers, module-scoped; upstream rows inserted directly, SPEC 4.1)

`R2cMigrationIT` (fresh database: union CHECKs keep every listed value; MZ030, MZ031, MZ032 and MZ008 raised as
specified with their problem mapping; `sales_order_payments_guard` keeps `payments` append-only and its sums right);
`WalletStatementIT`, `PayoutStatementIT`, `MarketplaceStatementIT` (fixture files through intake to journals: exact
postings by key for the 9.4 cases); `PrepaidFlowIT` (capture -> delivery -> payout -> bank; refund of a cancelled order;
chargeback, reversal and write-off); `SallaConnectorIT` (signature, duplicates, ordering guard, invoice reference,
`v_issued_document_ref`); `UblUploadIT` and `QrCheckIT` (E5 in both forms, idempotency, SHA dedupe, BOOKS-only 404,
draft-bill job enqueued with a stand-in handler); `LandedCostIT` (stand-in `payables.v_bill` and `v_bill_line` created
in the test schema with the columns of seam G2; LANDED rows equal 9.4; a freight credit note recomputes);
`EstimateFeesParityIT` (`settlement.fn_estimate_fees` equals the Java fee audit on 500 random shipments per contract
kind); `ForecastIT` (a stored SNAPSHOT validates; E2 live scenario; a BACKTEST's open items equal `v_open_item` captured
at that date in a clock-advance scenario); `MarginApiIT` (E3 GROUP, ROLLUP and CUBE equal a brute-force Java aggregation
of the same rows, GROUPING flags; E4); `GroupCashIT` (latest rate on or before `:today`, same-currency rate 1, missing
rate); `SqlContractTest` rows of 3.1; `ApplicationModules.verify()` with the 13.4 dependencies.

### 12.4 State machines (one replay test per machine, the tour's transitions)

Forecast run (7.1, including MZ008 on a forbidden transition); e-invoice evidence statuses (7.2, one document per
status); exception additions (7.3: OPEN -> RECOVERED by statement, DISMISSED refused, write-off path); statements of the
new kinds (7.4: to BANKED by a payout match; a negative statement to CLOSED by a carry-forward); SA01 go-live (7.5).

### 12.5 Isolation (portal-readable: none; staff, system, missing principal: all relations)

- `RowLevelSecurityIT` (R1, automatic) covers `treasury.forecast_run`, `profit.order_margin`, `tax.e_invoice_document`
  and every new view (security_invoker); the uncovered list stays empty.
- `EntityIsolationR2cIT`: a staff session scoped to SA01 sees no EG01 row in any R2c relation and vice versa (E1's group
  tile lists only in-scope entities); E2/E4 for an out-of-scope entity give 403 `entity_out_of_scope`.
- `PrincipalIsolationIT` (P2) for the R2c relations: portal principal sees nothing, a missing principal sees nothing,
  system sees all.

### 12.6 Concurrency (`ConcurrencyR2cIT`, real threads, `CountDownLatch` start)

1. Two `profitability.orders-changed` jobs for the same order at once: no error, final rows equal one run.
2. Two `commerce.apply-landed-cost` jobs with the same trigger: one set of rows; the second is a no-op success.
3. Two clock advances crossing the same Sunday: one SNAPSHOT for that date.
4. The same UBL file uploaded by two sessions at once: one row; the other gets 200 `duplicateOf`.
5. A payout posting and a bank auto-match on the same `PAYOUT:` key at once: both succeed in some order and the key
   never crosses zero (R1's per-entity posting serialization).
6. The same capture webhook processed twice at once for one order (two inbox rows, same `transactionRef`): one array
   element, one `PaymentCaptured`.

### 12.7 Web and tour

Vitest: band chart figures table, margin table subtotal rendering from `grouping`, provenance chips, QR form validation,
evidence checks table. Playwright: `r2c-cash-and-margin.spec.ts` (section 10), Chromium as R1; `playwright --list` in
the lane, full runs only through heavy.sh.

## 13. Lanes

Protocol, commands and copy-back as docs/spec/lanes.md (lane copies under `.lanes/<lane>/`, heavy commands only through
`bash /d/Freelance/_shared/heavy.sh`, report format). Lanes, phases and shared-file owners are integration 10; this
section only lists R2c's share. Backend paths are under `backend/src/main/java/app/mizan/` and
`backend/src/main/resources/`; tests mirror them under `src/test/`.

### 13.1 Phase C: contracts (integrator, once for R2a, R2b and R2c)

R2c's part of phase C: the platform rows of section 11; every R2c migration file of 2.0 with its DDL, triggers, views
and functions as specified (lanes may later change only the bodies of their own views and functions, never the column
lists); every job payload record of section 5, `ledger.EventsPosted` and `treasury.ForecastRuns`;
`tax.ReceivedDocument`; the R2c rows of the merged chart resources and of `OpenItemKeys`; the OpenAPI entries for E1-E4,
the KSA forms of `POST /api/e-invoices` and the additive DTO fields of 6.3, with regenerated TypeScript types;
`SqlContractTest` rows; the `Permission`/`Role` rows; empty feature folders `features/treasury` and
`features/profitability` and the `e-invoices/ksa` route stub inside `features/tax`, with `routes.tsx` and `messages.ts`
stubs (WEB-D registers them). Exit as integration 10.1: the backend compiles, migrations apply fresh,
`ApplicationModules.verify()`, `RowLevelSecurityIT` and `PrincipalIsolationIT` pass.

### 13.2 Build lanes (integration 10.2; R2c scope after each lane's R2a and R2b scope)

| Lane | R2c backend and migrations | R2c web and other | Delivers |
|---|---|---|---|
| PLAT | `platform/**` R2c rows; `V168`, `V169` | none | 2.1 |
| LED | `ledger/**`, `postingrules/**`; `V19_7`; `ledger/chart-*.json`, `postingrules/r2c.json`, the KSA ruleset | none | 2.2, 2.3, 4 (all rules), chart installer, posting worker feed (`profitability.events-posted`) |
| TAX | `tax/**` (sub-package `tax/ksa`); `V128` | `features/tax` route `e-invoices/ksa` | 2.4, E5, 7.2, UBL and QR checks, KSA tax codes API |
| COM | `commerce/**`, `intake/**`; `V39_7` | `features/commerce/**`, `features/intake/**` | 2.5, 2.6, 3.3, Salla and Shopify topics, payment transactions and their events, money journey hops, landed-cost apply job, new templates and canonical lines |
| OPS | `settlement/**`, `banking/**`, `disputes/**`; `V59_7`, `V79_7` | `features/providers/**`, `features/banking/**`, `features/disputes/**` | 2.7-2.9, 3.5, 5.4, `fn_estimate_fees` with its parity test, 7.3, 7.4 |
| TRE | `treasury/**` (new module); `V140`; `treasury/due-rules/**` | `features/treasury/**` | 2.10, 5.5-5.7, E1, E2, 7.1, screen 37, `GroupCashTile` |
| REP | none | the one-line `GroupCashTile` mount in `features/cockpit` | screen 2 change of 8.5 |
| PRF | `profitability/**` (new module); `V150` | `features/profitability/**` | 2.11, 5.1-5.3, E3, E4, screen 38 |
| GEN | `seed/generator/r2c/**`, `seed/r2c/**` (`R2cSeedSteps` and helpers), its registration in the builder; resources `seed/catalog/products-ksa.json`, `seed/contracts/{SALLA,KEMETPAY,SAHL,SOUQLY}.json` and their four rows in `providers.json` | `docs/spec/generator.md` (an appended R2c section only) | 9.2-9.6, the R1 byte-identity test |
| WEB-D | none | entity switcher, registration in `src/app/features.ts` and `src/i18n/catalog.ts` | G9 |
| E2E | none | `e2e/tours/r2c-cash-and-margin.spec.ts`, `e2e/support` use | section 10 |

Lanes put R2c code in new files where they can (sub-packages such as `tax/ksa`, `settlement/payout`,
`settlement/marketplace`, `commerce/salla`) and limit edits of existing R1 files to the rows of section 11. Lanes code
against phase C's records and views and test with upstream rows inserted directly (SPEC 4.1): PRF tests use fixture rows
in commerce, settlement and ledger tables; TRE tests insert open items, contracts and bank matches; TAX's draft-bill
path and PRF's landed cost use stand-in `payables.*` rows until PAY's R2a code is merged.

### 13.3 Phase G: gates (integrator and E2E)

Merge lanes; run the seed builder in the order of 9.3; run the tours in integration 8.1 order (R1, R2a, R2b, R2c, then
R3) on one seed; `ConcurrencyR2cIT`; update `docs/SPEC.md` 4.1, 4.2, 4.3, 3.4, the module table and section 11's tour
name from this file (the integrator, not a lane, edits SPEC).

### 13.4 Java dependencies (rows to add to SPEC 4.1)

```
treasury      -> platform (ClockAdvanceListener, JobQueue, AuditLog); SQL only: ledger, commerce, settlement, banking,
                 payables (R2a view), tax (R2b view)
profitability -> platform, ledger (EventsPosted payload), commerce (OrdersChanged, LandedCostApplication payloads),
                 intake (StatementPublished payload); SQL only: settlement, disputes, payables (R2a views)
postingrules  -> unchanged (enqueues profitability.events-posted with ledger.EventsPosted)
commerce      -> unchanged (OrdersChanged is its own record; enqueues profitability.orders-changed)
tax           -> unchanged (enqueues payables.create-draft-bill with R2a's tax.ReceivedDocumentParsed)
settlement    -> unchanged (StatementRecovery is a disputes payload; settlement already depends on disputes)
seed          -> treasury (ForecastRuns.queueBacktest), as for the other owners' seed APIs
```

## 14. Seams and needs from others

Every seam below is settled in r2-integration.md; the column "Settled by" names the section. Stand-ins are for lane
tests only.

| Id | From | What R2c needs | Settled by | Stand-in in lane tests | Integrator check |
|---|---|---|---|---|---|
| G1 | R2a | `tax.e_invoice_document` created complete by `V120` (base columns of r2a.md 2.5 plus the R2c columns of 2.4), `ReceivedDocuments.linkBill`; R2a's `payables.create-draft-bill` accepting `sourceFormat` `ETA_JSON` and `UBL_2_1`, copying the payload's `consignmentRef` to the bill and each line's `sku`, `costComponent` and `taxCode` to the bill line; `bill.source` CHECK `MANUAL, ETA, UBL, PORTAL, PAYROLL` (UBL bills get `UBL`); `GET /api/e-invoices` with `countryPack` and `evidenceStatus` filters and R2c's fields; `POST /api/e-invoices` accepting R2c's multipart forms | 4.1, 4.2, 4.5, 7.1 | stub job handler asserts the job row | one column list; `bill.source` UBL |
| G2 | R2a | `payables.v_bill` (incl. `consignment_ref`, `approved_on`, `voided_on`) and `payables.v_bill_line` (incl. `sku`, `cost_component`, `quantity`, `net_minor`), events `BillApproved`, `CreditNoteApproved`, `BillVoided` (R2c reads `billId` only); the bill form shows `consignment_ref`, line `sku` and `cost_component` for KSA entities | 4.5 G2 | stub `payables` views in test resources | the bill form fields |
| G3 | R2a | `payables.v_cash_expectation` with the columns of 3.1, `reference` = the open-item key | 4.5 | absent (treasury skips it) | tour step 6 shows PAYROLL |
| G4 | R2a | `customer_refund.method` `ORIGINAL_PAYMENT` (delivered prepaid order refunded at the gateway: no payment; `RefundApproved` credits `GATEWAY_CLEARING [PSPTX:{providerCode}:{refundTransactionRef}]`); the `refunds/create` split of 2.5 | 4.5 G4 | none (no seed case) | posting rule present |
| G5 | R2a | `PayablesSeed.createApproved(bill, approvedOn)` under `SeedClock.at(date)`; SA01 policies for R2a's subject types (R2c's `V169` rows c08-c0f) | 2.2, 4.5 G5 | PRF and TAX tests use stand-ins | the four SA01 bills of 9.4 exist with their dates |
| G6 | R2b | `tax.v_cash_expectation` under `VAT:{entityCode}:{periodCode}` and `WHT:{entityCode}:{periodCode}` (`yyyy-mm` EG VAT, `yyyy-Qn` WHT and KSA VAT), `reference` = the open-item key | 4.5 | treasury's own VAT estimate (5.5 step 7) | tour step 6 shows VAT |
| G7 | R2b | STOCK_SNAPSHOT line `{sku, location, qtyOnHand}` and its template; R2b's `fn_sku_costs_at` (`V39_5`) reads R1's `v_product_cost` (highest `revision` per date) with the greatest `effective_from`, so `V39_7` does not re-create it (2.5) | 4.5 (cost rule; D39 replaces `seq` with R1's `revision`) | R2c's tests insert STOCK_SNAPSHOT lines directly | one payload shape; same-day LANDED row wins |
| G8 | R2b | the output-coverage engine reads `commerce.v_issued_document_ref` as the KSA source (PRODUCT 4.6 step 7) | 4.5 | none | KSA coverage source listed |
| G9 | WEB-D | entity switcher in the header strip when `me.entities` has more than one entity (sets `X-Mizan-Entity`, kept in sessionStorage, invalidates every query, shows the entity currency); registration of `treasury`, `profitability` and the `e-invoices/ksa` route of `tax` | 6.4 | the tour may set the header by API only while the switcher is late (not accepted at the gate) | switcher test ids of 8.5 |
| G10 | R2b | `revalue` and `report_line` for R2c's accounts in the merged chart resource (R2c's proposals in 2.2) | 4.5 G10 | none | R2b's report-line test lists R2c's system keys |
| G11 | integrator | slots (`_7`, `V128`, `V140`, `V150`, `V168`-`V169`), SQLSTATE block MZ030-MZ039, policy ids c01-c14, one e-invoice list path, tax budget (R2c adds no tax endpoint), tour name, R1 tour assertions against the 180 prepaid orders `#SB9001`-`#SB9180` (COD 0, on no R1 statement) | 1, 2, 4.2, 7, 8 | none | all tours green on one seed |

## 15. Decisions

Each decision states what was chosen where PRODUCT or SPEC left room, and why.

- **D1** The tour file is `e2e/tours/r2c-cash-and-margin.spec.ts` (PRODUCT 11); SPEC 11's outline name
  `r2c-group-and-margins.spec.ts` is replaced when the integrator updates SPEC. PRODUCT is the product source of truth.
- **D2** The KSA entity `SA01` runs in BOOKS mode (UBL bills and QR checks are tax-evidence features, which PRODUCT 1
  gives to Books mode only), functional currency SAR, cut-over 1 Sep 2026 so it has three posted months of history for
  lags and backtests; the tenant keeps one business date for both entities.
- **D3** Gateway, BNPL and marketplace money lands in a new EG01 account `ALX-EGP` (opened 2 Nov 2026 with balance 0)
  rather than in PCB or DTB, so R1's bank files, their planted matching cases and R1's tour stay untouched.
- **D4** The KSA chart reuses the EG chart's codes and system keys (only names and bank accounts differ); posting rules
  address accounts by system key, so one rule file serves both country packs.
- **D5** Phase 2 QR tags 6-9 are recorded as present or absent and never verified (no cryptographic stamp, hash or
  signature checks); a Phase 1 QR is normal before a taxpayer's integration wave, so absence is NOT_APPLICABLE, not a
  warning.
- **D6** QR checks take the Base64 text (keyboard-wedge scanner or paste); Mizan never decodes images (PRODUCT 6: PDFs
  and images are evidence only, never parsed; no OCR).
- **D7** R2c seeds the KSA tax codes and lists their return boxes (2.4) as data for R2b's box mapping, so R2b's engine
  can extend to KSA later; the KSA VAT return build is not in R2c (PRODUCT 11 lists no KSA return).
- **D8** Ad spend is not posted by R2c: the card charges reach the ledger through R2a's card statements. AD_SPEND files
  only feed the margin allocation, in the entity's functional currency (a file in another currency is rejected by its
  template), so margins never mix currencies.
- **D9** Gateway, BNPL and marketplace statements arrive by upload through intake (no scheduled pull from a mock API):
  one pipeline for every inbound file (PRODUCT 10.2).
- **D10** Landed cost changes the SKU cost used for later deliveries only; stock on hand is not revalued and no journal
  posts (no perpetual inventory, PRODUCT 4.1 and 14); the month-end true-up (R2b) catches the difference.
- **D11** R2 migrations inside R1 ranges require a freshly built database; Flyway stays at `outOfOrder=false` because
  the seed is rebuilt per release anyway and out-of-order history would hide ordering bugs.
- **D12** Entity-owned seed rows are installed by the seed builder through owner APIs, not by migrations, because module
  migrations run before the platform's R2 range creates SA01; only SA01's platform rows are SQL (as EG01's in V5).
- **D13** Enumerated CHECKs that several R2 milestones widen are rewritten as the full PRODUCT lists, so merge order
  cannot drop a value.
- **D14** R2c's SQLSTATEs use the block MZ030-MZ039 (integration 2.1; R1 MZ001-MZ009, R2a MZ010-MZ019, R2b
  MZ020-MZ029, R3 MZ040-MZ049), so the parallel contracts cannot collide.
- **D15** The KSA calendar's lunar holidays are estimates marked "verify per client", exactly like R1's EG calendar; no
  KSA holiday falls inside the tour window (24 Nov - 19 Dec 2026).
- **D16** Prepaid money waits on a new control account CUSTOMER_PREPAYMENTS keyed `DEPOSIT:{orderId}` instead of making
  R1's CUSTOMER_DEPOSITS a control account, which would change R1's CashCollected rule and its tests.
- **D17** Scenarios are computed on request from the live ledger (base and varied with the same seed) and never stored;
  only weekly snapshots and backtests are `forecast_run` rows. This keeps treasury at two endpoints (PRODUCT 10.3
  ceiling) with one scenario type and makes the comparison apples to apples.
- **D18** Margin rows are per order line; order-level amounts (fees, shipping, ad spend) are split to lines by largest
  remainder on line gross, so SKU and order roll-ups agree to the minor unit.
- **D19** Treasury and profitability read R2a's and R2b's views (`payables.v_bill`, `v_bill_line`, `v_cash_expectation`,
  `tax.v_cash_expectation`) with runtime SQL guarded by `to_regclass`, never from a view defined in their own
  migrations. Phase C creates all of them, so the guard only matters for lane tests that run without the upstream
  module; it keeps treasury's and profitability's SQL contracts free of payables and tax columns.
- **D20** A wallet statement whose opening balance disagrees with the ledger's `WALLET:` balance posts nothing and
  raises STATEMENT_GAP (R1's type), like a bank statement gap; a pooled wallet has no per-line oracle stronger than
  balance continuity.
- **D21** Marketplace sales and returns are recognized from the weekly statement (Souqly owns the customer order; Mizan
  never sees it as a commerce order); COGS uses the SKU cost in force on the item's date.
- **D22** At delivery the prepayment applied is the smaller of the net captured amount and the delivered gross; any
  excess stays on `DEPOSIT:` until a refund, so a partial delivery never over-recognizes revenue.
- **D23** Re-issued wallet, payout and marketplace statements are not posted in R2c (no planted case, and R1's diff
  posting is courier-specific); they stay PUBLISHED with a "manual journal needed" note and their lines `HELD`. The
  ready-to-paste SPEC section 14 row is in integration 7.4.
- **D24** Profitability learns about posted events from a job the posting worker enqueues (`profitability.events-posted`
  with a ledger payload record), not from a listener SPI, to stay inside SPEC 4.1's four ways modules may talk; likewise
  ESTIMATED fees come from the SQL function `settlement.fn_estimate_fees` (parity-tested against the Java fee audit)
  rather than an injected settlement bean.
- **D25** Salla, its carriers and the consignment are on SA01; Kemet Pay, Sahl and Souqly are on EG01, so the Egyptian
  forecast (tour step 6) and profitability (step 7) include couriers, a gateway and a marketplace together. EG01's
  prepaid orders use a separate number range `#SB9001`.. so R1's generated files stay byte-identical.
- **D26** A chargeback "notice" is the CHARGEBACK line of the gateway's payout statement; there is no separate notice
  file. The exception claims against the gateway (representment) and closes by a reversal line or a write-off; it can
  never be dismissed while money sits on CHARGEBACKS_IN_DISPUTE.
- **D27** VAT on every new provider fee posts to Input VAT pending evidence under `FEEINV:{providerCode}:{yyyy-mm}` like
  R1's courier fees, so R2b's fee-invoice tie-out treats platforms, gateways and marketplaces the same way.
- **D28** Forecast bands come from a seeded Monte Carlo over empirical business-day lags (2,000 runs, nearest-rank
  percentiles); outflows are deterministic; contract lags (uniform over expected lag + grace) replace history below 30
  samples; items older than every observed lag are shown as overdue, not forecast. Backtests use inflows only, because
  published outflow views describe the present, not the past.
- **D29** The group currency is the primary entity's functional currency; each entity converts at the latest recorded
  rate from its currency to the group currency on or before the business date; no inverse or cross rates are derived,
  and a missing rate is shown rather than guessed.
- **D30** Treasury's KSA VAT estimate assumes quarterly filing (the period for turnover up to SAR 40 million); the due
  rule lives in a data file so a monthly filer is a one-line change.
- **D31** Allocation methods are fixed per component (freight by quantity; customs, clearance and other by value); every
  approval recomputes the whole consignment from one base (the cost in force on the goods bill date without this
  consignment's rows, and the latest stock snapshot on or before that date); new rows take effect on the approval date.
  The intra-group export side in EG01's books is not modelled (no eliminations, PRODUCT 14).
- **D32** For every R2c provider the payout reference equals the statement reference (one payout per statement), so
  `PAYOUT:{statementKey}` links statement, payout and bank line without another table.
- **D33** R2c adds four endpoints (treasury 2 of 2, profitability 2 of 2; integration 7.2 totals R2 at 52 of 61) and
  extends R1 and R2a endpoints additively: the UBL upload and the QR check are two multipart forms of R2a's
  `POST /api/e-invoices` (tax #2, counted for R2a), e-invoice lists use R2a's `GET /api/e-invoices`, landed costs
  `GET /api/products?include=costs`, payment and chain data R1's order and money-journey endpoints. No budget
  deviation.
- **D34** The R2c tour runs on the `going-live` scenario of the merged R2 seed (steps 2, 5 and 6 need R2a's bills and
  payroll; VAT comes from R2b's view or treasury's estimate); every R2c lane is still testable alone through stand-ins.
- **D35** The KSA evidence screen lives in `features/tax` at route `e-invoices/ksa` (SPEC 1.1's folder for the tax
  module; integration 6.4): one TAX lane owns `features/tax`, so the earlier separate folder `features/einvoice-ksa` is
  dropped, and its test ids use the feature prefix `tax-ksa-`.
- **D36** R2c's new tables make no portal call: R2a's `V9_3` makes `platform_enable_rls` deny portal principals by
  default, and phase C writes it before every R2 table (integration 4.3). The earlier null-column fence calls are
  dropped. `PrincipalIsolationIT` asserts that R2c's relations are empty for a portal principal.
- **D37** Mobile-wallet money accounts (money-account kind WALLET, already accepted by R1's `money_account_kind_check`;
  r2a.md lists their seed and screen under R2c) get no R2c seed and no screen: PRODUCT 11's R2c tour and PRODUCT 8.4's
  R2 seed name no such account. Their statements import as BANK-kind files against the WALLET account and reconcile with
  R1's banking flow, so nothing in the platform-wallet design depends on them. The ready-to-paste SPEC section 14 row is
  in integration 7.4.
- **D38** Prepaid captures and refunds are a JSON array on `sales_order` (`payments`), not a new table, to keep PRODUCT
  10.2's inventory (commerce adds only `customer_refund` in R2); an append-only trigger, the per-order row lock and
  unique business-event keys give the same guarantees a table with a unique key would.
- **D39** Where the landed R1 code already has what an earlier draft of this file added, R2c uses R1's object and adds
  nothing: `ledger.v_fx_rate` (columns `base_currency`, `quote_currency`, `rate_date`, `kind`),
  `ledger.v_business_event` (with `payload`), `business_event_source_idx`, `commerce.v_order_line`,
  `banking.v_money_account_position` (instead of a new `v_money_account_status`), the 15 intake kinds (no `V49_7`), the
  exception types GATEWAY_FEE_MISMATCH and CHARGEBACK (V79_7 adds only `recovery.posted_by`), the unconstrained ruleset
  `country_pack` (no `V24_7`), R1's `product_cost.revision` as the same-day tie-break (instead of a new `seq`), R1's
  `product_cost.source` widened with `LANDED` (instead of a new `provenance` column), `settlement_line.order_number`,
  `charged_fees_minor`, `charged_vat_minor`, `net_minor` and status `HELD` (instead of new columns and a new status),
  `WriteOffApproved`'s `receivableKey` (instead of a new `openItemKey`), the per-fee-type `COURIER_FEES_{feeType}`
  accounts and R1's `illegal_transition` problem. Integration 1.2 and 4.5 now say the same (critic pass: `V19_7`
  holds only `fn_open_items_as_of`, `V24_7`, `V49_7`, `V69_7` are not created, the tie-break is `revision`).
- **D40** R1's `sales_order.payment_method` (`COD`, `PREPAID`) stays the payment class; the instrument of a prepaid
  order (`CARD`, `WALLET`, `BNPL`) is a new column `payment_instrument`, null exactly for COD. Rewriting R1's values
  would break R1's processors and tests. Profitability's `payment_method` dimension is
  `coalesce(payment_instrument, payment_method)` for commerce orders and `MARKETPLACE` for marketplace rows.

### 15.1 PRF build decisions (lane PRF, phase B)

- **PRF-1** Marketplace line key is `{orderRef}:{sku}`: `settlement.v_order_charge` has no line number. Order-level
  marketplace fees and reimbursements are split over the SKUs by revenue (largest remainder).
- **PRF-2** A prepaid order without `payment_instrument` (R1 PREPAID orders, D-C3) gets `payment_method` CARD; an
  order channel outside `SHOPIFY/SALLA/SOUQLY` is stored as SHOPIFY (the column CHECK of 2.11).
- **PRF-3** Provenance of a (line, component) cell is ESTIMATED when any part of it is estimated (e.g. one shipment
  charged, another estimated), else ACTUAL; AD_SPEND is ALLOCATED. Estimated revenue only for outcome PENDING (5.1);
  estimated COGS for PENDING and LOST when no delivery event is posted.
- **PRF-4** Courier fee estimate: a FORWARD shipment that was picked up, is not cancelled and has no charge row for
  its AWB calls `fn_estimate_fees` with outcome `RTO` (status RETURNED) or `DELIVERED`, COD = `expected_cod_minor`,
  gross = the shipment lines' gross, date = `picked_up_on`. Gateway estimate: a CAPTURE whose `transaction_ref` has no
  PAYMENT_FEE charge, gross = capture amount, date = `occurred_on`.
- **PRF-5** Charge sign mapping: fee rows `-net_minor` (fee types DELIVERY/SHIPPING/SHIPPING_LABEL/LABEL/WEIGHT ->
  SHIPPING_FEE, RETURN/RETURN_LABEL/REFUSAL/RTO -> RETURN_FEE, COD/COD_FEE -> COD_FEE, PAYMENT_FEE/CAPTURE/MDR/... ->
  PAYMENT_FEE, SUBSCRIPTION -> PLATFORM_FEE, REFERRAL/FULFILMENT/STORAGE -> MARKETPLACE_FEE, else by provider kind);
  CHARGEBACK `-|amount|`, CHARGEBACK_FEE `-net`, CHARGEBACK_REVERSAL `+|amount|`. OPS's `v_order_charge` must keep
  `net_minor` = fee net (positive = charged) for fee rows.
- **PRF-6** Event resolution (5.1 step 1) scans every payload for `orderId`, `awb` and `shipmentId` members at any
  depth, plus `statementId` -> the statement's charges (orders by AWB / transaction ref / order id, and its
  marketplace keys); MarketplaceStatementVerified also uses its `source_id` as the statement.
- **PRF-7** OTHER from disputes (COD write-offs, claim recoveries by AWB) is not computed in R2c's first cut: the
  disputes payload shapes are not frozen; the component stays in the cube and the drawer.
- **PRF-8** E3/E4 DTOs keep the phase-C members (`MarginReport.groupBy`, `rows`, `totals`; `OrderMarginDetail.
  totalMarginMinor`, `lines`) and add the 6.2 members; rows and lines stay JSON objects (documented on the records),
  so the web reads them through `features/profitability/model.ts`. `dims` accepts a comma list or repeats; `groupBy`
  is an alias. Missing dims -> 400 `invalid_dimension`; missing or reversed range -> 400 `invalid_range`.
- **PRF-9** Landed cost skips (`landed_cost.skipped`) are logged, not audited (no audit entity for a consignment).
  The base cost reads `commerce.v_product_cost_history` by `entity_id`; on-hand reads the latest STOCK_SNAPSHOT in a
  PUBLISHED-or-later state. Allocations in the components JSON are ordered FREIGHT, CUSTOMS, CLEARANCE, OTHER (3.2).
- **PRF-10** `/app/profitability/landed-costs` reads COM's `GET /api/products?include=costs&costSource=LANDED` (6.3)
  and shows the latest LANDED row per SKU and consignment (`profitability-landed-row-{sku}`); it shows the empty state
  until COM ships `include=costs` and the `commerce.apply-landed-cost` handler.
