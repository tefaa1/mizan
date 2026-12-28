# Ledger, posting rules and tax (`app.mizan.ledger`, `app.mizan.postingrules`, `app.mizan.tax`, lane A)

Internal design of lane A for the build phase. The cross-module contract is SPEC 4.1-4.4 and 5.2; behaviour is
PRODUCT 3 (modules 1, 2, 9), 4.5 and 4.7; the rules are ADR-001 (invariant), 002 (multi-currency), 003 (open items),
004 (rule AST, generations), 005 (go-live), 007 (event inbox), 009 (cloning) and 011 (numbering). Where this file and the
SPEC disagree, the SPEC wins and this file is corrected. Decisions are numbered `D1..` (section 19).

Status (contracts phase, done):
- Migrations `V10__ledger_schema.sql` (schema, 8 tables, RLS, grants), `V11__ledger_views.sql` (7 views and
  `fn_account_balances`), `V12__ledger_clone.sql` (9 clone steps), `V20__posting_rulesets.sql` (table, view, clone step),
  `V25__tax_codes.sql` (table, view, clone step).
- Public API packages `app.mizan.ledger`, `app.mizan.postingrules`, `app.mizan.tax` (section 1).
- `BusinessEvents.submit` implemented for real (`ledger.internal.JdbcBusinessEvents`, section 9.1).
- The 15 endpoints of SPEC 5.2 answering 501 `not_implemented`, with complete DTOs.
- Tests: `LedgerContractIT`, `BusinessEventsIT`, `LedgerEndpointsIT`, `LedgerApiTest`, `LedgerStateMachinesTest`,
  `RulesetStateTest`.

Status (build phase, R1, done):
- Migrations V13 (invariant triggers, numbering function) and V14 (invariant report); no other new versions.
- Posting worker (`PostEventsHandler`, `PostingService`, `OpenItemBook`, `PeriodRouter`, `FxConverter`), numbering
  (`NumberJournalsHandler`), period close and balances (`PeriodCloser`), period creation on clock advance
  (`LedgerClockListener`), go-live (`ledger.internal.golive`), installers, seed hooks, the EG system and OPENING
  rulesets (`postingrules/eg-system.json`, `opening.json`), the rule AST parser and evaluator, and all 15 endpoints.
- Tests: unit (`EgRulesetsTest`, `OpenItemBookTest`, `PeriodRouterTest`, `FxConverterTest`, `TieOutsTest`), ITs
  (`PostingWorkerIT`, `LedgerInvariantsIT` with break-the-guard, `GoLiveTourIT` on the generator's go-live files,
  `LedgerModelIT` 1,000 seeded sequences, `LedgerSeedHooksIT`, `TaxAndRulesetInstallersIT`, `LedgerEndpointsIT`) and the
  spike `SpikePostingIT` (`@Tag("spike")`, writes `target/artifacts/spike-a-posting.json`).

## 1. Package layout

| Package | Content |
|---|---|
| `app.mizan.ledger` (API) | `BusinessEvents`, `BusinessEventDraft`, `BusinessEventTypes`, `BusinessEventStatus`, `LedgerJobs` (+ `NumberJournals`), `GoLiveApproved`, `SystemAccounts`, `OpenItemKeys`, `AccountType`, `Side`, `PeriodKind`, `PeriodStatus`, `LineKind`, `JournalKind`, `JournalComposer` (SPI), `LedgerSetup` |
| `ledger.internal` | `JdbcBusinessEvents` (done), `GoLiveTransitions` (done); build: `PostEventsHandler`, `PostingService`, `PeriodRouter`, `FxConverter`, `OpenItemSplitter`, `JournalNumbering` + `NumberJournalsHandler`, `PeriodCloser`, `Balances`, `GoLiveService`, `TieOuts`, `GoLiveFilePublishedHandler`, `GoLiveApprovalHandler`, `JdbcLedgerSetup`, `InvariantReport`, query classes per endpoint |
| `ledger.web` | `AccountsController`, `PeriodsController`, `JournalsController`, `OpenItemsController`, `BusinessEventsController`, `LedgerReportsController`, `GoLiveController`, `InvariantsController`, DTOs, `LedgerWeb` |
| `app.mizan.postingrules` (API) | `RulesetState`, `RulesetKind`, `RulesetPurpose`, `SystemRulesets`, `PostingRulesets` |
| `postingrules.internal` | build: `ast` (sealed AST records), `RulesetParser`, `Evaluator`, `RulesetComposer` (implements `JournalComposer`), `RulesetRepository`, `JdbcPostingRulesets` (installer) |
| `postingrules.web` | `PostingRulesetsController`, DTOs |
| `app.mizan.tax` (API) | `TaxCodeKind`, `TaxCodes`, `TaxSetup` |
| `tax.internal` | build: `JdbcTaxSetup` (installer), `TaxCodeQueries` |
| `tax.web` | `TaxCodesController`, `TaxCodeDto` |

Module dependencies: postingrules -> ledger (API: `JournalComposer`, `SystemAccounts`, `OpenItemKeys`, enums) and
platform; ledger -> platform only (it finds the composer as a Spring bean of its own API type, D3); tax -> platform.
Nobody depends on postingrules or tax beans. Other modules use `BusinessEvents`, the type/key helpers and the views.

## 2. Data model

All tables: `tenant_id` references `tenant on delete cascade`; entity-owned tables have `entity_id` references
`legal_entity` and composite FKs `(x_id, entity_id)` so a row can never point into another entity. `created_at` has no
default: the service binds `AppClock.instant()` (business SQL never reads the database clock). Columns carry SQL
comments in the migrations; this section gives the meaning and the rules.

### 2.1 `ledger.account` (chart of accounts, per entity)
`code` (`^[0-9A-Z][0-9A-Z._-]{0,19}$`, unique per entity), `system_key` (unique per entity when set, `^[A-Z][A-Z0-9_]*$`),
`name_en`, `name_ar`, `type` ASSET/LIABILITY/EQUITY/INCOME/EXPENSE, `normal_side` DEBIT/CREDIT, `is_control` (postings
need an open-item key), `parent_id` (header in the same entity), `is_postable` (false = header), `currency` (null = any;
set = postings must be in it, used by the CURRENCY_EXCHANGE_* trading accounts), `exportable` (false for the
system-of-record clearing accounts), `is_active`, `version`.
- Checks: a header is never a control account; a header has no postings (trigger, 7.1).
- App grants: insert; update of names, `system_key`, `parent_id`, `is_postable`, `exportable`, `is_active`, `version`
  only (type, side, control flag and code never change once postings may exist).

### 2.2 `ledger.fiscal_period`
`code` (`OPENING` or `yyyy-mm`), `kind` OPENING/REGULAR, `fiscal_year`, `start_date`, `end_date`, `status`
OPEN/SOFT_CLOSED/CLOSED/REOPENED, `soft_closed_at/by`, `closed_at/by` (last close), `reopened_at/by`, `close_count`,
`version`.
- One OPENING period per entity (partial unique index). REGULAR periods are calendar months (D9); they never overlap
  (service rule; the router creates missing months, 9.5).
- The OPENING period spans the month that ends at `legal_entity.opening_period_end` (the story: 2026-10-01..31).

### 2.3 `ledger.fx_rate` (tenant-wide)
`base_currency`, `quote_currency` (1 base = `rate` quote), `rate_date`, `kind` SPOT/CLOSING/AVERAGE/DOCUMENT, `rate`
numeric(24,12) > 0, `source`. Unique per (tenant, base, quote, date, kind, source). Append-only (insert, select).

### 2.4 `ledger.business_event` (the transactional inbox, ADR-007)
`event_type`, `event_key` (unique per tenant), `document_date`, `source_module`, `source_type`, `source_id`, `payload`
(JSON object), `status` PENDING/POSTED/FAILED, `attempts`, `last_error` (`code: message`),
`posted_at` (set exactly when POSTED, check), `created_at`. `last_error` is a sanitized `code: message` (never SQL text).
- Partial index on PENDING `(tenant_id, created_at, id)` for the worker; list index `(entity_id, created_at desc, id
  desc)`; source index `(entity_id, source_type, source_id)`.
- App grants: insert; update of `status, attempts, last_error, posted_at` only (the event itself is immutable).

### 2.5 `ledger.journal`
`period_id` (where it posted), `document_date`, `late` + `original_period_id` (the period of the document date when the
router moved it, 9.5), `kind` RULE/REVERSAL/ADJUSTMENT, `source_module/type/id`, `business_event_id` + `generation`
(both set or both null), `reverses_journal_id`, `ruleset_id/version`, `rule_id`, `description`, `number` +
`number_year` + `number_seq` + `numbered_at` (all null until numbered, then all set), `posted_by` (user of the command,
null for the worker), `created_at`.
- `journal_event_generation_key unique (business_event_id, generation)`; `journal_reverses_journal_id_key unique
  (reverses_journal_id)` (mapped to MZ006); `unique (entity_id, number)`, `unique (entity_id, number_year,
  number_seq)`; `journal_posting_ref_key unique (id, entity_id, period_id, document_date)` (target of the posting FK).
- Checks: REVERSAL exactly when `reverses_journal_id` is set; a journal never reverses itself; `late` when
  `original_period_id` is set.
- App grants: insert; update of the four number columns only (numbering, 10.1); no delete.

### 2.6 `ledger.posting` (append-only)
`journal_id`, `line_no` (unique per journal), `account_id`, `txn_currency`, `txn_amount_minor`,
`functional_amount_minor` (signed, + = debit), `fx_rate_id`, `open_item_key`, `party_id`, `line_kind`
NORMAL/REVALUATION/REALIZED_FX/FX_ROUNDING, `tax_code`, `memo`, `document_date` and `period_id` (copies of the journal's,
guaranteed by the FK `(journal_id, entity_id, period_id, document_date) -> journal`), `created_at`.
- Checks: not both amounts zero; a zero transaction amount only for the FX line kinds (ADR-002); both amounts have the
  same sign; key shape `^[A-Z][A-Z_]*:[^[:space:]]+$`, at most 200 chars.
- Indexes: `(entity_id, account_id, document_date, id)`, `(entity_id, period_id, account_id)`, partial `(entity_id, account_id, open_item_key)`,
  partial `(fx_rate_id)`.
- App grants: insert and select only.

### 2.7 `ledger.open_item` (derived from postings in the same statement, ADR-003)
`account_id`, `item_key`, `key_prefix` (generated), `side` (sign of the first movement), `currency` (transaction
currency of the item), `balance_minor` (signed, + = debit), `functional_balance_minor`, `original_minor` (signed sum of
the movements on its own side), `party_id`, `opened_on`, `last_movement_on`, `closed_on` (set exactly when the balance
is zero), `posting_count`, `version`.
- `open_item_account_key_key unique (entity_id, account_id, item_key)`; `open_item_side_check` (DEBIT: balance and
  original >= 0; CREDIT: <= 0; mapped to MZ003); `abs(balance) <= abs(original)`; dates ordered.
- Indexes: partial open items `(entity_id, account_id, opened_on) where closed_on is null`, `(entity_id, key_prefix,
  closed_on)`, partial `(entity_id, party_id)`.
- App grants: insert; update of the balance columns, `party_id`, dates, `posting_count`, `version`.

