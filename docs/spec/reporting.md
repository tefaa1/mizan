# Reporting (`app.mizan.reporting`, schema `reporting`, V80-V89)

Module design of the reporting lane (SPEC 5.8, PRODUCT 7). Reporting owns **no table**: it reads the other modules
through their `v_*` views and `fn_*` functions (SPEC 4.1), publishes two SQL functions, one view and one helper of its
own, and stores exports as platform documents. Every number on the cockpit is computed by the same SQL as the report it
summarizes, so the tour can compare them (R1 tour steps 3, 4, 11, 13, 14).

## 1. Package layout

| Package | Content |
|---|---|
| `app.mizan.reporting` (API) | `ReportingApi` (read-only seed hook), the REST DTOs (`Cockpit`, `CockpitTile`, `WaterfallReport`, `WaterfallBand`, `WaterfallComponent`, `CashAtCourierAging`, `AgingBucket`, `AgingProviderRow`, `StatementOfAccount`, `StatementOfAccountLine`, `ReconciliationStatus`, `ReconciliationStatusRow`, `ReconciliationReviewQueue`, `ExportRequest`, `ExportTarget`, `ExportJob`, `ExportTieOut`, `ExportTieOutRow`, `ExportExclusion`, `JournalFeedEntry`, `JournalFeedLine`), `ReportingTopics` |
| `app.mizan.reporting.internal` | `ReportQueries` (cockpit, waterfall, aging, statement of account, reconciliation status), `Exports` (build, tie-out, list, feed), `ExportCsv` (pure CSV rendering), `WaterfallAssembler` (pure: rows to `WaterfallReport`, labels, `balanced`), `DocumentTypes` (statement-of-account document types, en/ar labels), `AgingBuckets` (pure), `FeedCursor` (pure), `ReportingClockListener`, `ReportingConfiguration` (SSE topic) |
| `app.mizan.reporting.web` | `CockpitController`, `ReportsController`, `ExportsController`, `ReportingApiDocs` |

Modulith: `allowedDependencies = {"platform :: *"}`. No other module's bean is injected.

## 2. SQL objects (`V80__reporting.sql`)

| Object | Kind | Purpose |
|---|---|---|
| `reporting` | schema | usage granted to `mizan_app` |
| `reporting.fn_age_bucket(bd int)` | immutable SQL | `width_bucket(bd, array[8, 15, 31])`: 0 = 0-7, 1 = 8-14, 2 = 15-30, 3 = more than 30 business days |
| `reporting.fn_courier_flows(entity, from, to)` | stable SQL, SECURITY INVOKER | one row of classified flows on the courier accounts (section 3) for postings with `from <= document_date <= to` (nulls = unbounded) |
| `reporting.fn_waterfall(entity, from, to)` | stable SQL, SECURITY INVOKER | the waterfall rows: `sort, key, kind (TOTAL/COMPONENT/BAND/INFO), amount_minor` |
| `reporting.fn_waterfall_checks(entity)` | stable SQL, SECURITY INVOKER | `check_id, difference_minor` = total minus the sum of the bands, for the to-date window and every fiscal period |
| `reporting.v_waterfall_check` | view, `security_invoker = true` | `tenant_id, entity_id, check_id, difference_minor` over every visible legal entity; read by `ledger.fn_invariant_report()` (check `waterfall_bands_sum`) |

Functions use string bodies (`as $$ ... $$`), so Postgres records no dependency on the views they read: another lane can
recreate its views without dropping reporting objects. Business SQL never reads the database clock; every date is a
parameter (`:today` from `AppClock.today()`).

## 3. The COD waterfall and the unexplained COD gap

**Courier accounts** S = accounts with system key `CASH_AT_COURIER`, `REMITTANCE_IN_TRANSIT`, `PROVIDER_PAYABLE`
(SHIPMENT, REMIT, PROVIDER_AP and OVERPAY keys). Every posting on S in the window is classified by the event type of its
journal (`ledger.v_journal.business_event_id -> ledger.v_business_event.event_type`; a reversal journal takes the event
type of the journal it reverses):