### 2.8 `ledger.period_balance` (frozen balances of closed periods)
One row per `(period_id, account_id, txn_currency)`: `txn_debit/credit_minor`, `debit/credit_minor` (functional, gross
sums of the period's postings), `posting_count`, `computed_at`. Written by the close (10.2); deleted and rewritten by a
re-close after a reopen (R2b). App grants: select, insert, update, delete (derived data).

### 2.9 `posting.posting_ruleset`
`code` (`^[A-Z][A-Z0-9-]{1,39}$`), `version_no` (unique per entity and code), `name_en/ar`, `country_pack`, `kind`
SYSTEM/CUSTOM, `purpose` STANDARD/OPENING, `state` DRAFT/SIMULATED/PROPOSED/ACTIVE/SUPERSEDED/REJECTED,
`effective_from/to`, `definition` (JSON, section 12), `definition_sha256` (hex SHA-256 of the canonical JSON),
`based_on_id`, `simulation` (R2b result), `proposed_by/at`, `approved_by/at`, `approval_request_id`, `created_by`,
`version`.
- One ACTIVE version per `(entity_id, purpose)` (partial unique index); OPENING rulesets are SYSTEM.
- App grants: insert; update of the mutable columns (names, state, dates, definition while DRAFT, simulation, proposal
  and approval columns, `version`).

### 2.10 `tax.tax_code` (tenant-wide, per country pack)
`country_pack` EG/KSA, `code` (`^[A-Z]{2,3}-[A-Z0-9-]{2,30}$`), `name_en/ar`, `rate_bp` 0..10000, `kind`
OUTPUT/INPUT/INPUT_PENDING/EXEMPT/REVERSE_CHARGE, `effective_from/to`, `source` (law or circular), `last_verified`,
`verify_note`. Unique `(tenant_id, code, effective_from)`; EXEMPT has rate 0.

### 2.11 RLS and grants (all tables)
`platform_enable_rls` on every table (FORCE RLS, permissive `tenant_isolation`); `platform_enable_entity_rls` on the
entity-owned ones (restrictive `entity_scope`): account, fiscal_period, business_event, journal, posting, open_item,
period_balance, posting_ruleset. `fx_rate` and `tax_code` are tenant-wide. Nothing grants DELETE or TRUNCATE except
`period_balance` DELETE. `LedgerContractIT` asserts all of this.

## 3. Views (V11, V20, V25; all `security_invoker = true`, select granted to `mizan_app`)

Every view starts with `tenant_id`, `entity_id` (entity-owned bases), then the SPEC 4.4 columns in SPEC order, then
additions.

| View | SPEC columns | Additions |
|---|---|---|
| `ledger.v_account` | `id, code, system_key, name_en, name_ar, type, normal_side, is_control, parent_id, is_postable` | `currency, exportable, is_active` |
| `ledger.v_fiscal_period` | `id, code, kind, start_date, end_date, status` | `fiscal_year, closed_at, close_count` |
| `ledger.v_journal` | `id, number, document_date, period_id, period_code, late, source_module, source_type, source_id, business_event_id, generation, reverses_journal_id, reversed_by_journal_id, description, created_at` | `kind, original_period_id, ruleset_id, ruleset_version, rule_id, numbered_at` |
| `ledger.v_posting` | `id, journal_id, line_no, account_id, account_code, txn_currency, txn_amount_minor, functional_amount_minor, open_item_key, document_date, period_id` | `account_system_key, fx_rate_id, party_id, line_kind, tax_code, memo` |
| `ledger.v_open_item` | `id, account_id, account_code, account_system_key, item_key, key_prefix, side, balance_minor, original_minor, currency, party_id, opened_on, last_movement_on, closed_on` | `functional_balance_minor, posting_count` |
| `ledger.v_business_event` | `id, event_type, event_key, document_date, source_module, source_type, source_id, status, attempts, last_error, journal_id, created_at` | `posted_at, payload` |
| `ledger.v_fx_rate` | (lane A view) `id, base_currency, quote_currency, rate_date, kind, rate, source` | |
| `posting.v_posting_ruleset` | (lane A view) `id, code, version_no, name_en, name_ar, country_pack, kind, purpose, state, effective_from, effective_to, definition_sha256, based_on_id, created_at, definition` | |
| `tax.v_tax_code` | (lane A view) `id, country_pack, code, name_en, name_ar, rate_bp, kind, effective_from, effective_to, source, last_verified, verify_note` | |

- `v_journal.reversed_by_journal_id`: the journal whose `reverses_journal_id` is this one (unique, left join).
- `v_business_event.journal_id`: the event's journal of the highest generation (null while PENDING, for FAILED and for
  NothingToPost events). A reversed event (BankMatchReversed) shows its reversal journal.
- `ledger.fn_account_balances(entity uuid, as_of date)` returns `account_id, account_code, debit_minor, credit_minor,
  balance_minor` (+ `tenant_id, entity_id, account_system_key`) for every postable account of the entity, zeros
  included, functional currency, `balance = debit - credit`:
  - frozen part: `period_balance` of CLOSED periods with `end_date <= as_of`;
  - live part: postings of the other periods with `start_date <= as_of`, keeping a posting when its period ended by
    `as_of` or its `document_date <= as_of`.
  A late journal (document date in a closed period, posted in a later one) therefore counts from its posting period:
  the balance at a closed period's end always equals that period's frozen balance. SQL language, STABLE, SECURITY
  INVOKER, so RLS applies.

## 4. Cloning (V12, V20, V25; ADR-009, `docs/spec/platform.md`)

| Ordinal | Function | What it copies |
|---|---|---|
| 1000 | `clone_ledger_account` | accounts (parent remapped) |
| 1010 | `clone_ledger_fiscal_period` | periods, every one with status OPEN (restored at 1080) |
| 1020 | `clone_ledger_fx_rate` | rates |
| 1030 | `clone_ledger_business_event` | events; `event_key` and `payload` UUIDs remapped (below) |
| 1040 | `clone_ledger_journal` | all journals of the tenant in one statement |
| 1050 | `clone_ledger_posting` | all postings in one statement |
| 1060 | `clone_ledger_open_item` | open items (no `key_prefix`, it is generated) |
| 1070 | `clone_ledger_period_balance` | frozen balances |
| 1080 | `clone_ledger_period_status` | restores the seed's period statuses (`update ... where status <> 'OPEN'`) |
| 2000 | `clone_postingrules_posting_ruleset` | rulesets (`based_on_id`, users, approval request remapped) |
| 2500 | `clone_tax_tax_code` | tax codes |

- Every id and FK is `remap_id(old, target)` (users, parties, approval requests included), so the sandbox's rows
  reference each other exactly like the seed's.
- `ledger_clone_remap_key(key, target)` remaps the part after the first `:` of an event key when it is a UUID
  (`OrderDelivered:{shipmentId}` -> `OrderDelivered:{remap(shipmentId)}`); `ledger_clone_remap_json(payload, target)`
  remaps every UUID-shaped string in the payload (recursive). Producers in the sandbox then compute the same keys from
  their remapped ids, so a retried producer stays a no-op (D11). Open-item keys (AWBs, statement refs) contain no ids
  and are copied unchanged.
- Why the order works with the V13 triggers (statement-level, D2): journals of every generation and their reversals
  arrive in one statement (the generation and reversal checks see them all); postings arrive in one statement (every
  journal is complete when the balance trigger runs); periods are OPEN while postings are copied (the closed-period
  check passes) and get their status back afterwards; period statuses are therefore never guarded by a trigger (D10).
- The functions live in `public` with `set search_path = public, pg_temp`, `revoke execute from public`; only
  `platform_clone_tenant` (SECURITY DEFINER) runs them.

## 5. Chart of accounts, system keys, open-item keys (EG country pack)

### 5.1 The EG chart (`ledger/chart-eg.json`, installed by `LedgerSetup.installEntity`)

Bilingual, 4-digit codes, functional currency of the entity (`currency` null) unless stated. "Control" lists the key
prefixes an account carries (`is_control = true`); every other account takes no key (D7). Headers are not postable.

| Code | Name (en) | Name (ar) | Type | Side | System key | Control | Notes |
|---|---|---|---|---|---|---|---|
| 1000 | Assets | الأصول | ASSET | DEBIT | | | header |
| 1100 | Cash and banks | النقدية والبنوك | ASSET | DEBIT | | | header (parent 1000) |
| 1110 | PCB current account | حساب جاري - بنك الهرم التجاري | ASSET | DEBIT | | | money account `PCB-EGP` (banking `ledger_account_id`) |
| 1120 | DTB current account | حساب جاري - بنك دلتا ترست | ASSET | DEBIT | | | money account `DTB-EGP` |
| 1150 | Transfers in transit | تحويلات في الطريق | ASSET | DEBIT | `TRANSFERS_IN_TRANSIT` | XFER | own transfers between banks |
| 1200 | Cash at courier | نقدية لدى شركات الشحن | ASSET | DEBIT | `CASH_AT_COURIER` | SHIPMENT | one item per parcel |
| 1210 | Remittance in transit | تحويلات شركات الشحن قيد الوصول | ASSET | DEBIT | `REMITTANCE_IN_TRANSIT` | REMIT | per statement, credit note, claim |
| 1300 | Inventory | المخزون | ASSET | DEBIT | `INVENTORY` | | |
| 1400 | Input VAT | ضريبة القيمة المضافة على المدخلات | ASSET | DEBIT | `INPUT_VAT` | | evidenced input VAT (R2b moves 1410 here) |
| 1410 | Input VAT pending evidence | ضريبة مدخلات بانتظار المستند | ASSET | DEBIT | `INPUT_VAT_PENDING` | FEEINV | per provider and month |
| 1900 | Suspense | حساب معلق | ASSET | DEBIT | `SUSPENSE` | | unexplained differences |
| 2000 | Liabilities | الالتزامات | LIABILITY | CREDIT | | | header |
| 2100 | Provider payable | مستحقات شركات الشحن | LIABILITY | CREDIT | `PROVIDER_PAYABLE` | PROVIDER_AP, OVERPAY | deficits and overpayments |
| 2200 | Output VAT | ضريبة القيمة المضافة على المخرجات | LIABILITY | CREDIT | `OUTPUT_VAT` | | |
| 2210 | Reverse-charge VAT | ضريبة القيمة المضافة - التكليف العكسي | LIABILITY | CREDIT | `REVERSE_CHARGE_VAT` | | R2 |
| 2300 | Customer deposits | مقدمات العملاء | LIABILITY | CREDIT | `CUSTOMER_DEPOSITS` | | cash collected before delivery |
| 3000 | Equity | حقوق الملكية | EQUITY | CREDIT | | | header |
| 3900 | Opening balance clearing (system of record) | حساب وسيط الأرصدة الافتتاحية | EQUITY | CREDIT | `OPENING_BALANCE_CLEARING` | | `exportable = false` (PRODUCT 4.5) |
| 3910 | System of record clearing | حساب وسيط النظام المحاسبي الرئيسي | EQUITY | CREDIT | `SOR_CLEARING` | | `exportable = false`; bank lines booked elsewhere |
| 3950 | Currency exchange (trading) | حسابات تحويل العملات | EQUITY | CREDIT | | | header (ADR-002) |
| 3951 | Currency exchange EGP | تحويل عملات - جنيه مصري | EQUITY | CREDIT | `CURRENCY_EXCHANGE_EGP` | | `currency = EGP` |
| 3952 | Currency exchange USD | تحويل عملات - دولار أمريكي | EQUITY | CREDIT | `CURRENCY_EXCHANGE_USD` | | `currency = USD` |
| 4000 | Income | الإيرادات | INCOME | CREDIT | | | header |
| 4100 | Sales | المبيعات | INCOME | CREDIT | `SALES` | | |
| 4150 | Sales returns | مردودات المبيعات | INCOME | DEBIT | `SALES_RETURNS` | | contra revenue |
| 4200 | Shipping income | إيرادات الشحن | INCOME | CREDIT | `SHIPPING_INCOME` | | |
| 4300 | Refusal fee income | إيرادات رسوم الرفض | INCOME | CREDIT | `REFUSAL_FEE_INCOME` | | |
| 5000 | Expenses | المصروفات | EXPENSE | DEBIT | | | header |
| 5100 | Cost of goods sold | تكلفة البضاعة المباعة | EXPENSE | DEBIT | `COGS` | | |
| 5200 | Courier fees | مصروفات شركات الشحن | EXPENSE | DEBIT | | | header |
| 5210 | Courier fees - delivery | رسوم التوصيل | EXPENSE | DEBIT | `COURIER_FEES_DELIVERY` | | |
| 5220 | Courier fees - COD collection | رسوم تحصيل الدفع عند الاستلام | EXPENSE | DEBIT | `COURIER_FEES_COD_COLLECTION` | | |
| 5230 | Courier fees - returns | رسوم المرتجعات | EXPENSE | DEBIT | `COURIER_FEES_RETURN` | | |
| 5240 | Courier fees - refusals | رسوم الرفض | EXPENSE | DEBIT | `COURIER_FEES_REFUSAL` | | |
| 5250 | Courier fees - weight surcharge | رسوم الوزن الإضافي | EXPENSE | DEBIT | `COURIER_FEES_WEIGHT_SURCHARGE` | | |
| 5260 | Courier fees - other | رسوم شحن أخرى | EXPENSE | DEBIT | `COURIER_FEES_OTHER` | | aggregator fee |
| 5300 | Bank charges | مصروفات بنكية | EXPENSE | DEBIT | `BANK_CHARGES` | | |
| 5400 | COD losses | خسائر الدفع عند الاستلام | EXPENSE | DEBIT | `COD_LOSSES` | | write-offs |
| 5910 | FX rounding differences | فروق تقريب العملات | EXPENSE | DEBIT | `FX_ROUNDING` | | |
| 5920 | Realized FX gains and losses | أرباح وخسائر فروق العملة المحققة | EXPENSE | DEBIT | `REALIZED_FX` | | |
| 5930 | Unrealized FX gains and losses | أرباح وخسائر فروق العملة غير المحققة | EXPENSE | DEBIT | `UNREALIZED_FX` | | R2b revaluation |

- The generator's codes (1110, 1120, 1150, 1200, 1210, 1300, 1410, 2100, 2200, 2300, 3900) are exactly these; the
  go-live files reference them by code.
- 1110/1120 have no system key: banking events name the bank account by `ledgerAccountId` (`SystemAccounts.BANK` is a
  pseudo key that rules resolve from that payload member). R1 ships them in the EG chart because the story's money
  accounts need them before banking's seed creates `PCB-EGP` / `DTB-EGP` (D8; R2 chart mapping adds per-entity bank
  accounts).
- JSON shape: `{"countryPack": "EG", "accounts": [{"code", "nameEn", "nameAr", "type", "normalSide", "systemKey",
  "control", "parentCode", "postable", "currency", "exportable"}]}`, parents before children.

### 5.2 System keys (`SystemAccounts`) used by the rules (SPEC 4.3)
`CASH_AT_COURIER, REMITTANCE_IN_TRANSIT, TRANSFERS_IN_TRANSIT, INPUT_VAT_PENDING, INPUT_VAT, INVENTORY, SUSPENSE,
PROVIDER_PAYABLE, OUTPUT_VAT, REVERSE_CHARGE_VAT, CUSTOMER_DEPOSITS, OPENING_BALANCE_CLEARING, SOR_CLEARING, SALES,
SALES_RETURNS, SHIPPING_INCOME, REFUSAL_FEE_INCOME, COGS, COURIER_FEES_{DELIVERY, COD_COLLECTION, RETURN, REFUSAL,
WEIGHT_SURCHARGE, OTHER}, BANK_CHARGES, COD_LOSSES, FX_ROUNDING, REALIZED_FX, UNREALIZED_FX, CURRENCY_EXCHANGE_{CCY}`,
and the pseudo key `BANK`. A ruleset that names a system key missing from the entity's chart fails at activation
(R2b) and, for the seeded rulesets, in `PostingRulesetsIT` (every key of `eg-system.json` resolves in `chart-eg.json`).

### 5.3 Open-item keys (`OpenItemKeys`)

| Prefix | Value | Account | Opened by | Cleared by |
|---|---|---|---|---|
| `SHIPMENT` | normalized AWB (`commerce.v_shipment.awb_normalized`) | 1200 | delivery events, go-live pending COD | RemittanceVerified / StatementRevised COD, ClaimRecovered, WriteOffApproved |
| `REMIT` | `{providerCode}:{statementRef}` (statement key); `{providerCode}:CN-{number}` (credit note); `{providerCode}:CLAIM-{claimNumber}` (other recoveries) | 1210 | RemittanceVerified (net > 0), ClaimRecovered, go-live remittances in transit | BankLineMatched allocations, statement adjustments CLAIM_RECOVERY |
| `PROVIDER_AP` | statement key | 2100 | RemittanceVerified with net < 0, overflow of a REMIT credit | statement adjustments PROVIDER_AP_OFFSET, BankLineMatched (payment to the provider) |
| `OVERPAY` | statement key | 2100 | overflow of COD credits (unknown AWB, COD credited twice, lower net after BANKED) | BankLineMatched (refund to provider), R2 offsets |
| `FEEINV` | `{providerCode}:{yyyy-mm}` | 1410 | fee VAT of statements | R2b fee-invoice evidence |
| `XFER` | bank reference | 1150 | BankLineCategorized OWN_TRANSFER (one leg) | the other leg |

`OpenItemKeys.controlAccountOf(key)` gives the prefix's account (used for adjustment lines and keys given in payloads).
Values are taken verbatim: producers send normalized AWBs (commerce D11) and statement keys built with
`OpenItemKeys.statementKey`.

## 6. Tax codes (EG, `tax/eg-tax-codes.json`, installed by `TaxSetup.installCountryPack("EG")`)

| Code | Name (en) | Name (ar) | Rate (bp) | Kind | Effective from | Source |
|---|---|---|---|---|---|---|
| `EG-VAT-14` | VAT 14% | ضريبة القيمة المضافة 14% | 1400 | OUTPUT | 2017-07-01 | VAT Law 67/2016, art. 3 |
| `EG-VAT-10-PRO` | VAT 10% professional and consultancy services | ضريبة القيمة المضافة 10% - الخدمات المهنية والاستشارية | 1000 | OUTPUT | 2016-09-08 | VAT Law 67/2016, Table (professional services) |
| `EG-EXEMPT` | Exempt | معفى من الضريبة | 0 | EXEMPT | 2016-09-08 | VAT Law 67/2016, exempt list |
| `EG-RC-14` | Reverse charge 14% (imported services) | التكليف العكسي 14% - الخدمات المستوردة | 1400 | REVERSE_CHARGE | 2017-07-01 | VAT Law 67/2016, art. 6 |
| `EG-VAT-14-IN` | Input VAT 14% | ضريبة المدخلات 14% | 1400 | INPUT | 2017-07-01 | VAT Law 67/2016, art. 22 |
| `EG-VAT-14-PEND` | Input VAT 14% pending evidence | ضريبة مدخلات 14% بانتظار المستند | 1400 | INPUT_PENDING | 2017-07-01 | Mizan (courier fee VAT before the e-invoice) |

- Every row: `last_verified = 2026-11-01`, `verify_note = 'Seed value; verify per client'`. Tenant-wide; installed
  once per tenant and country pack, idempotent (`on conflict (tenant_id, code, effective_from) do nothing`).
- The four SPEC codes plus the two input codes the EG ruleset needs for courier-fee VAT (D17). Lookups pick the row of
  a code effective on the document date (`effective_from <= d and (effective_to is null or d <= effective_to)`).
- R1 uses tax codes as labels on VAT postings (`posting.tax_code`): `OUTPUT_VAT` lines carry the line's `taxCode`
  (EG-VAT-14), `INPUT_VAT_PENDING` lines carry `EG-VAT-14-PEND`. VAT returns, reverse charge and e-invoice evidence are
  R2b/R2c.

## 7. Database invariants (build phase, `V13__ledger_invariants.sql`; ADR-001, SPEC 5.2)

All three insert triggers are statement-level `AFTER INSERT ... REFERENCING NEW TABLE AS new_rows FOR EACH STATEMENT`,
plpgsql, SECURITY INVOKER, `set search_path = ledger, public, pg_temp`. They raise the custom SQLSTATEs with the
detail JSON that `SqlStateProblems` reads (`periodId`, `journalId`, `businessEventId`). Being statement-level they see
whole journals: the posting service writes each journal and its lines in one statement, and the clone copies all
journals, then all postings, in one statement each (D2).

### 7.1 `ledger.trg_posting_after_insert()` on `ledger.posting`
Checks, in this order (first failure raises):
1. **Immutable journals (MZ008).** A journal's lines all arrive in one statement:
   ```sql
   select n.journal_id into v
   from (select journal_id, count(*) as cnt from new_rows group by journal_id) n
   cross join lateral (select count(*) as total from ledger.posting p where p.journal_id = n.journal_id) t
   where t.total <> n.cnt limit 1;
   -- found: raise exception using errcode = 'MZ008', message = 'journal lines are immutable',
   --        detail = json_build_object('journalId', v.journal_id)::text;
   ```
2. **Balance (MZ002),** both rules of ADR-002:
   ```sql
   select journal_id into v from (
       select journal_id from new_rows group by journal_id having sum(functional_amount_minor) <> 0
       union all
       select journal_id from new_rows group by journal_id, txn_currency having sum(txn_amount_minor) <> 0) x
   limit 1;   -- detail {journalId}
   ```
3. **Period accepts the journal (MZ001).** Lock the periods first so a concurrent close either waits for this
   transaction or is seen by it (the closer takes `FOR UPDATE`, 10.2):
   ```sql
   perform 1 from ledger.fiscal_period where id in (select distinct period_id from new_rows) order by id for share;
   select fp.id into v
   from (select distinct journal_id, period_id from new_rows) n
   join ledger.fiscal_period fp on fp.id = n.period_id
   join ledger.journal j on j.id = n.journal_id
   where fp.status = 'CLOSED' or (fp.status = 'SOFT_CLOSED' and j.kind <> 'ADJUSTMENT')
   limit 1;   -- errcode MZ001, detail {periodId}
   ```
4. **Account rules** (`errcode = 'check_violation'`, `constraint =` the rule name; the service validates first, so
   these are backstops): `posting_account_header` (not `is_postable`), `posting_control_account_key` (control account
   without key), `posting_key_on_plain_account` (key on a non-control account), `posting_account_currency` (account
   `currency` set and different).
5. **Functional currency (ADR-002)** (`check_violation`, `posting_functional_currency`): a line in the entity's
   functional currency has `txn_amount_minor = functional_amount_minor` (join `public.legal_entity`). With the table
   CHECKs this leaves functional-only lines (transaction amount 0) to the FX kinds in a foreign currency, so they never
   disturb a currency's own balance.

### 7.2 `ledger.trg_journal_after_insert()` on `ledger.journal`
1. **Reversal of a reversal (MZ006):** `select n.reverses_journal_id from new_rows n join ledger.journal t on t.id =
   n.reverses_journal_id where t.kind = 'REVERSAL'` -> detail `{journalId}`. Reversing a journal twice already fails on
   `journal_reverses_journal_id_key` (mapped to MZ006 by the platform).
2. **Generations (MZ005):** generation n + 1 only when generation n exists and is reversed:
   ```sql
   select n.business_event_id into v from new_rows n
   where n.generation > 1 and not exists (
       select 1 from ledger.journal prev
       join ledger.journal rev on rev.reverses_journal_id = prev.id
       where prev.business_event_id = n.business_event_id and prev.generation = n.generation - 1)
   limit 1;   -- errcode MZ005, detail {businessEventId}
   ```
   A second journal of the same generation fails on `journal_event_generation_key` (needs the platform mapping to
   MZ005, section 18).
3. Nothing checks for journals without lines here (the clone inserts journals before postings): the service never
   writes one and the invariant report counts them (10.4).

### 7.3 `ledger.trg_journal_number_guard()` (row-level `BEFORE UPDATE OF number, number_year, number_seq, numbered_at`)
`if old.number is not null then raise exception using errcode = 'MZ008', detail = json_build_object('journalId',
old.id)::text; end if; return new;`. With the column grants, a journal changes exactly once: when it is numbered.

### 7.4 What is deliberately not a trigger
- Period status transitions (service with version compare-and-set and audit): the clone restores statuses with a plain
  update (D10).
- Event status transitions (`BusinessEventStatus.canMoveTo` in the worker, column grants).
- Open items: the CHECKs of 2.7 (`open_item_side_check` -> MZ003) are the database guard; the posting service splits or
  refuses crossings before they reach it (9.7).

## 8. State machines

Every transition writes an audit event (actions in section 16). "R1" marks what the build phase implements now;
the rest exists as code (enum `canMoveTo`) for R2.

### 8.1 Business event (`business_event.status`, `BusinessEventStatus`)
| From | To | Caused by | Guard | Effect |
|---|---|---|---|---|
| (none) | PENDING | `BusinessEvents.submit` (R1) | key new for the tenant; entity in scope | `enqueueOnce(ledger.post-events)`; the producer audits its own action |
| PENDING | POSTED | posting worker (R1) | composition is Post, ReverseEvent or NothingToPost and the write succeeded | `attempts + 1`, `posted_at`, `last_error = null`; audit `ledger.business_event_posted` |
| PENDING | FAILED | posting worker (R1) | Rejected, validation failure or a business database error | `attempts + 1`, `last_error = code: message`; audit `ledger.business_event_failed` |
| FAILED | PENDING | retry command (R2: `POST /api/business-events/{id}/retry`) | none | `enqueueOnce`; audit `ledger.business_event_retried` |
| POSTED | PENDING | repost batch (R2b) | the live journal is reversed in the same transaction | audit `ledger.business_event_repost` |

### 8.2 Fiscal period (`fiscal_period.status`, `PeriodStatus`)
| From | To | Caused by | Guard |
|---|---|---|---|
| OPEN | CLOSED | R1: the go-live posting closes the OPENING period (11.6); R2b: close | version CAS; R2b also: every journal numbered, close checks passed |
| OPEN | SOFT_CLOSED | R2b soft close | close checks |
| SOFT_CLOSED | CLOSED | R2b close | as above |
| CLOSED | REOPENED | R2b reopen | owner's approval; never the OPENING period |
| REOPENED | CLOSED | R2b re-close | as close; `period_balance` rewritten |

Acceptance: OPEN and REOPENED take every journal; SOFT_CLOSED takes ADJUSTMENT journals only; CLOSED takes none
(trigger 7.1). Event journals routed away from a closed period go to the next open one (9.5).

### 8.3 Journal
Inserted unnumbered -> numbered once (10.1; MZ008 afterwards). Live -> reversed once by a REVERSAL journal
(`reverses_journal_id` unique, MZ006); a REVERSAL journal is never reversed. Per business event, generation n + 1 only
after generation n is reversed (MZ005).

### 8.4 Open item
OPEN (balance != 0) -> CLOSED (balance = 0, `closed_on` = document date of the closing journal) -> OPEN again only by a
movement on its own side (a revision raising a COD, a reversed match). The side never changes; a movement past zero is
split to the line's overflow or refused (9.7, MZ003).