| Class | Event types | Flow used |
|---|---|---|
| collected (C) | OrderDelivered, PartialDelivery, RefusalFeeCollected, CashCollected | S postings |
| exchanges (E) | ExchangeDelivered | S postings (= the Cash-at-courier net of the events) |
| return pickups (RP) | ReturnPickupRefundPaidByCourier | S postings (negative) |
| opening (O) | GoLiveApproved | S postings |
| fees (F) | RemittanceVerified, StatementRevised | F = minus the S postings (fees + fee VAT + statement deductions) |
| bank (s_bank, B) | BankLineMatched, BankMatchReversed (journals with an S posting) | s_bank = S postings; **banked B** = postings on the money accounts' ledger accounts (`banking.v_money_account.ledger_account_id`) plus the S postings on claim keys (`REMIT:{p}:CN-*`, `REMIT:{p}:CLAIM-*`, already counted as recovered) |
| recovery (s_rec, Rec) | ClaimRecovered | s_rec = S postings; **recovered Rec** = minus the CASH_AT_COURIER postings (COD recovered) |
| write-off (W) | WriteOffApproved | W = minus the S postings |
| other | anything else | must be zero (the invariant) |

ΔS = all S postings of the window. For a window `[from, to]`:

- brought forward **BF** = the unexplained amount of `(-inf, from - 1]` (0 for the to-date window);
- **total** T = BF + O + C + E + RP ("COD due"; key `total`, label "COD due");
- **unexplained** U = BF + ΔS - s_bank - s_rec - B - Rec, computed from ΔS (all courier postings), not as a
  remainder of the bands;
- bands (in this order, they sum to T): `exchanges` E, `return-pickups` RP, `exchange-netting` -(E + RP), `fees` F,
  `banked` B, `recovered` Rec, `written-off` W, `unexplained` U;
- components (informational, not bands): `brought-forward`, `opening`, `collected`, `exchanges`, `return-pickups`;
- info: `in-transit` (REMITTANCE_IN_TRANSIT balance at `to`), `remitted` (T - F, what couriers owe net of fees).

Algebra: ΔS = O + C + E + RP - F + s_bank + s_rec - W + other, so U = BF + O + C + E + RP - F - B - Rec - W + other and
Σ bands = F + B + Rec + W + U = T + other (E, RP and the netting band cancel). **The bands sum to the total exactly when no courier posting is
unclassified**; `reporting.v_waterfall_check` reports that difference per entity and window, and
`ledger.fn_invariant_report()` counts the non-zero rows.

Why an `exchange-netting` band: the tour requires the exchange and return-pickup bands to equal their Cash-at-courier
net (step 4), while the couriers settle those parcels inside the same remittances (so their money is also in fees and
banked). The netting band takes them back out, so U is the true unexplained amount (zero once everything is banked)
rather than being offset by E + RP. "Remitted" is not a band: money remitted but not yet in the bank is still
unexplained (the bank has not proven it), which is what makes the cockpit gap fall by exactly the matched bank credits.

**Unexplained COD gap** (cockpit tile `unexplained-cod-gap`) = U of the to-date waterfall (`from` null, `to` = the
business date): the same SQL as `GET /api/reports/waterfall` without a period. Consequences the tour checks:
- a bank match of amount M (bank side) lowers U by M (ΔS -A, s_bank -A, B +M);
- a COD recovery of x (Dr REMIT:CN / Cr SHIPMENT) lowers U by x (ΔS 0, s_rec 0, Rec +x);
- a credit note banked later does not lower U again (its allocation is taken out of B);
- a FEE recovery does not lower U (fees recovered are money owed back, not COD explained);
- a bank charge difference in a match is not part of B's explanation of COD beyond the bank amount, so a short payment
  stays unexplained.

A period waterfall (`?period=2026-11`) uses the period's dates; its BF is the to-date unexplained amount at the day
before the period, so the period's unexplained band equals the to-date gap at the period's end.

## 4. Cockpit (`GET /api/cockpit`, `reports:read`)

One SQL statement over the current entity with one `cross join lateral` per tile (one round trip). As of `:today`.

| Key | amountMinor | count | Source |
|---|---|---|---|
| `cash-at-banks` | Σ book balance of the money accounts' ledger accounts | money accounts | `ledger.fn_account_balances(entity, :today)` (frozen + live delta) joined to `banking.v_money_account` |
| `cash-at-couriers` | Σ open CASH_AT_COURIER items (signed) | open items | `ledger.v_open_item`, `balance_minor <> 0`; equals the aging report's `totalMinor` |
| `in-transit` | REMITTANCE_IN_TRANSIT balance | open REMIT items | `fn_account_balances` + `v_open_item` |
| `unexplained-cod-gap` | U of the to-date waterfall | - | `reporting.fn_waterfall(entity, null, :today)` |
| `claims-expiring` | Σ (claimable - recovered) | exceptions | `disputes.v_exception` OPEN/IN_CLAIM with `:today <= deadline_date <= platform_add_business_days(calendar, :today, 5)` (disputes 9.3) |
| `pending-approvals` | Σ amount of PENDING requests | PENDING requests | `approval_request` (platform table) of the entity |
| `recovered-this-month` | Σ `v_recovery_allocation.amount_minor` with `allocated_on` in the month of `:today` | allocations | disputes.md "Recovered this month" |

SSE topic `cockpit` (`reports:read`, `ReportingTopics.COCKPIT`): event `cockpit.changed {asOfDate}` after the demo clock
advances (`ReportingClockListener`). Other modules' changes are not pushed in R1 (the SPA refetches on focus).

## 5. Reports (`reports:read`)

- `GET /api/reports/waterfall?period=yyyy-mm` (or `OPENING`): 400 `validation_failed` for a malformed code, 404
  `period_not_found` for a code the entity has no period for. No period: the to-date waterfall.
- `GET /api/reports/cash-at-courier-aging[?providerPartyId=]`: open CASH_AT_COURIER items by business-day age of
  `opened_on` (`platform_business_days_between(entity calendar, opened_on, :today)`, `fn_age_bucket`), buckets
  `0-7`, `8-14`, `15-30`, `30-plus`, with a row per provider (party of the item).
- `GET /api/reports/statement-of-account?partyId=&from=&to=[&format=csv]` (كشف حساب, couriers in R1): the party's
  postings on the courier accounts (postings whose `party_id` is the party, or whose open-item key belongs to an item of
  the party). Opening balance (before `from`), one line per journal with debit, credit and running balance (window
  `sum() over (order by document_date, created_at, journal_id)`), closing balance, totals, and the aging of the party's
  open Cash-at-courier items. Defaults: `from` = first day of the business month, `to` = business date. 400
  `invalid_range` when `from > to`, 404 `party_not_found`. `format=csv` answers a UTF-8 CSV with BOM through
  `CsvSafe` (spreadsheet file); the JSON carries English and Arabic labels for the print view.
- `GET /api/reports/reconciliation-status[?moneyAccountId=]`: bank lines grouped by `GROUPING SETS ((source,
  strategy), (source), ())` where source = money-account code and strategy = the match group's strategy
  (`BANK_RULE` for categorized lines, `UNMATCHED` for lines without a group), counts and amounts with `FILTER`
  (`matchedCount`, `autoMatchedCount` (RULE actor or bank rule), `lineCount`, `matchedMinor`); unmatched lines aged in
  business days since the value date; the review queue (PROPOSED groups waiting for a checker, ambiguous groups, oldest
  proposal date).

## 6. Exports (`exports:run`) and the journal feed

`POST /api/exports {target: GENERIC_CSV | JSON_FEED, period: "2026-11"}` builds synchronously (a period of the R1 seed
holds a few thousand postings) and answers **201** with the new export or **200** with the existing one:

1. Select the period's postings (`ledger.v_posting.period_id`), excluding in FINANCE_OPS mode the journals of
   `BankLineMatched`, `BankMatchReversed` and `BankLineCategorized` (the system of record books the bank side), in every
   mode the journal of `GoLiveApproved` (opening balances the system of record already holds; R-9), and lines on non-exportable
   accounts (`ledger.v_account.exportable = false`: 3900 opening balance clearing, 3910 system-of-record clearing).