### 8.5 Go-live (`legal_entity.go_live_state` through `LegalEntities.setGoLiveState(id, expected, next)`, `GoLiveTransitions`)
| From | To | Caused by | Guard |
|---|---|---|---|
| NOT_STARTED | IMPORTED | `ledger.golive-file-published` (first OPENING_TB or OPENING_ITEMS statement) | entity has `cut_over_date` and `opening_period_end` |
| IMPORTED | IMPORTED | another go-live file published (new or replacing) | none (audit only) |
| IMPORTED | TIED_OUT | `POST /api/go-live/tie-outs` | every blocking check passes |
| TIED_OUT | IMPORTED | a go-live file published, or tie-outs re-run and failing | a pending GO_LIVE approval is cancelled |
| TIED_OUT | APPROVED | GO_LIVE approval approved (`golive:approve`; maker != approver is the platform's MZ004) | state still TIED_OUT and the files equal those frozen at submit |
| APPROVED | POSTED | the posting worker posts `GoLiveApproved` | opening journal posted and OPENING period closed in the same transaction |

`POST /api/go-live/submit` opens the approval and leaves the state TIED_OUT; a rejection leaves it TIED_OUT. Files
published after APPROVED are ignored (audit `ledger.golive_file_ignored`).

### 8.6 Posting ruleset (`RulesetState`)
R1: the installer inserts the EG system and OPENING rulesets directly ACTIVE (SYSTEM kind, read-only, audit
`postingrules.ruleset_installed`). R2b: DRAFT -> SIMULATED (simulation stored for the definition hash) -> PROPOSED ->
ACTIVE (approval; the previous ACTIVE version of the purpose becomes SUPERSEDED with `effective_to = new
effective_from - 1`), SIMULATED -> DRAFT (edit), PROPOSED -> REJECTED. Only DRAFT definitions change.

## 9. The posting pipeline

### 9.1 `BusinessEvents.submit` (implemented, `JdbcBusinessEvents`)
In the caller's transaction:
1. `TenantContext.require()`; the draft's entity must be in `EntityScope` (else 403 `entity_out_of_scope`).
2. The payload (record, map or `JsonNode`) becomes a JSON object through the `JsonMapper` (`null` = `{}`; anything
   else than an object: `IllegalArgumentException`).
3. `select 1 from pg_advisory_xact_lock_shared(hashtextextended('ledger.post-events:' || tenant, 0))`.
4. `insert into ledger.business_event (...) values (..., 'PENDING', 0, ..., :createdAt) on conflict (tenant_id,
   event_key) do nothing returning id`.
5. No row: the existing event is read (`id, entity_id, event_type` by key). Same entity and type: its id is returned
   (a retried producer is a no-op). Otherwise 409 `business_event_key_conflict` (member `eventKey`); an existing row
   that RLS hides (another entity outside the scope) is also a conflict.
6. `jobs.enqueueOnce("ledger.post-events", tenantId.toString(), Map.of())`; return the id.

Why the shared lock: `enqueueOnce` is suppressed while a `ledger.post-events` item is READY or RUNNING, and a RUNNING
drain cannot see events committed after its query. The drain takes the same lock exclusively as its first statement,
so it either waits until every open submission has committed (and then sees it) or it ran before the submission took
the lock (and the submission, after the drain committed DONE, enqueues a fresh item). `BusinessEventsIT` proves the lock
is held while a producer's transaction is open.

### 9.2 Job `ledger.post-events` (`PostEventsHandler`, payload `{}`)
Runs in one transaction with the DONE mark, tenant bound, `EntityScope.runWithAll`:
1. `select 1 from pg_advisory_xact_lock(hashtextextended('ledger.post-events:' || :tenant, 0))` (single runner per
   tenant; waits for open submissions).
2. Claim a batch (ADR-004/007):
   ```sql
   select id, entity_id, event_type, event_key, document_date, source_module, source_type, source_id, payload, attempts
   from ledger.business_event
   where tenant_id = :tenant and status = 'PENDING'
   order by created_at, id
   limit 200
   for update skip locked
   ```
3. For each entity of the batch (sorted by id): `pg_advisory_xact_lock_shared(hashtextextended('ledger.number-journals:'
   || entity, 0))`, the same protocol as 9.1 for the numbering job.
4. Fast path: compose and prepare every event (9.3-9.7, reads and row locks only), write all prepared journals in one
   statement (9.8) inside a savepoint. Slow path, when that statement fails with a business error: roll back to the
   savepoint and redo the batch event by event, each prepared afresh and written in its own savepoint (NESTED
   propagation), so one bad event fails alone.
5. Outcomes: `update ledger.business_event set status = 'POSTED', attempts = attempts + 1, last_error = null, posted_at =
   :now where id = any(:posted)`; FAILED rows with their errors from `unnest(:ids, :errors)`; one audit per event.
6. `enqueueOnce("ledger.number-journals", entityId.toString(), new NumberJournals(entityId))` per entity that got
   journals.
7. A full batch: `jobs.enqueue("ledger.post-events", {})` (plain enqueue: this item is RUNNING, `enqueueOnce` would be
   suppressed) so the next batch runs in a fresh transaction.

Errors: business errors fail the event (`DomainException` and `IllegalArgumentException` from composition and
validation; SQLSTATEs MZ001-MZ009, 23514 check, 23503 FK, 23505 unique from the write). Anything else (deadlock,
serialization, connection, bugs) fails the job, which the queue retries with backoff; the events stay PENDING.

### 9.3 Composition (postingrules `RulesetComposer implements JournalComposer`)
`EventToPost(id, entityId, functionalCurrency, eventType, eventKey, documentDate, sourceModule, sourceType, sourceId,
payload, generation)` with `generation = 1 + max(existing generation)` (1 for a first post).
1. Purpose OPENING for `GoLiveApproved`, else STANDARD.
2. Ruleset effective on the document date:
   ```sql
   select id, version_no, definition, definition_sha256 from posting.posting_ruleset
   where entity_id = :entity and purpose = :purpose and state in ('ACTIVE', 'SUPERSEDED')
     and effective_from <= :documentDate and (effective_to is null or :documentDate <= effective_to)
   order by effective_from desc limit 1
   ```
   None: `Rejected("no_ruleset")`. The parsed AST is cached by `(id, definition_sha256)`.
3. Rules of the event type whose `when` holds: none -> `Rejected("no_rule")`, more than one -> `Rejected("ambiguous_rule")`.
4. A `reverse` rule gives `ReverseEvent(targetEventKey, description)`; a `lines` rule evaluates its line templates
   (12.3). No non-zero line: `NothingToPost("all lines are zero")`. A missing or mistyped payload member:
   `Rejected("payload_invalid", "<path>: <problem>")`.

### 9.4 Resolution and validation (ledger `PostingService.prepare`)
- Accounts: `BySystemKey` (`select id ... where entity_id = :e and system_key = :k`, cached per batch), `ByCode`, `ById`
  (inside the entity). Unknown: `account_not_found`; header: `account_not_postable`; inactive: `account_inactive`
  (allowed for REVERSAL journals); account `currency` set and different: `account_currency`.
- Keys: a control account needs a key (`open_item_key_required`), a plain account takes none
  (`open_item_key_not_allowed`); `OpenItemKeys.isValid`; a known prefix must sit on its account
  (`OpenItemKeys.controlAccountOf`, `open_item_key_account`).
- Lines: zero NORMAL lines are dropped; at least two lines remain; FX kinds need a foreign currency.
- Balance (both rules) is checked in Java before writing (`unbalanced_draft`); the trigger is the backstop.

### 9.5 Period router (`PeriodRouter`)
Reads all periods of the entity (`select id, code, kind, status, start_date, end_date from ledger.fiscal_period where
entity_id = :e order by start_date`, a few rows) and decides in Java:
1. `GoLiveApproved`: the OPENING period, which must be OPEN (else FAILED `period_closed`); `late = false`.
2. Otherwise the REGULAR period containing the document date. Missing because the date is after the last period: the
   router inserts the missing months (`on conflict (entity_id, code) do nothing`, status OPEN, audit
   `ledger.period_created`) and uses the month of the date.
3. That period is OPEN or REOPENED: post there, `late = false`.
4. Else (SOFT_CLOSED, CLOSED, or the date is in or before the OPENING period): the first REGULAR period after it that
   is OPEN or REOPENED (created when none exists), `late = true`, `original_period_id` = the period of the date (the
   OPENING period for pre-cut-over dates; null before every period). The journal and postings keep their own
   `document_date`.
Pre-cut-over documents never land in the OPENING period: it holds the opening journal only (D9).

### 9.6 Currency conversion (`FxConverter`, ADR-002)
- Line currency null or equal to the functional currency: functional = transaction amount.
- Foreign currency with a rule-given functional amount (document rate): used as is (`fx_rate_id` null).
- Otherwise the latest rate: `select id, rate from ledger.fx_rate where tenant_id = :t and base_currency = :ccy and
  quote_currency = :functional and kind = 'SPOT' and rate_date <= :documentDate order by rate_date desc, created_at
  desc limit 1` (missing: FAILED `fx_rate_missing`); functional = HALF_UP(amount x rate x 10^(digits(functional) -
  digits(ccy))) with `Currencies.minorUnits` (KWD 3 digits works); `fx_rate_id` recorded.
- Residue: when the converted journal's functional sum r != 0, one FX_ROUNDING line (account `FX_ROUNDING`, currency =
  the journal's first foreign currency, amount 0, functional -r); |r| larger than the number of converted lines fails
  (`fx_residue`). Realized FX and trading-account legs (`CURRENCY_EXCHANGE_{CCY}`) come from the rules (R2a).

### 9.7 Open-item split (`OpenItemSplitter`, ADR-003)
1. Lock the items the batch touches, sorted (deadlock-free with other posters):
   ```sql
   select o.id, o.account_id, o.item_key, o.side, o.balance_minor, o.functional_balance_minor, o.original_minor
   from ledger.open_item o
   join unnest(:accountIds::uuid[], :keys::text[]) k(account_id, item_key)
     on o.account_id = k.account_id and o.item_key = k.item_key
   where o.entity_id = :entity
   order by o.account_id, o.item_key
   for update of o
   ```
2. Walk the lines in order with a running balance per key (absent = 0, no side). For a keyed line of amount a:
   - item absent or at zero: without overflow the line opens (or reopens) the item on the side of a; a reopen against
     the item's side is a crossing; with an overflow the whole line goes to the overflow (nothing to close);
   - item open on side s, a on side s: keep (the item grows);
   - a against s and |a| <= |balance|: keep (the item shrinks or closes);
   - a against s and |a| > |balance|: crossing. With an overflow: the part `-balance` stays on the key and the rest
     `a + balance` becomes a new line on the overflow account and key (same currency, kind, party, tax code, memo;
     functional amounts split pro rata, rest to the second part). Without one: FAILED `open_item_would_cross_zero`.
   Overflow lines run through the same walk (an overflow item may grow or open, never cross).
3. Per key: deltas of balance, functional balance and `original_minor` (movements on the item's resulting side),
   `posting_count`, side and `opened_on` (line `itemOpenedOn`, else the document date) for new items,
   `last_movement_on` = document date, `closed_on` = document date when the new balance is 0.

### 9.8 The posting statement (SPEC 5.2: one set-based statement, keys sorted)
One statement for a batch of journals (or one journal on the slow path), arrays bound from Java:
```sql
with j as (
    insert into ledger.journal (id, tenant_id, entity_id, period_id, document_date, late, original_period_id, kind,
                                source_module, source_type, source_id, business_event_id, generation,
                                reverses_journal_id, ruleset_id, ruleset_version, rule_id, description, posted_by,
                                created_at)
    select * from unnest(:jId::uuid[], :jTenant::uuid[], :jEntity::uuid[], :jPeriod::uuid[], :jDate::date[],
                         :jLate::boolean[], :jOriginal::uuid[], :jKind::text[], :jModule::text[], :jType::text[],
                         :jSource::uuid[], :jEvent::uuid[], :jGeneration::int[], :jReverses::uuid[], :jRuleset::uuid[],
                         :jRulesetVersion::int[], :jRule::text[], :jDescription::text[], :jPostedBy::uuid[],
                         :jCreatedAt::timestamptz[])
    returning id
), p as (
    insert into ledger.posting (id, tenant_id, entity_id, journal_id, line_no, account_id, txn_currency,
                                txn_amount_minor, functional_amount_minor, fx_rate_id, open_item_key, party_id,
                                line_kind, tax_code, memo, document_date, period_id, created_at)
    select * from unnest(:pId::uuid[], ... one array per column ...)
    returning id
), o as (
    insert into ledger.open_item (id, tenant_id, entity_id, account_id, item_key, side, currency, balance_minor,
                                  functional_balance_minor, original_minor, party_id, opened_on, last_movement_on,
                                  closed_on, posting_count, created_at)
    select * from unnest(:oId::uuid[], ... per-key deltas from 9.7 ...) as d
    order by d.account_id, d.item_key
    on conflict (entity_id, account_id, item_key) do update set
        balance_minor            = open_item.balance_minor + excluded.balance_minor,
        functional_balance_minor = open_item.functional_balance_minor + excluded.functional_balance_minor,
        original_minor           = open_item.original_minor + excluded.original_minor,
        party_id                 = coalesce(open_item.party_id, excluded.party_id),
        last_movement_on         = greatest(open_item.last_movement_on, excluded.last_movement_on),
        closed_on                = case when open_item.balance_minor + excluded.balance_minor = 0
                                        then excluded.last_movement_on end,
        posting_count            = open_item.posting_count + excluded.posting_count,
        version                  = open_item.version + 1
    returning id
)
select (select count(*) from j) as journals, (select count(*) from p) as postings, (select count(*) from o) as items
```
- Ids from `Ids.newId()`, `created_at` = one `AppClock.instant()`; the journal rows and their postings meet in the same
  statement, so the composite FK and the statement-level triggers see complete journals.
- The pre-aggregation of 9.7 gives one row per key (ON CONFLICT cannot touch a row twice in a statement).
- `posted_by`: null for the worker; the user for R2 commands.

### 9.9 Reversals and reposts
- A REVERSAL journal copies the target's lines with both amounts negated (accounts, keys, currencies, parties, kinds,
  tax codes unchanged), routed by its own document date (9.5), `reverses_journal_id` = target, description `Reversal
  of {number or id}: {reason}`. Keys are reversed without overflow: a reversal that would cross an item (the item moved
  on since) fails `reversal_would_cross_zero`.
- `BankMatchReversed` (rule `reverse`): target = the live journal of event `BankLineMatched:{matchGroupId}`; the reversal
  carries the BankMatchReversed event id, generation 1. Target event missing, not POSTED or without a live journal:
  FAILED `reversal_target_missing`. Events post in `created_at` order, so the matched event goes first.
- Repost (R2b, ADR-004): one transaction per (ruleset version, entity, period) idempotency key: the reversal of
  generation n (`business_event_id` null, source `postingrules / repost / {eventId}`), event POSTED -> PENDING, then the
  worker posts generation n + 1 (trigger MZ005 guards the order).

## 10. Numbering, close, balances, invariant report

### 10.1 Job `ledger.number-journals` (`NumberJournalsHandler`, payload `NumberJournals(entityId)`, ADR-011)
1. `select 1 from pg_advisory_xact_lock(hashtextextended('ledger.number-journals:' || :entity, 0))` (exclusive: one
   runner per entity; waits for posting transactions, which hold it shared, 9.2 step 3, so every journal it can see is
   committed and nothing older is still in flight).
2. `select ledger.fn_number_journals(:entity, :numberedAt)` (V13, SECURITY INVOKER, the only writer of the number
   columns):
   ```sql
   with todo as (
       select j.id, fp.fiscal_year as yr,
              row_number() over (partition by fp.fiscal_year order by j.created_at, j.id) as rn
       from ledger.journal j join ledger.fiscal_period fp on fp.id = j.period_id
       where j.entity_id = p_entity and j.number is null
   ), high as (
       select y.yr, coalesce((select max(j.number_seq) from ledger.journal j
                              where j.entity_id = p_entity and j.number_year = y.yr), 0) as seq
       from (select distinct yr from todo) y
   )
   update ledger.journal j
   set number      = le.code || '-' || t.yr || '-' || lpad((h.seq + t.rn)::text, greatest(6, length((h.seq + t.rn)::text)), '0'),
       number_year = t.yr, number_seq = h.seq + t.rn, numbered_at = p_numbered_at
   from todo t join high h on h.yr = t.yr cross join public.legal_entity le
   where j.id = t.id and le.id = p_entity;
   get diagnostics n = row_count; return n;
   ```
3. Audit `ledger.journals_numbered` `{entityId, count, firstNumber, lastNumber}` when count > 0.
The year is the fiscal year of the posting period (the opening journal: 2026). Gapless because a single runner
numbers committed journals from `max + 1` and numbers never change (7.3).

### 10.2 Closing a period (`PeriodCloser`; R1 only the OPENING period, inside the go-live posting)
```sql
select id, status, version from ledger.fiscal_period where id = :period for update;   -- PeriodStatus.canMoveTo(CLOSED)
delete from ledger.period_balance where period_id = :period;                         -- a re-close (R2b) recomputes
insert into ledger.period_balance (id, tenant_id, entity_id, period_id, account_id, txn_currency, txn_debit_minor,
                                   txn_credit_minor, debit_minor, credit_minor, posting_count, computed_at)
select md5(p.period_id::text || ':' || p.account_id::text || ':' || p.txn_currency)::uuid,
       p.tenant_id, p.entity_id, p.period_id, p.account_id, p.txn_currency,
       sum(greatest(p.txn_amount_minor, 0)), sum(greatest(-p.txn_amount_minor, 0)),
       sum(greatest(p.functional_amount_minor, 0)), sum(greatest(-p.functional_amount_minor, 0)), count(*), :computedAt
from ledger.posting p where p.period_id = :period
group by p.tenant_id, p.entity_id, p.period_id, p.account_id, p.txn_currency;
update ledger.fiscal_period
set status = 'CLOSED', closed_at = :now, closed_by = :userOrNull, close_count = close_count + 1, version = version + 1
where id = :period and version = :version;                                            -- 0 rows: 409 period_changed
```
The `FOR UPDATE` serializes with posting triggers (7.1 step 3): postings committed before the close are in the frozen
balance, later ones fail MZ001 or are routed elsewhere. R2b adds: every journal numbered, close checks. The go-live
close skips the numbering guard (its journal is inserted in the same transaction, D14).

### 10.3 Balances and reports
- Trial balance as of d: `ledger.fn_account_balances(entity, d)` (section 3) joined to `ledger.account` for names and
  types. Line `debit = max(balance, 0)`, `credit = max(-balance, 0)` (net presentation); totals; `balanced = totals
  equal`.
- GL detail of an account from f to t: opening = `fn_account_balances(entity, f - 1)` for the account; lines =
  `v_posting` joined to `v_journal` with `document_date between f and t`, ordered `(document_date, journal created_at,
  journal_id, line_no)`; running balance = opening + cumulative functional amount (window sum), carried in the cursor.
- Open-item aging: `platform_business_days_between(entity calendar, opened_on, :today)`.

### 10.4 Invariant report (`V14__ledger_invariant_report.sql`, `ledger.fn_invariant_report()`)
`returns table(tenant_id uuid, check_id text, description text, violations bigint)`, plpgsql, STABLE, SECURITY INVOKER:
one row per (visible tenant, check); RLS limits the app to its tenant, the owner (restore drill) sees every tenant.
`violations` is null when a check's source view does not exist yet (`to_regclass`), evaluated with `return query
execute` so the function compiles before commerce and reporting exist.

| `check_id` | Violations counted |
|---|---|
| `journals_balanced_functional` | journals with fewer than 2 postings or a non-zero functional sum |
| `journals_balanced_per_currency` | journals with a non-zero transaction sum in some currency |
| `open_items_match_postings` | full outer join of `open_item` with postings grouped by `(entity, account, key)`: different balance, functional balance or count, or one side missing |
| `open_items_not_crossed` | items with balance or original against their side, or `abs(balance) > abs(original)` |
| `no_posting_after_close` | postings in a CLOSED period with `created_at > closed_at` |
| `one_live_journal_per_event` | events with more than one unreversed journal, or a generation n + 1 whose n is missing or unreversed |
| `reversals_mirror_live_journals` | REVERSAL journals whose target is a reversal, or whose lines are not the target's lines negated (`except all` both ways) |
| `numbering_gapless` | per (entity, year): `max(seq) - count(*)` plus 1 when `min(seq) <> 1` |
| `cash_at_courier_keys_known` | open CASH_AT_COURIER items whose AWB is neither in `commerce.v_shipment.awb_normalized` (same entity) nor a posting of the OPENING period |
| `waterfall_bands_sum` | rows of `reporting.v_waterfall_check` with `difference_minor <> 0` |

`GET /api/invariants` maps the rows of the current tenant to `InvariantCheckDto(check, description, violations)`;
`scripts/restore-drill.sh` and `SeedStoryIT` call the function as the owner.

## 11. Go-live (PRODUCT 4.5, ADR-005)

No go-live table: the state is `legal_entity.go_live_state` (platform), the files are intake statements, the tie-outs
are computed on demand, the submission is a GO_LIVE approval request whose payload freezes the lines (D12).

### 11.1 What the ledger reads from intake (canonical go-live payloads, requested from lane B)
- Files: `intake.v_statement` with `kind in ('OPENING_TB', 'OPENING_ITEMS')` of the entity, the latest revision per
  `statement_key`, state not SUPERSEDED.
- OPENING_TB lines (`line_type = 'TB'`): `payload.accountCode`, `payload.accountName`, `amount_minor` = debit - credit
  (signed), `currency`.
- OPENING_ITEMS lines: `payload.accountCode` and `line_type`:
  - `PENDING_COD`: `awb`, `awb_normalized`, `payload.providerCode`, `payload.orderNumber`, `txn_date` = delivered on,
    `amount_minor` = COD (> 0);
  - `REMITTANCE_IN_TRANSIT`: `payload.providerCode`, `reference` = statement ref, `payload.periodStart/periodEnd`,
    `txn_date` = statement date, `amount_minor` = net (> 0);
  - `PROVIDER_PAYABLE`: as the previous one, `amount_minor` < 0;
  - `BANK_BALANCE`: `payload.moneyAccountCode`, `payload.bankName`, `txn_date` = balance date, `amount_minor` = balance.
  A line may carry `payload.openItemKey`, used verbatim.
- Keys: `SHIPMENT:{awb_normalized}`, `REMIT:{providerCode}:{statementRef}`, `PROVIDER_AP:{providerCode}:{statementRef}`;
  party = `Parties.findByCode(providerCode)`; `openedOn` = `txn_date` (aging continues from the real date).

### 11.2 Job `ledger.golive-file-published` (`GoLiveFilePublishedHandler`, payload `intake.StatementPublished`)
1. Kinds other than OPENING_TB/OPENING_ITEMS: ignored (logged).
2. `LegalEntities.find(entityId)`. APPROVED or POSTED: audit `ledger.golive_file_ignored` `{statementId}`, done.
3. NOT_STARTED -> IMPORTED; TIED_OUT -> IMPORTED and `Approvals.cancel` of a pending GO_LIVE request ("go-live file
   replaced"); IMPORTED stays (`setGoLiveState` compare-and-set; a 409 `golive_state_changed` re-reads and retries once).
4. Audit `ledger.golive_file_received` `{statementId, kind, revision, supersedesStatementId}`. Re-running the job for
   the same statement changes nothing but the audit.

### 11.3 Tie-outs (`TieOuts.run(entity)`, reads only; `TieOutCheckDto` per check)
| Kind | Blocking | Per | Passes when |
|---|---|---|---|
| `TRIAL_BALANCE_BALANCED` | yes | file | an OPENING_TB file exists and its lines sum to 0 per currency |
| `ACCOUNT_IN_CHART` | yes | account code | the code exists, is postable and active; item lines name a control account (PENDING_COD, REMITTANCE_IN_TRANSIT, PROVIDER_PAYABLE) or a money account's ledger account (BANK_BALANCE) |
| `CONTROL_ACCOUNT_ITEMS` | yes | control account in the TB or the items | sum of its items = its TB line (absent = 0); expected = TB, actual = items |
| `MONEY_ACCOUNT_BALANCE` | yes / no | money account (`banking.v_money_account`) whose ledger account is in the TB | TB line = its BANK_BALANCE item (blocking) and = the opening balance of its first BANK statement with `period_start >= cut_over_date` (blocking when that statement exists; otherwise a non-blocking "pending" row, re-checked by banking as STATEMENT_GAP when it arrives) |
| `ITEM_KEYS_VALID` | yes | file | every item builds a valid key, no (account, key) twice, signs match the account side |
| `SHIPMENT_KNOWN` | no | file | every PENDING_COD AWB is a shipment of the entity (`commerce.v_shipment`, reference-only orders); unknown AWBs listed (first 20) |

`passed` = every blocking check passed. Sources: `intake.v_statement(_line)`, `ledger.v_account`,
`banking.v_money_account`, `banking.v_bank_line` (statement of a money account), `commerce.v_shipment`; a source view
missing (before integration) makes its checks non-blocking with message `source not available`.

`POST /api/go-live/tie-outs`: state IMPORTED or TIED_OUT (else 409 `golive_state`, member `currentState`); run; passed
and IMPORTED -> TIED_OUT; failed and TIED_OUT -> IMPORTED (pending approval cancelled); audit
`ledger.golive_tieouts_run` `{passed, failedChecks, state}`; returns `TieOutRunDto(state, report)`.

### 11.4 Submit (`POST /api/go-live/submit`, body `GoLiveSubmitRequest(note)`)
1. State TIED_OUT (else 409 `golive_state`); no pending GO_LIVE request (else 409 `approval_pending`).
2. Tie-outs again; failing: 409 `tie_outs_failed` and the state goes back to IMPORTED.
3. Freeze the lines: per TB account, a control account gives one line per item (`openItemKey`, `partyId`, signed
   amount, `reference`, `openedOn`), any other account one line with its TB amount; zero lines dropped; the lines sum to
   zero (else 409 `tie_outs_failed`).
4. `Approvals.open(new OpenApproval(entityId, "GO_LIVE", entityId, currentUser, Money(total debits, functional),
   "Opening balances of {code} at cut-over {date}: {n} lines", payload))`, payload `{cutOverDate, openingPeriodEnd,
   note, files: [{statementId, kind, revision}], totals: {debitMinor, creditMinor, itemCount}, lines}`.
5. Audit `ledger.golive_submitted` `{approvalRequestId, lineCount, debitMinor}`; returns `GoLiveSubmissionDto(id,
   "PENDING", TIED_OUT)` (or APPROVED when a policy auto-approves inside `open`).

### 11.5 Approval (`GoLiveApprovalHandler implements ApprovalSubjectHandler`, subject `GO_LIVE`, `golive:approve`)
- `beforeDecision`: state TIED_OUT and the latest go-live statements equal `payload.files` (else 409
  `golive_files_changed`).
- `onApproved`: `setGoLiveState(entity, TIED_OUT, APPROVED)`; `BusinessEvents.submit(new BusinessEventDraft(entity,
  "GoLiveApproved", "GoLiveApproved:{entityId}", openingPeriodEnd, "ledger", "legal_entity", entity, new
  GoLiveApproved(entity, cutOverDate, lines)))`; audit `ledger.golive_approved`.
- `onRejected`: audit `ledger.golive_rejected` `{reason}`; the state stays TIED_OUT (fix and resubmit).

### 11.6 Posting the opening journal (posting worker, `GoLiveApproved`)
OPENING ruleset (12.5) -> one journal in the OPENING period, lines by chart code with keys, parties and `itemOpenedOn`,
plus the offset to `OPENING_BALANCE_CLEARING` (zero, and dropped, when the TB already carries 3900 as in the story).
In the same savepoint: close the OPENING period (10.2, `closed_by` null = system), `setGoLiveState(APPROVED, POSTED)`,
audit `ledger.opening_posted` `{journalId, lineCount}`. Result in the story: one SHIPMENT item per pre-go-live Swift
parcel (dated on delivery), `REMIT:SWIFT:SWF-2026-09`, the PCB and DTB balances; the October Swift statement (tour step
5) then clears the SHIPMENT items with zero UNKNOWN_SHIPMENT.

`GET /api/go-live` returns `GoLiveDto`: entity code, state, cut-over, the OPENING period, the latest files, totals, the
tie-outs computed now (`ranAt` = now), the pending or last decided GO_LIVE request, and the opening journal id once
POSTED.

## 12. Posting rules (`app.mizan.postingrules`, ADR-004)

### 12.1 Ruleset JSON (format 1)
```text
{ "format": 1, "code": "EG-SYSTEM", "countryPack": "EG", "purpose": "STANDARD", "rules": [Rule, ...] }
Rule         { "id": "order-delivered", "event": "OrderDelivered", "when": Condition?, "description": Template,
               "lines": [LineTemplate, ...] }
           | { "id": ..., "event": "BankMatchReversed", "reverse": { "eventKey": Template, "description": Template } }
LineTemplate { "forEach": "lines" | "lines[].fees"?, "when": Condition?, "account": AccountExpr, "amount": AmountExpr,
               "functionalAmount": AmountExpr?, "currency": ValueExpr?, "key": KeyExpr?,
               "overflow": { "account": AccountExpr, "key": KeyExpr }?, "party": ValueExpr?, "itemOpenedOn": ValueExpr?,
               "taxCode": ValueExpr?, "memo": Template?, "kind": "NORMAL" | "REVALUATION" | "REALIZED_FX" | "FX_ROUNDING",
               "aggregate": boolean? }
AccountExpr  { "systemKey": "SALES" } | { "systemKey": "COURIER_FEES_{feeType}" } | { "code": "{accountCode}" }
           | { "id": "{ledgerAccountId}" } | { "keyOf": KeyExpr } | { "systemKeyPath": "accountKey" }
AmountExpr   { "path": "codFinalMinor" } | { "const": 0 } | { "neg": AmountExpr } | { "add": [AmountExpr, ...] }
           | { "sum": { "over": "lines", "of": AmountExpr } } | { "max0": AmountExpr } | { "min0": AmountExpr }
KeyExpr      "SHIPMENT:{awb}" (Template) | { "path": "openItemKey" } (null = no key)
ValueExpr    { "path": "providerPartyId" } | { "const": "EG-VAT-14-PEND" } | Template
Condition    { "gt" | "lt" | "ge" | "le": [AmountExpr, AmountExpr] } | { "eq" | "ne": [ValueExpr, ValueExpr] }
           | { "exists": "path" } | { "in": [ValueExpr, [const, ...]] } | { "and" | "or": [Condition, ...] }
           | { "not": Condition }
Template     text with {path} placeholders, optional date format {statementDate|yyyy-MM}
```
Paths are dot-separated names resolved against the current `forEach` element, then its parents, then the payload;
`$.name` forces the payload root, `^.name` the parent element. `aggregate` merges lines with equal (account, key,
currency, party, kind, tax code) by summing them (one SALES line per tax code instead of one per order line).
`currency` defaults to the payload's `currency` member, else the functional currency.

### 12.2 AST (`postingrules.internal.ast`, sealed interfaces and records)
`RulesetDef(format, code, countryPack, purpose, rules)`; `sealed interface Rule permits LineRule, ReverseRule`;
`LineTemplate(forEach, when, account, amount, functionalAmount, currency, key, overflow, party, itemOpenedOn, taxCode,
memo, kind, aggregate)`; `sealed interface AmountExpr permits PathAmount, ConstAmount, Neg, Add, Sum, Max0, Min0`;
`sealed interface AccountExpr permits SystemKey, SystemKeyTemplate, Code, Id, KeyOf, SystemKeyPath`;
`sealed interface KeyExpr permits KeyTemplate, KeyPath, NoKey`; `sealed interface ValueExpr permits PathValue,
ConstValue, TemplateValue`; `sealed interface Condition permits Compare, Equals, Exists, In, And, Or, Not, Always`;
`Template(parts)` with `sealed interface Part permits Literal, Placeholder(path, format)`; `Path(anchor, names)`.
- `RulesetParser` is strict: unknown members, wrong types, unknown line kinds, `forEach` on a non-array, an invalid key
  prefix and a system key missing from the chart are errors `(ruleId, JSON pointer, message)`. Installation and (R2b)
  activation refuse a ruleset with errors.
- `Evaluator` walks the AST with pattern-matching switches; amounts are `long` with `Math.addExact` (overflow:
  `Rejected("amount_overflow")`); JSON numbers must be integral; strings for dates and UUIDs are parsed strictly.
- `definition_sha256` = SHA-256 of the canonical JSON (sorted members, no whitespace).

### 12.3 Evaluation
For a `LineRule`: description from its template; for every line template, every element of `forEach` (or once) whose
`when` holds gives a `LineDraft` (account, currency, amount, functional amount, key, overflow, item date, party, kind,
tax code, memo); zero NORMAL lines are dropped; `aggregate` templates are merged; the draft lines keep template order.
The AccountExpr `{"id": ...}` gives `ById`, `{"code": ...}` `ByCode`, the others `BySystemKey`; `keyOf` maps a key to
its control account (`OpenItemKeys.controlAccountOf`).

### 12.4 The EG system ruleset (`postingrules/eg-system.json`, code `EG-SYSTEM`, effective 2016-01-01)
Amounts are signed (+ debit). `S:` = system key; keys in brackets; (agg) = aggregated; party = `providerPartyId`
on courier keys.

| Rule (event) | Lines |
|---|---|
| `order-delivered` (OrderDelivered), `partial-delivery` (PartialDelivery) | S:CASH_AT_COURIER `codFinalMinor` [`SHIPMENT:{awb}`]; S:CUSTOMER_DEPOSITS `depositAppliedMinor`; S:SALES `-netMinor` per line (agg, tax code); S:SHIPPING_INCOME `-shippingNetMinor`; S:OUTPUT_VAT `-vatMinor` per line (agg by `taxCode`) and `-shippingVatMinor` (`shippingTaxCode`); S:COGS `+costMinor` per line (agg) / S:INVENTORY `-costMinor` (agg); a null `costMinor` gives no cost lines (D16) |
| `refusal-fee` (RefusalFeeCollected) | S:CASH_AT_COURIER `feeGrossMinor` [`SHIPMENT:{awb}`]; S:REFUSAL_FEE_INCOME `-feeNetMinor`; S:OUTPUT_VAT `-feeVatMinor` (`taxCode`) |
| `exchange-delivered` (ExchangeDelivered) | S:CASH_AT_COURIER `codNetMinor` [`SHIPMENT:{awb}`]; returned lines: S:SALES_RETURNS `+netMinor`, S:OUTPUT_VAT `+vatMinor`, S:INVENTORY `+costMinor`, S:COGS `-costMinor`; new lines: S:SALES `-netMinor`, S:OUTPUT_VAT `-vatMinor`, S:COGS `+costMinor`, S:INVENTORY `-costMinor` (all agg) |
| `return-pickup-refund` (ReturnPickupRefundPaidByCourier) | S:SALES_RETURNS `+netMinor`, S:OUTPUT_VAT `+vatMinor`, S:INVENTORY `+costMinor` (agg); S:COGS `-costMinor` (agg); S:CASH_AT_COURIER `-refundGrossMinor` [`SHIPMENT:{awb}`] (opens a credit-side item) |
| `cash-collected` (CashCollected) | S:CASH_AT_COURIER `amountMinor` [`SHIPMENT:{awb}`]; S:CUSTOMER_DEPOSITS `-amountMinor` |
| `remittance-verified` (RemittanceVerified) | when `netMinor > 0`: S:REMITTANCE_IN_TRANSIT `netMinor` [`REMIT:{statementKey}`]; when `netMinor < 0`: S:PROVIDER_PAYABLE `netMinor` [`PROVIDER_AP:{statementKey}`]; per fee `lines[].fees`: S:`COURIER_FEES_{feeType}` `+netMinor` (agg); S:INPUT_VAT_PENDING `sum(lines[].fees[].vatMinor)` [`FEEINV:{providerCode}:{statementDate\|yyyy-MM}`] tax code `EG-VAT-14-PEND`; per line: S:CASH_AT_COURIER `-codMinor` [`SHIPMENT:{awb}`] overflow S:PROVIDER_PAYABLE [`OVERPAY:{statementKey}`]; per adjustment: `keyOf(openItemKey)` `-amountMinor` [`openItemKey`], S:SUSPENSE when it has no key |
| `statement-revised` (StatementRevised) | the same lines from the signed deltas (the fee VAT on [`FEEINV:{providerCode}:{feeInvoiceDate\|yyyy-MM}`], the month of the first issue of the statement chain, fix M5); the net: `netDeltaMinor` on S:REMITTANCE_IN_TRANSIT [`REMIT:{statementKey}`] with overflow S:PROVIDER_PAYABLE [`PROVIDER_AP:{statementKey}`], except `banked` and `netDeltaMinor < 0`: S:PROVIDER_PAYABLE `netDeltaMinor` [`OVERPAY:{statementKey}`] |
| `bank-line-matched` (BankLineMatched) | `{"id": "{ledgerAccountId}"}` `amountMinor`; per allocation `{"systemKeyPath": "accountKey"}` `-amountMinor` [`openItemKey`]; `{"systemKeyPath": "differenceAccountKey"}` `-differenceMinor` (`differenceMinor = amountMinor - sum(allocations)`) |
| `bank-match-reversed` (BankMatchReversed) | `reverse` `BankLineMatched:{matchGroupId}` |
| `bank-line-categorized` (BankLineCategorized) | bank `{"id": "{ledgerAccountId}"}` `amountMinor`; counter `-amountMinor` on S:BANK_CHARGES (`category = BANK_CHARGES`), S:TRANSFERS_IN_TRANSIT [`XFER:{reference}`] (`OWN_TRANSFER`) or S:SOR_CLEARING (`SYSTEM_OF_RECORD`) |
| `claim-recovered` (ClaimRecovered) | S:REMITTANCE_IN_TRANSIT `sum(amountMinor + vatMinor)` [`receivableKey`]; COD allocations: S:CASH_AT_COURIER `-amountMinor` [`SHIPMENT:{awb}`]; FEE allocations: S:`COURIER_FEES_{feeType}` `-amountMinor` (agg), S:INPUT_VAT_PENDING `-vatMinor` [`FEEINV:{providerCode}:{feeDate\|yyyy-MM}`] (the month of the fee invoice the allocation corrects, fix M5) |
| `write-off` (WriteOffApproved) | `component = COD`: S:COD_LOSSES `amountMinor` / S:CASH_AT_COURIER `-amountMinor` [`SHIPMENT:{awb}`] overflow S:SUSPENSE (fix M2: never fails on an item the courier closed meanwhile); `component = FEE` with a `receivableKey`: S:COD_LOSSES / `keyOf(receivableKey)`; FEE without one: nothing to post (D16) |

`receivableKey` of ClaimRecovered: `REMIT:{providerCode}:CN-{documentNumber}` for credit notes, else
`REMIT:{providerCode}:CLAIM-{claimNumber}` (`OpenItemKeys.creditNote`, `OpenItemKeys.claimRecovery`); a statement
adjustment of kind CLAIM_RECOVERY carries that key as `openItemKey` and clears it.

### 12.5 The OPENING ruleset (`postingrules/opening.json`, code `OPENING`, purpose OPENING)
One rule `opening` (GoLiveApproved): `forEach lines`: account `{"code": "{accountCode}"}`, amount `amountMinor`, key
`{"path": "openItemKey"}`, party `{"path": "partyId"}`, `itemOpenedOn` `{"path": "openedOn"}`, memo `{reference}`;
offset S:OPENING_BALANCE_CLEARING `neg(sum(lines.amountMinor))`.

### 12.6 R1 scope
Seeded rulesets are ACTIVE, SYSTEM and read-only (no endpoint changes them). The editor, simulation, trial-balance
diff, approval and repost are R2b; the state machine, parser and evaluator are built now because the worker needs them.

## 13. Endpoints (entity = `EntityContext.requireEntityId()`; RLS applies; errors are problem+json)

| Endpoint | Permission | Query / body | Source and order | Response |
|---|---|---|---|---|
| `GET /api/accounts` | `ledger:read` | `q, type, postableOnly, includeInactive, page, size (<= 1000, default 500)` | `ledger.v_account` of the entity; `q` = code prefix or name contains (both languages); order `code` | `PageResponse<LedgerAccountDto>` |
| `GET /api/periods` | `ledger:read` | `status, page, size` | `ledger.v_fiscal_period`; order `start_date desc` | `PageResponse<FiscalPeriodDto>` |
| `GET /api/journals` | `ledger:read` | `periodId, from, to, kind, sourceModule, businessEventId, late, q, cursor, limit (<= 200)` | `ledger.v_journal` + line count and total debit from `v_posting`; `q` = number or description contains; order `created_at desc, id desc` | `CursorPage<JournalSummaryDto>` |
| `GET /api/journals/{id}` | `ledger:read` | | journal, period codes, event key, ruleset code, lines with account names (`line_no`) | `JournalDto`; 404 `journal_not_found` |
| `GET /api/open-items` | `ledger:read` | `accountId, accountKey, keyPrefix, partyId, state (OPEN/CLOSED/ALL), openedBefore, q, cursor, limit` | `ledger.v_open_item`; `ageBusinessDays` from the entity calendar; order `opened_on, id` | `CursorPage<LedgerOpenItemDto>` |
| `GET /api/business-events` | `ledger:read` | `status, eventType, sourceModule, sourceId, q, cursor, limit` | `ledger.v_business_event`; order `created_at desc, id desc` | `CursorPage<BusinessEventDto>` |
| `GET /api/ledger/trial-balance` | `ledger:read` | `asOf (default today), includeZero` | `fn_account_balances` (10.3) | `TrialBalanceDto` |
| `GET /api/ledger/gl-detail` | `ledger:read` | `accountId or accountCode (one required), from, to, openItemKey, cursor, limit (<= 500)` | 10.3 | `CursorPage<GlDetailLineDto>`; 400 `account_required`, 404 `account_not_found` |
| `GET /api/go-live` | `ledger:read` | | 11 | `GoLiveDto` |
| `POST /api/go-live/tie-outs` | `golive:prepare` | | 11.3 | `TieOutRunDto`; 409 `golive_state` |
| `POST /api/go-live/submit` | `golive:prepare` | `GoLiveSubmitRequest(note <= 500)` | 11.4 | `GoLiveSubmissionDto`; 409 `golive_state`, `approval_pending`, `tie_outs_failed` |
| `GET /api/invariants` | `ledger:read` | | `fn_invariant_report()` rows of the tenant | `List<InvariantCheckDto>` |
| `GET /api/posting-rulesets` | `rules:read` | `state, purpose, page, size` | `posting.v_posting_ruleset` of the entity; order `purpose, code, version_no desc` | `PageResponse<PostingRulesetSummaryDto>` |
| `GET /api/posting-rulesets/{id}` | `rules:read` | | the ruleset, its definition and one `PostingRuleSummaryDto` per rule (event type, description, line count, account system keys) | `PostingRulesetDto`; 404 `ruleset_not_found` |
| `GET /api/tax-codes` | `ledger:read` (no tax permission in R1, D17) | `countryPack (default the entity's), kind, on, page, size (<= 500)` | `tax.v_tax_code`; `on` = effective on that date; order `code, effective_from` | `PageResponse<TaxCodeDto>` |

Cursors are opaque `base64url("{created_at or opened_on}|{id}")` (GL detail adds the running balance); a cursor that
does not decode is 400 `invalid_cursor`. Lists never leak other entities (RLS and the entity filter). No endpoint of
the lane takes `If-Match` or `Idempotency-Key` (SPEC marks none); the go-live commands are guarded by the state machine.

## 14. Seed and installers (build phase)
- `LedgerSetup.installEntity(entityId)` (`JdbcLedgerSetup`): chart from `ledger/chart-<pack>.json` (insert
  `on conflict (entity_id, code) do nothing`), the OPENING period (month ending at `opening_period_end`), REGULAR
  months from the cut-over month through the month of `AppClock.today()`; audit `ledger.entity_installed`. Idempotent.
- `TaxSetup.installCountryPack(pack)`: `tax/<pack lower>-tax-codes.json` for the tenant, idempotent.
- `PostingRulesets.installSystemRulesets(entityId)`: `postingrules/eg-system.json` and `opening.json`, parsed and
  validated against the entity's chart, inserted ACTIVE (`effective_from` 2016-01-01), idempotent by `(entity, code,
  version_no)`.
- The seed builder (lane P / integration) calls them after creating EG01 and before any producer runs; the rest of the
  ledger seed comes from the real services: producers submit events, the worker posts them (jobs run inline in the
  builder), the go-live files go through intake and stop at IMPORTED (SPEC 6.2).
- R1 seed expectations checked by `SeedStoryIT`: zero PENDING/FAILED events, invariants all zero, every journal numbered,
  periods `OPENING` OPEN, `2026-11` and `2026-12` OPEN, go-live IMPORTED.

## 14a. Seed hooks
- API: `app.mizan.ledger.LedgerSeedHooks` (bean `ledger.internal.LedgerSeedHooksImpl`). Runs in the caller's
  transaction with the tenant bound (`TenantContext` / `EntityScope.runWithAll`, as the seed builder and tests do).
- `int postPendingNow()`: drains the PENDING business events of the tenant with the posting worker's own code
  (`PostEventsHandler.drain`, batches of 200, `created_at` order) until a batch is not full, then numbers every entity
  that has unnumbered journals. Returns the events processed (POSTED + FAILED). Idempotent: a second call returns 0.
- `int numberJournalsNow(UUID entityId)`: the numbering job for one entity now; returns how many journals it numbered.
- Order for the seed builder: `LedgerSetup.installEntity`, `TaxSetup.installCountryPack`,
  `PostingRulesets.installSystemRulesets`, then the producers, then `postPendingNow()`.
- Tested by `LedgerSeedHooksIT` (230 events: two batches, all numbered, second call 0).

## 15. Edge cases
1. **Producer retry**: same key and type returns the stored id (first payload wins); same key with another type or
   entity: 409 `business_event_key_conflict`. A producer whose transaction rolls back leaves no event and no job.
2. **Event dated in a closed period**: routed to the next OPEN/REOPENED period, `late = true`, `original_period_id` set
   (the late-postings report of R2b reads them).
3. **Event dated before cut-over** (commerce never submits for reference-only shipments, but a correction could): the
   first REGULAR period, late, original = OPENING. Never into the OPENING period.
4. **Event dated after the last period**: the router creates the missing months (OPEN, audited).
5. **A courier statement processed before the go-live posts**: settlement finds no item for pre-go-live AWBs
   (UNKNOWN_SHIPMENT) and their COD overflows to `OVERPAY:`; the later opening journal opens the SHIPMENT items again.
   The tour order (go-live at step 2, the October statement at step 5) avoids it; the go-live screen tells the user to
   post the opening balances before uploading pre-cut-over statements.
6. **COD credited twice / unknown AWB / revision raising a cleared COD**: the excess goes to `OVERPAY:{statementKey}` on
   2100 (overflow, 9.7); cash at courier never goes negative for a delivered parcel.
7. **Return pickup refund**: ReturnPickupRefundPaidByCourier opens a credit-side SHIPMENT item; the statement's negative
   COD debits it back to zero.
8. **Revision lowering a cleared COD**: the debit delta reopens the SHIPMENT item on its own side (the courier owes
   again).
9. **Negative statement net**: `PROVIDER_AP:{statementKey}` on 2100; a later statement's PROVIDER_AP_OFFSET adjustment
   or a bank payment clears it.
10. **NothingToPost** (an event whose lines are all zero, a FEE write-off without receivable): POSTED without a journal,
    `v_business_event.journal_id` null, audit reason.
11. **Missing chart key / unknown fee type / missing FX rate / inactive account**: FAILED with the code; nothing is
    partially written (savepoint). FAILED events stay visible in `GET /api/business-events`; R1 has no retry endpoint
    (D18), so seed and tour data must post cleanly (`SeedStoryIT`).
12. **Two drains for one tenant** (a plain re-enqueue plus a producer's wake-up): the second waits for the exclusive lock
    and finds no PENDING rows (or the next batch).
13. **Numbering during posting**: posters hold the entity's numbering lock shared until commit; the numbering job waits,
    so it never numbers around an in-flight journal and numbers stay gapless and in `created_at` order.
14. **Year boundary**: a journal of December posted late into January takes a number of the posting period's fiscal
    year.
15. **Go-live file after APPROVED/POSTED**: ignored and audited. File replaced while the approval is pending: state back
    to IMPORTED, request cancelled; deciding a stale request fails `golive_files_changed`.
16. **Auto-approval policy for GO_LIVE**: `onApproved` runs inside `Approvals.open`, in the submit transaction; the
    event is submitted there and posts after commit.
17. **Sandbox clone**: event keys and payload ids remapped, numbers and period statuses copied; a producer acting in the
    sandbox computes the remapped keys, so its retries stay no-ops.
18. **Invariant report before integration**: `cash_at_courier_keys_known` and `waterfall_bands_sum` report null until
    `commerce.v_shipment` and `reporting.v_waterfall_check` exist.
19. **KWD and other 3-decimal currencies**: conversion uses the currencies' minor units; the residue goes to FX_ROUNDING.
20. **Concurrent tie-out runs or a tie-out racing a file job**: `setGoLiveState` compare-and-set gives the loser 409
    `golive_state_changed` (member `currentState`); the client re-reads `GET /api/go-live`.

## 16. Error codes and audit actions

| Code | Status | Where |
|---|---|---|
| `validation_failed`, `invalid_cursor`, `account_required` | 400 | parameters, bodies, cursors |
| `forbidden`, `entity_out_of_scope` | 403 | permissions; `BusinessEvents.submit` outside the scope |
| `journal_not_found`, `ruleset_not_found`, `account_not_found` | 404 | detail endpoints, GL detail |
| `business_event_key_conflict` | 409 | `BusinessEvents.submit` |
| `golive_state`, `approval_pending`, `tie_outs_failed`, `golive_files_changed` | 409 | go-live commands and decisions |
| `period_closed` (MZ001), `unbalanced_journal` (MZ002), `open_item_would_cross_zero` (MZ003), `journal_generation` (MZ005), `already_reversed` (MZ006), `immutable` (MZ008) | 409 | database invariants through `SqlStateProblems` |
| `not_implemented` | 501 | every endpoint in the contracts phase |

Event failure codes (`last_error` prefix): `no_ruleset`, `no_rule`, `ambiguous_rule`, `payload_invalid`,
`amount_overflow`, `account_not_found`, `account_not_postable`, `account_inactive`, `account_currency`,
`open_item_key_required`, `open_item_key_not_allowed`, `open_item_key_account`, `unbalanced_draft`, `fx_rate_missing`,
`fx_residue`, `open_item_would_cross_zero`, `reversal_target_missing`, `reversal_would_cross_zero`, `period_closed`,
and the mapped SQLSTATE codes.

Audit actions: `ledger.business_event_posted` `{eventKey, journalId, generation}`, `ledger.business_event_failed`
`{eventKey, code}`, `ledger.period_created`, `ledger.period_closed`, `ledger.journals_numbered`,
`ledger.entity_installed`, `ledger.golive_file_received`, `ledger.golive_file_ignored`, `ledger.golive_tieouts_run`,
`ledger.golive_submitted`, `ledger.golive_approved`, `ledger.golive_rejected`, `ledger.opening_posted`,
`postingrules.ruleset_installed`, `tax.codes_installed`; the platform records `entity.golive_state_changed`.

## 17. Test plan

Unit (surefire):
- Done: `LedgerApiTest` (keys, system keys, drafts, line drafts), `LedgerStateMachinesTest` (go-live, period and event
  machines replaying the R1 tour: IMPORTED -> TIED_OUT -> APPROVED -> POSTED, file replacement, OPENING OPEN -> CLOSED,
  PENDING -> POSTED, and every refused move), `RulesetStateTest`.
- Build: `RulesetParserTest` (each error kind; `eg-system.json` and `opening.json` parse clean), `EvaluatorTest` (one
  payload fixture per EG rule built from the producers' records, expected lines, each journal balances),
  `OpenItemSplitterTest` (every branch of 9.7), `PeriodRouterTest` (open, closed -> next, pre-cut-over, future months,
  GoLiveApproved), `FxConverterTest` (USD, KWD, residue line), `TieOutsTest` (the story's files pass; one failing case
  per kind), `JournalNumberFormatTest`.

Integration (failsafe, `@PlatformDataTest`):
- Done: `LedgerContractIT` (migrations, SPEC view columns, security invoker, FORCE RLS and policies per table, grants,
  clone steps registered and owner-only, a mini-ledger cloned with remapped ids/keys/payloads and restored period
  statuses, the seed tenant cloned with equal counts, `fn_account_balances`), `BusinessEventsIT` (stored once, one
  wake-up job, retries, other tenant, record payloads, scope 403, key conflicts 409, rollback, lock held while the
  producer is open), `LedgerEndpointsIT` (15 endpoints: permission, 401/403, validation, 501, OpenAPI tags).
- `LedgerInvariantsIT` (V13): MZ002 functional and per currency, MZ008 append, MZ001 closed and soft-closed (ADJUSTMENT
  allowed), MZ005 generation without reversal, duplicate generation, MZ006 reversal of a reversal and double reversal,
  MZ008 renumbering, control key, header account, functional-currency mismatch, MZ003 on a direct crossing; the clone
  test of `LedgerContractIT` keeps passing with the triggers on (statement-level proof); break-the-guard: as owner in a
  rolled-back transaction, disable the balance trigger, insert an unbalanced journal, see
  `journals_balanced_functional = 1`.
- `PostingWorkerIT`: one event per EG type -> expected journals and open items; retries are no-ops; a bad event fails
  alone (slow path) while the rest post; 450 events -> three batches; late routing; NothingToPost; BankMatchReversed.
- `ConcurrencyIT`: 8 producer threads x 50 events with the worker and numbering running: every event POSTED once,
  numbers gapless per entity and year, no deadlock.
- `GoLiveTourIT` (the R1 tour's transitions through the real services): file job NOT_STARTED -> IMPORTED; tie-outs
  failing on an unbalanced TB keep IMPORTED; the fixed file and tie-outs -> TIED_OUT; a replaced file -> IMPORTED with
  the approval cancelled; tie-outs -> TIED_OUT; submit -> PENDING request; the maker's own decision -> MZ004; the
  finance manager approves -> APPROVED and the event; the worker -> POSTED, OPENING CLOSED with frozen balances, the
  trial balance balanced, the story's items open with their delivery dates; a later file is ignored.
- `InvariantReportIT`: zero on the seed; each check turns red on its crafted violation (owner, rolled back).
- Endpoint ITs per controller (filters, cursor paging, RLS across entities, 404s), `PostingRulesetsIT` (installers
  idempotent, every system key resolves in `chart-eg.json`), `TaxCodesIT` (installer, effective-date filter).

## 18. Needs from other lanes
- **Platform (P)**: map constraint `journal_event_generation_key` to `journal_generation` (MZ005) in
  `SqlStateProblems`; `NonSuperuserMigrationIT` asserts the latest Flyway version `"5"` and must assert the newest one
  (25 with lane A; it passes otherwise: every lane A migration runs as the non-superuser owner); `SqlContractTest` must
  accept lane A's clone helpers `ledger_clone_remap_json` / `ledger_clone_remap_key` in `public` (clone-function
  style); the seed builder calls `LedgerSetup.installEntity`, `TaxSetup.installCountryPack("EG")` and
  `PostingRulesets.installSystemRulesets` after creating EG01; a GO_LIVE approval policy (`golive:approve`).
- **Intake (B)**: the canonical go-live line payloads of 11.1; `ledger.golive-file-published` with
  `intake.StatementPublished` for OPENING_TB and OPENING_ITEMS; BANK statements with `opening_balance_minor` and
  `period_start` (money-account tie-out).
- **Commerce (B)**: normalized `awb` in every payload (commerce D11, already planned).
- **Settlement (C)**: `RemittanceVerified` / `StatementRevised` `lines[].awb` must be the normalized AWB (the record
  says "as printed"; the rule builds `SHIPMENT:{awb}` verbatim); CLAIM_RECOVERY adjustments carry the claim's
  `openItemKey` (`OpenItemKeys.claimRecovery` / `creditNote`); the `currency` member is accepted.
- **Banking (C)**: `BankLineMatched.differenceMinor = amountMinor - sum(allocations.amountMinor)`, amounts signed from
  the bank's view (+ = money in), `accountKey` / `differenceAccountKey` are system keys; `BankLineCategorized` amounts
  signed the same way.
- **Disputes (C)**: `ClaimRecovered.receivableKey` as in 12.4; optional `receivableKey` on `WriteOffApproved` for FEE
  components.
- **Reporting (integration)**: `reporting.v_waterfall_check(tenant_id, entity_id, ..., difference_minor)`.

## 19. Decisions
- **D1** The `ledger.post-events` handler lives in `ledger.internal` and calls the postingrules composer through the
  ledger's SPI `JournalComposer` (implemented in `postingrules.internal`). SPEC 4.2 names a "postingrules posting
  worker"; keeping the worker in the ledger keeps every write to `ledger.*` inside its owner and needs no
  postingrules -> ledger-internal access. Modulith sees postingrules -> ledger only.
- **D2** Invariant triggers are statement-level `AFTER INSERT` with transition tables (posting, journal), plus one
  row-level `BEFORE UPDATE` numbering guard. Postings are written with their journal in one statement; the clone copies
  whole tables in one statement each.
- **D3** Composer selection: exactly one `JournalComposer` bean (postingrules); a missing bean fails startup of the
  worker (the contracts phase has none, the worker is built with it).
- **D4** Wake-ups use advisory locks: submitters and posters take the tenant's `ledger.post-events` / entity's
  `ledger.number-journals` lock shared, the single-runner jobs take it exclusive as their first statement.
- **D5** Event identity: unique per tenant and key, first submission wins; type or entity mismatch is a 409 conflict;
  an entity outside the scope is 403.
- **D6** Crossing zero is decided by the rule: a line may name an overflow (account + key); the ledger splits (9.7).
  `JournalComposer.LineDraft` carries `overflow` for this.
- **D7** Keys only on control accounts, and each key prefix on its one account (`OpenItemKeys.controlAccountOf`).
- **D8** The EG chart ships the story's bank accounts 1110/1120 (codes from the generator); per-entity bank accounts
  come with the R2 chart mapping.
- **D9** REGULAR periods are calendar months; the OPENING period (the month ending at `opening_period_end`) holds only
  the opening journal; pre-cut-over documents route late into the first REGULAR period.
- **D10** Period statuses are guarded by the service (version compare-and-set), not by triggers, so the clone can copy
  periods OPEN and restore their statuses after the postings.
- **D11** The clone remaps event keys and UUIDs inside payloads with `remap_id`.
- **D12** No go-live table: state on `legal_entity`, files in intake, tie-outs on demand, frozen lines in the GO_LIVE
  approval payload.
- **D13** `OVERPAY:` and `PROVIDER_AP:` items live on 2100 Provider payable; 1200 carries only `SHIPMENT:` keys.
- **D14** Closing the OPENING period at go-live skips the "every journal numbered" guard of R2b.
- **D15** `period_balance` ids are `md5(period:account:currency)::uuid` (deterministic, derived rows).
- **D16** A null `costMinor` posts no COGS lines for that line; a FEE write-off without receivable posts nothing.
- **D17** Tax codes: the four SPEC codes plus `EG-VAT-14-IN` and `EG-VAT-14-PEND`; `GET /api/tax-codes` uses
  `ledger:read` (SPEC 3.4 has no tax permission in R1).
- **D18** FAILED events stay FAILED in R1 (SPEC 5.2 has no retry endpoint); the R2 retry command is in 8.1.
- **D19** Business tables have no `default now()`: `created_at` is bound from `AppClock.instant()` (SqlContractTest).
- **D20** Journal number year = fiscal year of the posting period; the sequence is at least 6 digits wide.
- **D21** Additions to SPEC shapes (never renames): extra view columns (section 3), `GoLiveApproved.Line.openedOn`,
  `journal.number_year/number_seq`, `InvariantCheckDto.violations` nullable.
- **D22** `v_business_event.journal_id` is the journal of the highest generation (the live one, or the reversal for a
  reversed event).
- **D23** Machine transitions (event POSTED/FAILED) are audited per event, written with the batch.
- **D24** Open-item split with an overflow on an absent (or zero, side-unknown) item: the item opens on the account's
  normal side; a movement against that side goes wholly to the overflow. Refines 9.7 ("absent: whole overflow") so that
  receivable-side items (FEEINV, SHIPMENT on a first credit) open correctly.
- **D25** Fee recovery and claim lines use the gross `amountMinor` of the payload (disputes.md); `ClaimRecovered` and
  `WriteOffApproved` have GOODS rules (resolves disputes O-3). A FEE write-off posts nothing (NothingToPost, event POSTED
  with no journal).
- **D26** System rulesets are effective from 2016-01-01 so pre-cut-over document dates still find a rule; the period
  router, not the ruleset, decides where they land (late, first open REGULAR month, `original_period_id` = OPENING).
- **D27** The worker posts a batch on a fast path inside `savepoint post_batch`; any business error (rule, chart,
  open-item, or a database SQLSTATE mapped by 16) rolls back to the savepoint and reposts event by event (`savepoint
  post_event`), so one bad event fails alone with a stable code (`code: message`, at most 500 characters, no SQL text).
  The go-live finisher runs inside the same savepoint as the opening journal.
- **D28** `BankMatchReversed` posts a REVERSAL journal for its own event (generation 1, `reverses_journal_id` = the live
  journal of the matched event); the matched event keeps its journal.
- **D29** Tie-out check ids: `TRIAL_BALANCE_BALANCED`, `ACCOUNT_IN_CHART:{code}`, `CONTROL_ACCOUNT_ITEMS:{code}`,
  `MONEY_ACCOUNT_BALANCE:{ma}`, `MONEY_ACCOUNT_STATEMENT:{ma}`, `ITEM_KEYS_VALID`, `SHIPMENT_KNOWN`. Non-blocking checks
  whose source is not there yet are reported passed with a message (the tour requires every check passed, difference 0).
- **D30** Go-live reaches IMPORTED only when both files (OPENING_TB and OPENING_ITEMS) are published; a replaced file in
  TIED_OUT cancels the pending approval and returns to IMPORTED; files after APPROVED are ignored (audited).
- **D31** A failed tie-out run commits its state (IMPORTED) and report before the 409 (`noRollbackFor`).
- **D32** Missing REGULAR months are created by the clock-advance listener and, for later dates, by the period router.
- **D33** No DTO change was needed in the build phase.
- **D34** The spike is tagged `spike` (exclude with `-DexcludedGroups=spike`); the measured rate is recorded, not asserted.
- **D35** The open-item upsert's candidate row carries the item's full new state (balance, functional balance,
  original), not the batch delta: PostgreSQL checks CHECK constraints on the candidate row before the conflict test, so
  a delta row (for example a settlement, negative on a DEBIT item) would fail `open_item_side_check`. Safe because the
  touched items are locked `FOR UPDATE` first and only the worker (under the tenant's exclusive drain lock) writes them;
  `posting_count` stays a delta. Found by `LedgerModelIT`.
- **D36** Spike (a), 51,000 postings in batches of 500 journals: 9,578 postings/s on the best run, 1,370-2,551/s
  on runs that shared the development machine (Windows 11, 20 processors) with twelve other build lanes under
  Testcontainers on Docker Desktop. The target (5,000/s) is met uncontended and missed under contention; about two
  thirds of the time is the posting statement (FK and trigger work), one third the open-item lock query. The JSON
  artifact records the run it came from (`phaseSeconds` breaks it down).

## 20. Build-phase migration plan
- `V13__ledger_invariants.sql`: the triggers of section 7 and `ledger.fn_number_journals`.
- `V14__ledger_invariant_report.sql`: `ledger.fn_invariant_report()`.
- `V15`-`V19`: reserved (R2: FX revaluation, close helpers; the R2b/R2c/R3 drafts name `fn_open_items_as_of`,
  `fn_period_movements`, `fn_assert_period_accepts`, `fn_fx_exposure`, `v_numbering_lag`, `v_business_event_payload`;
  they belong to those releases).
- `V21`-`V24` postingrules and `V26`-`V29` tax: R2b (simulations, VAT returns, e-invoice evidence).
- Versions land below other lanes' already-applied ones: a database migrated before the build phase needs Flyway
  `outOfOrder` or a fresh database (integrator's choice).