2. GENERIC_CSV: one row per (journal date, account, open-item key prefix): `period, journal_date, account_code,
   account_name, key_prefix, debit, credit, net, currency, journal_count`; header row; CRLF; no BOM (an import file);
   text cells through `CsvSafe.text` (formula-looking text is prefixed with `'`), amounts through `CsvSafe.amount`
   (plain signed decimals, allowed). JSON_FEED: `{period, entityCode, currency, journals: [JournalFeedEntry...]}` (the journal-feed shape: `journalId, number,
   documentDate, periodCode, sourceType (event type), description, amountMinor, currency, postedAt, reversesJournalId,
   lines: [{lineNo, accountCode, debitMinor, creditMinor, openItemKey}]`; lines on exportable accounts only).
3. The SHA-256 of the content is compared with the latest export of the same (target, entity, period): equal content
   returns that export (idempotent); otherwise a new **version** n + 1 is stored as a document of kind EXPORT with
   subject type `export`, subject key `export:{target}:{entityId}:{period}:{version}`, the SHA-256 checksum, and the
   export facts (tie-out included) in `metadata`. A concurrent duplicate (409 `duplicate` from Documents) re-reads the
   winner. Audit `export.created`.
4. **Tie-out**: per account, `exportedMinor` (net of the exported rows) against `ledgerMinor` = the account's movement in
   the period from `ledger.fn_account_balances(entity, end) - fn_account_balances(entity, start - 1)` minus the
   movement of the excluded journals; rows for every account with a movement or an exported amount, except excluded
   accounts (non-exportable and the money accounts' ledger accounts in FINANCE_OPS); `matches` = every difference is
   zero and the export balances. `excluded` lists each excluded kind with its journal count.

`GET /api/exports` (PageResponse, newest first) and `GET /api/exports/{id}` (404 `export_not_found`) read the documents
back; the export id is the document id; the content downloads through `GET /api/documents/{id}/content`.

`GET /api/journal-feed?cursor=&limit=&period=` (`exports:run`): journals in (created_at, id) order with their lines,
the same FINANCE_OPS exclusions, `CursorPage` with an opaque base64url cursor `{createdAt}|{id}`; `limit` 1-500
(default 100); 400 `invalid_cursor`.

`reporting.build-export` (SPEC 4.2) is not used: the build is synchronous and needs no state table (decision R-3).

## 7. Error codes

| Code | Status | Where |
|---|---|---|
| `validation_failed` | 400 | malformed period, limit, target, dates |
| `invalid_range` | 400 | statement of account `from > to` |
| `invalid_cursor` | 400 | journal feed |
| `period_not_found` | 404 | waterfall, exports |
| `party_not_found` | 404 | statement of account |
| `money_account_not_found` | 404 | reconciliation status |
| `export_not_found` | 404 | `GET /api/exports/{id}` |

## 8. Seed hooks

Reporting installs nothing (no tables, no system data). The seed builder and `SeedStoryIT` read the seed's figures
through `app.mizan.reporting.ReportingApi` (bean `ReportQueries`), bound to the SEED tenant with
`EntityScope.runWithAll`:
- `Cockpit cockpit(UUID entityId, LocalDate asOf)`
- `WaterfallReport waterfall(UUID entityId, LocalDate from, LocalDate to)` (nulls: to-date / business date)
- `CashAtCourierAging cashAtCourierAging(UUID entityId, LocalDate asOf)`
- `List<WaterfallCheck> waterfallChecks(UUID entityId)` (the rows of `reporting.v_waterfall_check`).

## 9. Decisions

- **R-1** Unexplained gap = true unexplained COD (section 3); remitted-but-not-banked money is unexplained; the
  exchange and return-pickup bands are netted by one explicit band.
- **R-2** Cockpit "Cash at couriers" and the aging report read open items (not `fn_account_balances`), so they are
  equal by construction; banks and in-transit use `fn_account_balances` (frozen + live delta).
- **R-3** Exports are built synchronously and stored as documents (no state table, SPEC 5.8 "no tables"); the version
  increases only when the content changes.
- **R-4** FINANCE_OPS exports also leave out the go-live journal (its bank and clearing lines belong to the system of
  record); the tie-out lists every exclusion.
- **R-5** The cockpit topic is pushed on clock advances only in R1.
- **R-6** Tile key `in-transit` (not `cash-in-transit`), as fixed by the integrator.
- **R-7** "Claims expiring" counts OPEN and IN_CLAIM exceptions whose deadline is today or within 5 business days of
  the entity calendar (an exception whose deadline has passed is the expiry job's, not a tile's), amount = claimable
  minus recovered.
- **R-8** The statement-of-account JSON is the print view's model (English and Arabic titles and document-type labels);
  the CSV is the spreadsheet file (BOM, opening and closing rows). PDF rendering is the web lane's print view.
- **R-9** (fixer finding M7) Exports leave the `GoLiveApproved` journal out in every mode, not only FINANCE_OPS: its
  offset is on 3900, which is never exported, so a BOOKS-mode OPENING export carried the rest of it and its debits and
  credits differed. The exclusion is listed as "Opening balances" in every tie-out.

## 10. Tests

- `internal/ReportingHelpersTest`, `web/StatementCsvTest` (unit): aging bucket edges, document types, the feed cursor
  round trip and its 400, the waterfall assembly (band order, labels, `balanced`), CSV injection safety of the export and
  of the statement of account.
- `ReportingIT` (Testcontainers, MockMvc with a signed-in session and CSRF) over `ReportingFixture`: upstream rows
  inserted by SQL as the owner from the generator world (`GeneratorConfig.defaults()`): chart, periods OPENING /
  2026-11 / 2026-12, providers and banks, money accounts, the go-live journal, the November deliveries of the
  providers' statements (forward, exchanges, return pickups), the verified remittances, the bank lines and matches;
  every journal balanced and inserted in one statement; open items rebuilt from the postings (idempotent upsert, so it
  coexists with a ledger trigger that maintains them). Asserts every tile, band and bucket against independent SQL over
  the postings, the waterfall invariant (zero, then -100.00 for a stray courier posting), the gap moving by exactly the
  bank amount of a match, back on its reversal, by the amount recovered, not again when the credit note is banked, and
  by a write-off; export idempotency (200 same id, version 2 after a new posting), CSV safety, the tie-out and its
  exclusions, the journal feed paging, statement of account running balance and CSV, reconciliation status, isolation of
  other entities and tenants, permissions, CSRF and validation. No state machine: reporting owns no stateful aggregate.

## R2 additions (lane REP, R2a/R2b/R2c build)

Built: `V89_3` and `V89_5` bodies (edited in place: fresh databases only; column lists of phase C unchanged), the
services `ProviderReports`, `FinancialStatements`, `DailyFlashes` (+ `DailyFlashScheduler`), `PartyStatements`, the
`ExportTemplate` SPI with `ZohoBooksJournalTemplate`, and the web features `scorecards`, `statements`, the R2 pages of
`reports` (daily flash, payables report pages), `exports` (Zoho target, scope, checksum, reused) and the cockpit's
`GroupCashTile` mount.

Decisions:

- R-D1 Report lines catalog at classpath `reporting/lines/EG-v1.json` (r2b 3.4 says `app/mizan/reporting/lines`; the
  other catalogs live at `ledger/`, `tax/`). KSA uses the same catalog (same codes).
- R-D2 Fallback lines for accounts without `report_line`: ASSET `BS.CA.OTHER`, LIABILITY `BS.CL.OTHER`, EQUITY
  `BS.EQ.CLEARING`, INCOME `PL.REV.OTHER`, EXPENSE `PL.OPEX.GENERAL`; listed in `unmappedAccounts`.
- R-D3 Balance sheet: `BS.EQ.CURRENT_EARNINGS` = P&L since the first regular period of the fiscal year; earlier P&L is
  added to `BS.EQ.RETAINED` (no year-end closing journal exists in R2). Assets debit +, liabilities and equity credit +.
- R-D4 Cash flow: `CF.INV.EQUIPMENT` = minus the change of `BS.NCA.EQUIPMENT` minus depreciation (= minus the change of
  cost); the unrealized-FX add-back is offset in `CF.OP.WC.OTHER`, so `unreconciledMinor` stays 0 by construction
  (`CF.UNRECONCILED` row of `fn_statement_amounts`). Helper functions `fn_line_of`, `fn_bs_raw`, `fn_pl_cumulative`,
  `fn_pl_lines`, `fn_courier_book_by_awb` were added (no table).
- R-D5 Financial statements answer 404 `books_mode_required` for FINANCE_OPS entities; 422 `statement_required`,
  `invalid_compare`, `invalid_range`. Default period = the regular period of the business date. PRIOR_PERIOD shifts the
  range by its length; PRIOR_YEAR takes the periods starting one year earlier (comparative null when missing).
- R-D6 Exports: `ExportRequest.scope` (null = SUBLEDGER). FULL needs BOOKS (409 `books_mode_required`) and uses the
  subject key target segment `<TARGET>_FULL`, so SUBLEDGER and FULL keep separate versions. A CLOSED period's version
  is `c{close_count}`: an existing document answers 200 with `reused: true`; open periods keep R1's numeric versions
  (`latest()` now ignores `c*` keys). JSON_FEED supports SUBLEDGER only (422 `export_target_unavailable`). R1's generic
  CSV was not moved behind the SPI (same output; only Zoho uses `ExportTemplate`).
- R-D7 Zoho rows: one per posting of the exported journals; `Exchange Rate` = functional / transaction amount (6
  decimals, 1 for the functional currency); `Account` from `settings.exports.zohoBooks.accountMap` by code, else the
  English name; Debit/Credit two decimals in the transaction currency.
- R-D8 Provider reports: scorecard period = month of delivery (of the return for RTO parcels, else of pickup); RTO =
  returned / (delivered + returned); lag from `settlement.v_settlement_line.remit_lag_bd` of POSTED PARCEL lines;
  leakage excludes DISMISSED exceptions; `claimed` = claimable of exceptions in a claim; `expired` = claimable minus
  recovered of EXPIRED ones. Tie-out book side = CASH_AT_COURIER postings on the provider's shipment keys dated on or
  before the report's period end; tolerance from the contract effective then (0 without one). Row keys follow the R2a
  tour: `p50LagBusinessDays`, `p90LagBusinessDays`, tie-out rows carry `differences[{kind, awb, orderNumber, ...}]`
  (also flattened in `lines`).
- R-D9 Statement of account for SUPPLIER and EMPLOYEE parties (`reports:read` or `payables:read`; couriers still need
  `reports:read`): `ledger.fn_party_statement` with prefixes BILL, EMP, ADV, SUPADV, current entity, functional
  currency rows only; references resolved from `payables.v_bill` / `v_payment.advance_key`.
- R-D10 Daily flash: scheduler each minute (off with `app.jobs.enabled=false`), entity-local time >= 08:00,
  `enqueueOnce` key `flash:{entityId}:{businessDate}` plus an in-memory set; no advisory lock (the handler is
  idempotent: it skips when an EMAIL document with subject `daily-flash` / `nameUUID(flash:{entity}:{date})` exists).
  Eligible recipient = active user with an ACTIVE, valid role grant covering the entity whose role holds
  `reports:read`. `paymentsDue` = APPROVED/SCHEDULED payments needed by the business date; `chequesDue` = SENT cheques
  dated by then; status always `AVAILABLE` (R2a is present).
- R-D11 Print routes: `/app/print/financial-statements/:statement` and `/app/print/reports/leakage`.
- R-D12 Web types: the R2 members of `FinancialStatement`, `DailyFlash`, `ProviderReport`, `ExportRequest/ExportJob`
  are declared in the features on top of the generated types until the integrator regenerates `openapi.json`.
