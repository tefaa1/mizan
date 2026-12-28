# Mizan (ميزان)

Finance operations and accounting for cash-on-delivery commerce: audit couriers, recover leaks, pay suppliers, close the
month.

> **Status, 28 December 2026.** R1 (COD order to cash), R2 (pay and spend, tax and close, cash and margin) and R3 (two
> optional AI assists, the complete Proof page, the month-end rush) are built and passed their gates: every Playwright
> tour, from a clean state, with AI off, plus the R3 tour on replayed AI fixtures
> ([r1](docs/gate/r1-gate.log), [r2](docs/gate/r2-gate.log), [r3](docs/gate/r3-gate.log)). **No live AI model has been
> called:** the AI demo replays hand-written fixtures, and no accuracy is claimed for a model. Every number below names
> the artifact it comes from. Every company, person and amount in the demo is fictional.

<!--
  README GIF: the 60-second cut of docs/PRODUCT.md section 12 (no AI), recorded at the R1 gate from a fresh sandbox.
  When the file exists, replace this comment with:
  ![Mizan in 60 seconds](docs/screenshots/mizan-60s.gif)
-->

**60-second demo:** not recorded yet; recording it is a [human task](docs/HUMAN_TASKS.md). It will show the cockpit, a courier statement verified on
upload, the hard Arabic statement mapped by hand and verified, bank matching with subset-sum connector lines and a
second person's approval, a claim with capped amounts and the courier's answer, and the Proof page with every invariant
at zero. It contains no AI. The payment-run and month-end shots of the full cut can now be recorded from the R2 tours.

<!-- Live demo: add the link here once a person deploys the hosted demo (demo auth mode, synthetic data only). -->

**Live demo:** not deployed. A hosted demo is packaged in R3 (images and a deploy script) and deployed by a person, not
by a build agent. Until then, [run it locally](#run-it-locally).

## What it does for the buyer

Mizan is for the owner or CFO and the finance manager of an e-commerce brand in Egypt (and Saudi Arabia, through a second demo entity) that
sells cash on delivery (COD) through several couriers or an aggregator. Their cash arrives days or weeks after delivery,
net of shipping, COD, return and weight fees and the VAT on them, in statements whose layouts differ per courier and are
often in Arabic, while their accounting system sees one deposit per courier. Parcels delivered but never paid, fees
charged at the wrong weight band and short collections go unnoticed until the courier's claim window has closed.

Mizan books each delivered parcel's COD as an open item in a double-entry ledger, reads and verifies every courier and
bank statement, audits each fee against the courier's contract, matches bank credits to remittances, turns what is
missing into claims with evidence and deadlines in business days, and books what the courier pays back. A legal entity
runs in one of two modes. In **Finance-ops mode**: Mizan keeps the order-level COD subledger and the cash proof, and
exports summarized journals, with a tie-out, to the books the merchant already keeps (Zoho Books, Qoyod, Odoo or an
accountant's system). In **Books mode** Mizan keeps the full books: supplier payments, employee spend, VAT, the
month-end close and the financial statements. The R1 tour runs in Finance-ops mode, the R2 tours in Books mode.

The demo company is Sahra Botanicals, an Egyptian skincare brand that sells online. Its Mizan cut-over date is
1 November 2026, and it finishes its onboarding on the business date Wednesday 2 December 2026. It ships with Swift
Courier, Nile Express and the aggregator ShipHub (carriers Lotus Riders and Canal Post), and banks with Pyramid
Commercial Bank (an Egyptian-bank-style XLSX with Arabic narrations) and Delta Trust Bank (MT940). All of them are
fictional.

### What you can do in the R1 demo

The R1 tour (`e2e/tours/r1-cod-order-to-cash.spec.ts`, from `docs/PRODUCT.md` section 11) walks these steps on a fresh
sandbox, after checking that AI is off:

1. **Go live.** As the accountant, run the go-live tie-outs (the opening trial balance against the couriers'
   pending-COD exports and the bank balances) and submit; as the finance manager, approve. The opening journal posts
   and the opening period closes.
2. **See the money.** The cockpit shows cash at banks, at couriers and in transit, and the unexplained COD gap. A
   delivered order shows its journal and its open cash-at-courier item.
3. **Verify statements.** A courier CSV in a known layout is recognized and verified by its own totals; uploading it
   again is a no-op. The hard Arabic XLSX fails the automatic baseline, is mapped by hand, is verified and posts: a
   legitimate COD edit, a partial delivery and a refusal fee raise nothing, while a short collection and two fee
   overcharges are flagged. A corrected re-issue of an earlier statement shows a line diff, and only the difference
   posts.
4. **Prove cash.** A bank XLSX with Arabic narrations is matched while progress streams to the screen. One credit
   resolves to three remittances by subset-sum; an ambiguous one waits for review. A manual match needs a second person:
   the proposer cannot approve it, and the finance manager claims it from the queue and approves it with the keyboard.
5. **Recover.** Parcels delivered but not remitted become a claim with amounts capped by the contract and a bilingual
   evidence pack, sent to the simulated outbox. The courier's response file accepts two lines and rejects one; the
   courier's credit note is allocated automatically, the finance manager accepts the rejection, and the claim closes.
6. **Let time pass.** Advancing the business clock by 10 business days expires an unclaimed exception and proposes its
   write-off.
7. **Close the loop.** The summarized journal export ties out to Mizan's balances, with bank-side journals excluded. The
   trial balance balances, every invariant check reads zero, and **Reset demo** returns to the seed.

### What R2 adds

Three tours walk it, each on a fresh sandbox (`docs/PRODUCT.md` section 11).

- **Pay and spend** (`e2e/tours/r2a-pay-and-spend.spec.ts`). Received e-documents become coded draft bills; bills pass
  amount-based approvals; a time-boxed delegation; a supplier's new bank account needs a call-back, a second approver and
  a cooling-off period; a payment run nets a credit note, withholds tax, skips the vendor whose bank change is pending and
  produces a pain.001 file and a numbered cheque; preparer, approver and releaser are three people and the release needs a
  TOTP step-up. Suppliers and employees use a portal: statements, advances, a claim from photos of receipts whose metadata
  is removed. Also cash counts, customer refunds, courier scorecards and the leakage report.
- **Tax and close** (`e2e/tours/r2b-tax-and-close.spec.ts`). Courier fee invoices tie out to remittances; the VAT return
  is built from the ledger, drills down to its postings, is locked with a hash and settled; the November checklist runs
  its checks, accruals, FX revaluation and inventory true-up; a late order posts into December; a posting into the closed
  period is refused; the period is reopened with the owner's approval and closed again; P&L and balance sheet in English
  and Arabic; a repeatable Zoho Books export; a verifiable audit hash chain.
- **Cash and margin** (`e2e/tours/r2c-cash-and-margin.spec.ts`). A Saudi entity with UBL and QR evidence; card gateway
  and marketplace payouts, chargebacks and fee mismatches; landed cost; the cash position and a 13-week forecast with
  P10/P50/P90 bands and a late-courier scenario; contribution margin per order, by courier, channel and payment method.

### Module map

Thirteen functional modules (`docs/PRODUCT.md` section 3), each a Spring Modulith module with its own Postgres schema.
The last column says which release delivered what; all of it is built.

| # | Module | What it does for the buyer | Release |
|---|---|---|---|
| 1 | Ledger and chart of accounts | Books every money event per legal entity in a double-entry ledger, with open items per parcel, remittance and payable; go-live with opening balances; trial balance and GL detail | **R1** (realized FX in R2a, revaluation in R2b) |
| 2 | Posting rules | Turns business events (a delivery, a verified remittance, a bank match, a recovery) into journals through a versioned, effective-dated ruleset | **R1** system ruleset and viewer; editor and simulation in R2b |
| 3 | Commerce sync | Mirrors orders and shipments from the store and the courier feed: COD changes, partial deliveries, exchanges, return pickups, refusal fees | **R1** with a Shopify-shaped mock; customer refunds in R2a; a Salla-shaped mock in R2c |
| 4 | Statement intake | Reads courier, aggregator and bank files in any layout (CSV, streaming XLSX, MT940), verifies them against independent totals, and tracks corrected re-issues as revisions | **R1**; camt.053 in R2b |
| 5 | Settlements | Explains each remittance (which parcels, which fees), audits fees against the courier's contract and rate card, and flags overdue remittances | **R1** for couriers and aggregators; scorecards, leakage report and courier balance tie-out in R2a; platform wallets, marketplace and card gateway in R2c |
| 6 | Banking, cash and reconciliation | Matches bank lines to what they settle with five ordered strategies, bounded subset-sum among them, under maker-checker review, and produces the bank reconciliation statement | **R1** for bank accounts; cash box, own riders and card statements in R2a |
| 7 | Disputes and recoveries | Turns leaks into claims with capped amounts, bilingual evidence packs and deadlines in business days; imports the courier's answer; allocates and posts recoveries; proposes write-offs | **R1**; leakage report in R2a |
| 8 | Payables, payments and employee spend | Supplier bills, approvals and ISO 20022 payment files; employee advances and expense claims; a portal for suppliers and employees | R2a (landed cost in R2c) |
| 9 | Tax and e-invoice evidence | VAT and withholding computed from the ledger; e-invoice documents checked, never issued | **R1** tax codes only; received e-documents in R2a; VAT return in R2b; KSA documents in R2c |
| 10 | Treasury and cash forecast | Cash position across accounts and a 13-week forecast with P10/P50/P90 bands | R2c |
| 11 | Profitability | Contribution margin per order, rolled up by channel, courier, SKU, region and payment method | R2c |
| 12 | Period close | A checklist with automated checks, accruals and a period lock the database enforces | R2b (R1 already has the database's closed-period guard, used by go-live) |
| 13 | Reporting and exports | Cockpit, COD money waterfall, cash-at-courier aging, statements of account, reconciliation status, trial balance; summarized journal export with a tie-out | **R1** subset; P&L, balance sheet, Zoho Books export and daily flash in R2b |

R3 added no module. It added the AI gateway with its two optional assists, the complete Proof page (benchmarks, detector
and forecast accuracy, eval status, tour matrix), the month-end rush, and the packaging of a hosted demo.

R1 delivered modules 1 to 7, the tax codes of module 9 and part of module 13; R2 delivered the rest. The platform
services are not counted among the 13: identity and access, approvals with segregation of duties, the audit log,
business calendars, the job queue and outbox, documents, the integrations hub with mock providers and the demo layer
arrive in R1; local accounts and step-up authentication in R2a; the audit hash chain in R2b; the AI gateway in R3.

### Size

Counted from the code at the R3 gate (28 December 2026), never estimated here. The plans come from `docs/PRODUCT.md`
section 10 and `docs/SPEC.md` section 14.

| Measure | Counted from | R1 | R1 to R3 |
|---|---|---|---|
| Tables | The migrated schema (`backend/target/artifacts/schema-inventory.json`, written by `SqlViewContractIT`; `flyway_schema_history` not counted) | 51 | **65**: 44 business (ledger 8, posting 1, tax 3, commerce 7, intake 4, settlement 3, banking 5, disputes 5, payables 4, close 2, treasury 1, profit 1), 19 platform (`public`), 2 AI. R2 added exactly the 12 tables of `docs/PRODUCT.md` 10.2, R3 its 2; plus 69 views |
| REST endpoints | Operations under `/api` in the OpenAPI document (`web/src/api/openapi.json`, identical to `backend/target/openapi.json`) | 102 | **159** REST operations (R3 added its 5), plus 2 SSE streams (`GET /api/events`, `GET /api/meta/sse-check`) |
| Screens | The router (`web/src/features/*/routes.tsx`) | 33 | **71** routed pages: 59 in the back-office shell, 5 in the portal, 3 public (landing, persona picker, Proof), 4 print views |

### Screens

Screenshots (1440x900) are taken by the tours themselves during a gate run, from a fresh sandbox, after each step's
assertions have passed (`MIZAN_SCREENSHOTS=<folder>` turns them on, `e2e/support/screenshots.ts`).

| Screen | Shows | File |
|---|---|---|
| Cockpit | Cash at banks, at couriers and in transit; the unexplained COD gap; claims near their deadline; approvals waiting | `docs/screenshots/cockpit.png` |
| COD money waterfall | Delivered COD, then fees, remitted, banked and unexplained, as bands that sum to the total | `docs/screenshots/waterfall.png` |
| Order money journey | A delivered order's journals and its open cash-at-courier item | `docs/screenshots/money-journey.png` |
| Template mapper | The hard Arabic layout mapped by hand, with the oracle that accepted it | `docs/screenshots/template-mapper.png` |
| Matching workbench | One bank credit matched to three remittances, drawn as connector lines | `docs/screenshots/matching-workbench.png` |
| Claim | Claim lines with amounts capped by the contract | `docs/screenshots/claim.png` |
| Evidence pack | The bilingual print view sent with a claim | `docs/screenshots/evidence-pack.png` |
| Go-live | Tie-outs per control account and per money account | `docs/screenshots/go-live.png` |
| Proof page | Invariant gauges, RLS coverage, test counts and the day-1 spikes | `docs/screenshots/proof.png` |
| Payment run (R2a) | Net payment per vendor with its withholding, and the vendor skipped for a pending bank change | `docs/screenshots/payment-run.png` |
| VAT return (R2b) | A filed return with its boxes, snapshot hash and tie-out to the ledger | `docs/screenshots/vat-return.png` |
| Period close (R2b) | The November checklist with its checks, after the close | `docs/screenshots/period-close.png` |
| Cash forecast (R2c) | 13 weeks with P10/P50/P90 bands and scheduled outflows | `docs/screenshots/treasury-forecast.png` |
| Profitability (R2c) | Contribution margin per courier and payment method | `docs/screenshots/profitability.png` |
| Template draft (R3) | Assist A's proposal in the mapper, badged as a hand-authored fixture | `docs/screenshots/ai-template-draft.png` |
| Match suggestions (R3) | Assist B's suggestions in the workbench, waiting for a person | `docs/screenshots/ai-match-suggestions.png` |
| AI trace (R3) | What was sent, checked and rejected in one run | `docs/screenshots/ai-trace.png` |
| Complete Proof page (R3) | Its top: the build stamp and the invariant gauges, seed and live sandbox; benchmarks, accuracy and AI status follow below | `docs/screenshots/proof-complete.png` |

![Cockpit: cash at banks, at couriers and in transit, and the unexplained COD gap](docs/screenshots/cockpit.png)
![COD money waterfall on the cockpit](docs/screenshots/waterfall.png)
![Order money journey](docs/screenshots/money-journey.png)
![Template mapper with the hard Arabic layout](docs/screenshots/template-mapper.png)
![Matching workbench: one credit, three remittances](docs/screenshots/matching-workbench.png)
![Claim with capped amounts](docs/screenshots/claim.png)
![Bilingual evidence pack](docs/screenshots/evidence-pack.png)
![Go-live tie-outs](docs/screenshots/go-live.png)
![Proof page](docs/screenshots/proof.png)
![Payment run with withholding and a skipped vendor](docs/screenshots/payment-run.png)
![VAT return, filed and tied to the ledger](docs/screenshots/vat-return.png)
![Period close checklist](docs/screenshots/period-close.png)
![13-week cash forecast](docs/screenshots/treasury-forecast.png)
![Contribution margin per courier and payment method](docs/screenshots/profitability.png)
![Template draft from a hand-authored fixture](docs/screenshots/ai-template-draft.png)
![Match suggestions waiting for a person](docs/screenshots/ai-match-suggestions.png)
![AI trace of one run](docs/screenshots/ai-trace.png)
![Complete Proof page](docs/screenshots/proof-complete.png)

## Hard problems

Each problem below states its invariant, the tests that try to break it, and the tile of the Proof page (`/proof`,
public) that shows the result. The Proof page renders only `web/public/proof/proof.json`, which
`scripts/proof-artifacts.sh` assembles from stamped test artifacts (commit or "uncommitted", date, OS, CPUs, memory,
Java and Node versions), plus the live invariant report of your own sandbox when you are signed in. Until the R1 gate
the page showed "No artifacts yet". The tests named here are the R1 exit tests of `docs/SPEC.md` section 8. The values
below come from the artifacts of the R3 gate (tests and tours of 28 December 2026, spikes and benchmarks of 24 December;
stamp "uncommitted", Windows 11 Pro, 20 CPUs, 31.4 GB, Java 25.0.4.1, Node 24.19.0), on a developer PC that
was also building two other projects.

| Proof tile | Artifact | Value |
|---|---|---|
| Invariant violations in the seed, per check | `invariants-seed.json` | 12 checks, 0 violations in each |
| Relations the app role can read: covered, exceptions, uncovered | `rls-coverage.json` | 130 covered, 2 documented exceptions, 0 uncovered (63 tables, 69 views readable) |
| Tests passed / total: backend unit, backend integration, web unit, Playwright tours | Surefire, Failsafe, vitest and Playwright reports | Backend unit 686/687 (1 skipped: `AuthorFixturesTest`, which only writes fixture files when asked to), backend integration 571/571 (both counts include the separately run spikes and the detector evaluation), web unit 342/342, Playwright 20/20 on Edge with AI off (e2e/tests and the five tours); the R3 tour on replayed fixtures 1/1 is in `tour-matrix.json` |
| Spike (a): set-based posting, target at least 5,000 postings/s | `spike-a-posting.json` | **1,360 postings/s: misses the target** (51,000 postings in 37.5 s, measured on a shared PC; not tuned yet) |
| Spike (b): seed build and clone, target at most 10 s per clone | `spike-b-seed-clone.json` | Clone 2.29 s (pass); seed build through the real services 321 s, 6,248 seed postings |
| Spike (c): the hard layout parses and passes the oracle | `spike-c-hard-layout.json` | 73 rows, 0 row errors, oracle VERIFIED by summary totals (pass); the automatic baseline fails, as planned |
| Spike (d): subset-sum at the candidate cap, target at most 200 ms per case and agreement with brute force | `spike-d-subset-sum.json` | 60 cases at cap 26: p50 1 ms, p95 2 ms, max 5 ms; brute force agrees on 400/400 (pass) |
| Month-end rush: 600 orders at once, targets 5 s numbering lag, 10 s audit-chain lag, zero invariant violations | `proof/bench/2026-12-24-dev.json` | 2,736 events in 102 s, worst lags 3 s and 7 s, 0 violations. No verdict: the machine was busy, and that run did not yet count failed jobs (`MonthEndRushIT` does) |
| Forecast error (WAPE) on the demo's short history, 11 backtests | same file | 68 % for week 1, 85 % for weeks 2-4, 100 % for weeks 5-13: not usable as evidence of accuracy |
| Benchmarks of `docs/PRODUCT.md` 8.4 | same file | 8 of 12 not measured by the bench harness, shown as missing (one of them, posting throughput, is spike (a) above) |

### 1. A double-entry ledger that Postgres enforces

Every screen, export and claim in Mizan is read from the ledger, so one unbalanced journal or one edited posting would
make every later number wrong. Checks in Java alone cannot stop a hand-written SQL fix, a concurrent writer or a future
module. ([ADR-001](docs/adr/001-the-invariant.md), [ADR-002](docs/adr/002-multi-currency-posting-model.md),
[ADR-003](docs/adr/003-open-items-derived-from-the-ledger.md),
[ADR-004](docs/adr/004-posting-rule-ast-and-generations.md))

- **Invariant.** Every journal sums to zero in the functional currency and in each transaction currency. Postings are
  never updated or deleted; corrections are reversals. Nothing posts into a CLOSED period. A business event has at most
  one live journal, and a journal is reversed at most once. An open item's balance never crosses zero, and control
  accounts accept only postings that carry an open-item key.
- **How.** A statement-level `AFTER INSERT` trigger on `ledger.posting` reads the transition table and rejects the whole
  statement unless every journal in it balances under both rules (SQLSTATE `MZ002`). A trigger refuses postings into a
  closed period (`MZ001`); `UNIQUE (business_event_id, generation)` and a trigger admit generation n+1 only after
  generation n is reversed (`MZ005`); `reverses_journal_id` is unique (`MZ006`); a `CHECK` on `open_item` stops a
  balance from crossing zero (`MZ003`). The API connects as `mizan_app`, which has no UPDATE or DELETE on postings, no
  DDL and no BYPASSRLS; migrations run as a separate owner role in a short-lived process. Postings are written by one
  set-based `INSERT ... SELECT FROM unnest(...)` whose data-modifying CTE also upserts the open items, keys sorted so
  that parallel posters do not deadlock. Each SQLSTATE becomes a problem+json type; the database's message never
  reaches the client.
- **Tests that try to break it.** Model-based ledger tests replay 1,000 seeded random sequences (post, reverse, repost
  by generation, late events into closed periods, USD and three-decimal KWD lines, a revaluation with its day-1
  reversal) against a reference ledger written in Java; a failure prints its seed. `LedgerInvariantsIT` drops the
  balance trigger in a scratch copy, inserts an unbalanced journal and requires `GET /api/invariants` to report it, so
  the gauges are known to turn red. `ConcurrencyIT` allocates to one open item from parallel virtual threads and
  requires that it is never over-cleared. The restore drill (`scripts/restore-drill.sh`) restores a dump into a scratch
  database and runs the same invariant report there.
- **Proof tile.** The invariant gauges, one per check of `ledger.fn_invariant_report()`, from the seed artifact and live
  for your own sandbox; spike (a) for the set-based posting rate.

### 2. Statement intake verified by an oracle, including a hard Arabic layout

Couriers and banks each send their own layout, and a parser that reads a file wrong produces numbers that look right.
The R1 tour's hard file is Nile Express's new statement layout: two-row merged Arabic headers, a summary sheet named
`ملخص`, Arabic-Indic digits in the amount columns, dates as `dd/mm/yyyy` text and negatives in parentheses.
([ADR-005](docs/adr/005-go-live-and-opening-balances.md) sends go-live files through the same pipeline.)

- **Invariant.** A parsed file is VERIFIED only when an oracle independent of its template agrees with it: the file's
  own footer or summary totals; else the bank credit plus the row count; else per-row identity on at least 99.5% of
  rows. A file that no oracle verifies is UNVERIFIED and is published only after a 5-row spot check signed by someone
  other than the template's author; a REJECTED file never posts. A template runs only on its own layout fingerprint and
  is suspended when a later file fails the oracle. A statement whose own footer disagrees with lines the bank confirms
  is kept apart from a wrong template: it is a courier error (DOES_NOT_FOOT) and posts nothing until the finance
  manager decides.
- **How.** XLSX is streamed through Apache POI's event API in two passes (merged regions, shared strings, 1900 and 1904
  dates); CSV handles byte-order marks, UTF-8 and Windows-1256; MT940 has its own parser. Imported text is canonicalized
  (NFKC, bidi marks and no-break spaces removed, Arabic-Indic digits mapped to ASCII, `٫` and `٬` read as decimal and
  thousands separators). Templates are written in a closed JSON DSL with no code and no free-form regex: column
  bindings, header rows, date format, digit set, sign convention (signed, debit and credit columns, parentheses,
  trailing minus) and the footer or summary locator. Uploads are capped at 25 MB, zip-bomb limits and XXE-safe parsers
  apply, and content is sniffed. A byte-identical re-upload is a no-op (SHA-256); a corrected re-issue with the same
  business key (counterparty, statement reference, period) becomes revision n+1 with a line diff, and only the
  difference posts.
- **Tests that try to break it.** Golden-file tests for the CSV, XLSX and MT940 parsers, and tests of the template DSL
  and of Arabic canonicalization. Spike (c) parses the hard layout through its mapped template to a golden output and
  requires the oracle to pass. The generator writes byte-identical files for the same seed, so the dedupe can be
  tested. In the R1 tour (step 6) the automatic baseline reads the same file, fails the oracle and is shown in red
  before the hand-mapped template passes; the planted legitimate COD edit, partial delivery and refusal fee must raise
  no exception, and the planted short collection and two fee overcharges must. Step 5 uploads a file twice and must be
  told it was already imported; step 7 posts a re-issue, and only its difference.
- **Proof tile.** Spike (c), pass or miss.

### 3. Bounded subset-sum matching with ambiguity detection

Nile Express pays several statements in one transfer with no reference. Finding which statements a credit pays is a
subset-sum problem, exponential in the worst case, and when two subsets fit, picking one is a guess that looks like a
proof. ([ADR-003](docs/adr/003-open-items-derived-from-the-ledger.md) for the open items it matches against.)

- **Invariant.** A match made by the rules is approved and posted without a person only when its solution is unique,
  within the contract's tolerance and below the entity's auto-approve ceiling, which is stored in the approval matrix.
  A second solution marks the case ambiguous and sends it to review. Every search stays within its candidate cap (about
  24 to 30 open items) and its time budget. Nothing is allocated beyond an open item's balance, and the person who
  proposes a match never approves it (`CHECK (approved_by <> proposed_by)` and the approval handler).
- **How.** The strategies run in order as a sealed pipeline: exact reference, normalized reference, amount and date
  tolerance in business days, bounded subset-sum, then fee-netted many-to-many. Subset-sum is meet-in-the-middle over
  the remittances in transit and provider payables in the credit's date window, followed by a search for a second
  solution. The review queue is a lease: a checker claims the next proposal with `FOR UPDATE SKIP LOCKED` and approves
  it with `If-Match`; an expired lease returns it to the queue. Each match records its strategy, rule version and actor.
- **Tests that try to break it.** Subset-sum against brute force on random small sets, ambiguity detection, and the
  time budget at the cap. The generator's self-checks prove by brute force that the seeded three-remittance credit has
  exactly one solution in its window and the ambiguous credit exactly two. `ConcurrencyIT` lets N approvers race for
  one match and requires exactly one to win. In the R1 tour (steps 8 and 9) one credit resolves to three remittances
  with connector lines, the ambiguous one waits, the proposer's Approve button is disabled, and the finance manager
  claims and approves from the queue with the keyboard.
- **Proof tile.** Spike (d): time per case at the cap, and agreement with brute force.

### 4. Isolation by tenant, entity and principal, with `security_invoker` views

Each demo visitor works in their own tenant, a tenant can hold several legal entities, and from R2a suppliers and
employees sign in to a portal. Two Postgres details make isolation easy to get wrong: permissive policies are combined
with OR, so a second permissive policy narrows nothing; and a view runs with its owner's rights unless told otherwise,
while the migration owner has BYPASSRLS. ([ADR-013](docs/adr/013-tenant-entity-and-portal-isolation.md))

- **Invariant.** A session reads only its tenant's rows; on entity-owned tables, only the rows of its entity scope; and
  nothing at all when its principal kind (staff, system or portal) is missing. This holds for every relation the app
  role can read, views included.
- **How.** At transaction begin, the transaction manager sets `app.tenant_id`, `app.entity_ids` and
  `app.principal_kind` in one transaction-local statement from the bound `TenantContext`; module code and tests never
  call `set_config` themselves. Every business table has the tenant policy with `FORCE ROW LEVEL SECURITY`;
  entity-owned tables add a RESTRICTIVE entity policy that fails closed; tables the portal can read (from R2a) add a
  RESTRICTIVE fence keyed on the principal kind. Every view is created `WITH (security_invoker = true)` and every
  contract function is SECURITY INVOKER. The few SECURITY DEFINER functions (sandbox cloning, the business clock, blob
  storage, tenant reads) fix their `search_path` and check the tenant explicitly. The API's role `mizan_app` is
  NOSUPERUSER and NOBYPASSRLS, and the tests run the application as that role.
- **Tests that try to break it.** `RowLevelSecurityIT` enumerates every relation `mizan_app` can select (tables,
  partitions, views, materialized views and foreign tables, in every schema) and checks forced RLS and the tenant
  policy on tables, the entity policy wherever `entity_id` exists, `security_invoker` on views, and that no
  materialized view is readable. Then, bound to a fresh tenant while other tenants' rows exist, it requires zero rows
  from every relation. Exceptions are listed in the test, each with its reason. `EntityIsolationIT` reads across two
  entities of one tenant and must get zero rows; `PrincipalIsolationIT` runs staff, portal, system and principal-less
  sessions against an entity table and a fenced table.
- **Proof tile.** RLS coverage from `rls-coverage.json`: readable relations by kind, covered, exceptions with their
  reasons, and the uncovered list, which must be empty.

### 5. Sandbox cloning with a dedicated role

"Open the demo" gives each visitor a private copy of the seed company: its ledger, statements and documents. Cloning
reads and writes across tenants, which is what the isolation above forbids, so it must not become a way around it for
request threads, and it must not switch off the ledger's guards. ([ADR-008](docs/adr/008-demo-session-and-clock.md),
[ADR-009](docs/adr/009-sandbox-cloning.md), [ADR-010](docs/adr/010-documents-and-blob-dedupe.md))

- **Invariant.** Only the sandbox-pool job can clone or delete a tenant; request threads cannot. A clone passes the same
  database guards as live posting, with no trigger disabled, and every sandbox starts from a seed that passed the
  invariant report.
- **How.** `platform_clone_tenant` and `platform_delete_tenant` are SECURITY DEFINER functions with EXECUTE granted
  only to `mizan_cloner`, which the pool job uses through its own DataSource; request threads connect as `mizan_app`
  and can only claim a WARM sandbox (`SKIP LOCKED`). Each module registers its copy SQL as ordered clone steps. The
  ledger's steps insert the periods as OPEN, then the journals, then the postings in one `INSERT ... SELECT` (so the
  statement-level balance trigger sees whole journals), then the open items and period balances, and finally restore
  each period's status. Ids are remapped deterministically with `remap_id(old, target)`, so foreign keys stay
  consistent without a mapping table. Documents are copied as rows; their bytes are stored once, keyed by SHA-256. The
  seed is built once through the real services (webhooks, intake, posting), checked with the invariant report and
  frozen; the pool keeps three WARM sandboxes.
- **Tests that try to break it.** `RequestThreadsCannotCloneIT` calls the clone functions as the app role and requires
  "permission denied". `TenantCloneIT` compares the row counts of every tenant table between the seed and a clone.
  Spike (b) builds the seed and times a clone under compose's 768 MB Postgres limit. The R1 tour ends by resetting the
  demo and requires the seed's values and business date in the fresh sandbox.
- **Proof tile.** Spike (b), clone time; the live invariant gauges of your own sandbox.

### 6. Gapless journal numbers, assigned after commit

Auditors expect gapless journal numbers per entity and year. A counter inside the posting transaction would make every
poster wait for one row and would still leave a gap whenever a transaction rolls back.
([ADR-011](docs/adr/011-journal-numbering.md))

- **Invariant.** Journal numbers (`{entityCode}-{yyyy}-{seq:6}`, for example `EG01-2026-000001`) are gapless per entity
  and year and never change once set (`MZ008`), and posting never waits for a number.
- **How.** Journals are inserted without a number. After commit, a single runner (`ledger.number-journals`, one
  deduplicated job per entity) takes a per-entity Postgres advisory lock and numbers the unnumbered journals in
  `(created_at, id)` order, through the one function allowed to write the number columns. A rolled-back transaction
  never took a number, so it leaves no gap. Screens show "numbering..." for the moment in between.
- **Tests that try to break it.** `ConcurrencyIT` runs parallel posting workers on virtual threads and requires gapless
  numbers once the numbering job has run. The invariant report checks gaplessness per entity and year on the seed and
  on every sandbox.
- **Proof tile.** The invariant gauge for gapless numbering. The month-end rush on the Proof page measures the
  numbering lag under load.

## Architecture

- One Spring Boot 4.2 application on Java 25: a modular monolith whose module boundaries Spring Modulith verifies
  (`ApplicationModules.verify()`).
- One Postgres 17 database. The platform lives in schema `public`; each business module owns one schema (`ledger`,
  `posting`, `tax`, `commerce`, `intake`, `settlement`, `banking`, `disputes`, `reporting`) and publishes read-only
  `v_*` views as its SQL API.
- One Vite, React 19 and TypeScript project: the landing page `/`, the back office `/app`, the Proof page `/proof`
  and the portal `/portal`. nginx serves it and proxies `/api/` on the same origin.
- Compose runs exactly `db`, `api` and `web`. Postgres also carries the job queue (`FOR UPDATE SKIP LOCKED`), the
  business-event inbox, the documents and the locks; the store, the courier feed and email are in-process mocks.

```mermaid
flowchart LR
  subgraph web["web: nginx + SPA"]
    BO["Back office /app"]
    PO["Portal /portal"]
    LP["Landing / and Proof /proof"]
  end
  subgraph api["api: Spring Boot modular monolith"]
    PL["platform"]
    CO["commerce"]
    IN["intake"]
    SE["settlement"]
    BA["banking"]
    DI["disputes"]
    PR["postingrules"]
    LE["ledger"]
    RE["reporting"]
    SD["seed"]
    CO --> LE
    IN -->|"StatementPublished jobs"| SE & BA & DI & LE
    SE -->|"raise exceptions"| DI
    SE --> LE
    BA --> LE
    DI --> LE
    PR --> LE
    RE -.->|"v_* views"| LE & CO & IN & SE & BA & DI
    SD --> CO & IN & LE & SE & BA & DI
  end
  web -->|"/api, same origin: cookie JWT + CSRF, SSE"| api
  api --> db[("Postgres 17: RLS by tenant, entity and principal")]
```

Every module uses `platform` (those edges are not drawn). Modules talk to each other in four ways only
(`docs/SPEC.md` section 4.1): reads of another module's `v_*` views and `fn_*` functions; jobs enqueued in the caller's
transaction; `BusinessEvents.submit`, the one cross-module command, which inserts a business event into the ledger's
inbox inside the producer's transaction; and platform SPIs (webhook processors, approval handlers, clock listeners). A
module never injects another business module's Spring bean, so every hand-off survives a crash, and the posting worker
turns each event into exactly one live journal. The full structure is in [docs/SPEC.md](docs/SPEC.md), behaviour in
[docs/PRODUCT.md](docs/PRODUCT.md), and the design system in [docs/spec/design.md](docs/spec/design.md).

### Decisions

| ADR | Decides | Release |
|---|---|---|
| [001 The invariant lives in the database](docs/adr/001-the-invariant.md) | Balance, append-only postings, closed periods and one live journal per event are enforced by Postgres | R1 |
| [002 Multi-currency posting model](docs/adr/002-multi-currency-posting-model.md) | Two balance rules per journal; a trading account per currency; functional-only lines only for FX kinds | R1 model |
| [003 Open items are derived from the ledger](docs/adr/003-open-items-derived-from-the-ledger.md) | Open items are maintained in the posting statement and never cross zero | R1 |
| [004 Posting rules as a typed AST, with generations](docs/adr/004-posting-rule-ast-and-generations.md) | A sealed-interface AST without scripting; exactly-once posting with audited reposts | R1 |
| [005 Go-live and opening balances](docs/adr/005-go-live-and-opening-balances.md) | Cut-over date, go-live files through intake, tie-outs that block posting, the OPENING ruleset | R1 |
| [006 Module schemas and SQL contracts](docs/adr/006-module-schemas-and-sql-contracts.md) | One schema per module; other modules read only its `v_*` views; writes go through the owner | R1 |
| [007 A transactional event inbox instead of the Modulith registry](docs/adr/007-event-inbox-without-the-modulith-registry.md) | Producers insert business events in their own transaction; a SKIP LOCKED worker posts them | R1 |
| [008 Demo sessions and the business clock](docs/adr/008-demo-session-and-clock.md) | One sandbox per demo session; a business date per tenant; advancing it by business days | R1 |
| [009 Sandbox cloning](docs/adr/009-sandbox-cloning.md) | A dedicated cloner role, ordered clone steps with no relaxed trigger, deterministic id remapping | R1 |
| [010 Documents in Postgres, bytes deduplicated by SHA-256](docs/adr/010-documents-and-blob-dedupe.md) | A blob table that is readable only through an RLS-checked document row | R1 |
| [011 Gapless journal numbers assigned after commit](docs/adr/011-journal-numbering.md) | A single runner per entity under an advisory lock numbers journals after commit | R1 |
| [012 Entity modes and module flags](docs/adr/012-entity-modes-and-module-flags.md) | Finance-ops or Books mode per legal entity; Books-only endpoints answer 404 in Finance-ops mode | R1 |
| [013 Tenant, entity and portal isolation in Postgres](docs/adr/013-tenant-entity-and-portal-isolation.md) | Three settings per transaction, RESTRICTIVE entity and portal policies, `security_invoker` views | R1 (portal tables in R2a) |
| [014 The AI switch and the tenant flag](docs/adr/014-ai-switch-and-tenant-flag.md) | `app.ai.mode` with an `off` value, a tenant flag, and `data-ai-control` on every AI control | R1 contract, R3 features |
| [015 Auth modes, demo and prod](docs/adr/015-auth-modes.md) | Persona logins exist only in `demo`; `prod` fails to start if they are enabled | R1 |
| [016 Who may move money, and how much](docs/adr/016-payment-controls.md) | Preparer, approver and releaser differ; caps and approval levels in the functional currency; payee fields are controls | R2 |
| [017 Local accounts and one-time secrets](docs/adr/017-local-accounts-and-one-time-secrets.md) | PBKDF2 passwords and TOTP; an invitation link never enters the outbox | R2 |
| [018 Discounts, prepayments and foreign bills in a payment run](docs/adr/018-settling-bills-in-a-run.md) | Allocations are gross of the discount; prepayments are netted; an exchange difference without trading legs | R2 |
| [019 AI cost and budgets](docs/adr/019-ai-cost-and-budgets.md) | A call of unknown cost is shown as unknown and charged to the budget at an upper bound | R3 |
| [020 Long calls in jobs](docs/adr/020-long-calls-in-jobs.md) | Slow jobs have their own lease; a model call is never repeated after a crash | R3 |
| [021 What leaves for the model](docs/adr/021-what-leaves-for-the-model.md) | Masking by content, known references, and what a quote must prove | R3 |

## Run it locally

You need Docker Desktop (or Docker Engine with Compose v2) and about 2.5 GB of free memory: compose caps the API at
1536 MB, Postgres at 768 MB and nginx at 128 MB. Java and Node are needed only for development; the image builds
compile everything.

```bash
docker compose -p mizan up --build
```

Open http://localhost:3002 and choose **Open the demo**. The first start builds the images, migrates the database,
builds the seed company through the real services, checks it with the invariant report, freezes it and starts cloning a
pool of three sandboxes. The API reports ready, and nginx starts, once the seed is frozen and at least one sandbox is
warm. First boot to ready from `docker compose down -v`: 1m43s at the R1 gate; 4m46s at the R2 gate, because the R2
story is also built through the real API; 5m03s at the R3 gate. The target of 3 minutes is missed. The gate waits
15 minutes by default (`READY_TIMEOUT_S=900`); this gate ran with 1500.

| Host port | Service | Notes |
|---|---|---|
| 3002 | `web`: nginx and the SPA | Serves `/`, `/app` and `/proof` and proxies `/api/` on the same origin, so cookies, CSRF and SSE need no CORS. The OpenAPI document is at `/api/openapi`, Swagger UI at `/api/docs` |
| 8082 | `api`: Spring Boot | Bound to 127.0.0.1; for the Vite dev server and local tools |
| 5434 | `db`: Postgres 17 | Bound to 127.0.0.1; for local tools. Port 5432 is left to a native Postgres |
| 5174 | Vite dev server (optional) | `npm run dev` in `web/`; proxies `/api` to port 8082 |

**Personas.** The landing page and the persona switcher in the header offer one-click logins; there are no passwords
in the demo. Switching persona keeps your sandbox, so what one persona did is there for the next.

| Persona | Person (fictional) | In the demo |
|---|---|---|
| `accountant` | Nadia Helmy | Prepares go-live (tie-outs, submit), uploads files, proposes matches, enters bills, proposes payment runs, runs exports |
| `finance_manager` | Tarek Mansour | Approves go-live, matches, write-offs and statement revisions; decides statements that do not foot; manages contracts, bank rules and money accounts |
| `analyst` | Amir Saleh, finance-ops analyst | Imports statements, maps new layouts, proposes and checks matches, raises claims, records courier answers, requests write-offs but cannot approve them |
| `owner` | Laila Farouk, founder and CFO | Reads everything; gives the final approval above thresholds; approves role grants that carry money permissions |
| `treasurer` | Rania Gaber | Manages money accounts and the cash box, generates and releases payment files, reads the cash forecast |
| `auditor` | Hossam Fikry, external auditor | Read-only, with a time-boxed grant (2026-11-01 to 2027-06-30); reads the audit log and runs exports |
| `admin` | Dina Wahba, tenant admin | Users, connectors and calendars; advances the business clock; can never approve anything |
| `employee`, `supplier` | Youssef Kamel; Mahmoud Ezz of Delta Packaging | Portal personas: advances and expense claims; bills, payments, statement of account and bank details |

**Business date and clock.** Every sandbox starts on Wednesday 2 December 2026, two business days after the last
seeded month (Egypt's weekend is Friday and Saturday). Business logic reads this date, never the machine's clock: Java
through `AppClock.today()`, SQL through the `:today` parameter, and `SqlContractTest` fails on `now()` or
`current_date` in business SQL. The seed's values, the tours and the screenshots are therefore the same on any day. The
header shows the date with a "Simulated data" badge. Signed in as `admin`, you can move your sandbox forward by 1 to 30
business days, which runs the work that waits on dates (claim expiry, escalation, overdue detection). **Reset demo**
replaces your sandbox with a fresh copy of the seed, date included.

**Switches.** Compose sets the first two; `GET /api/meta/ai` and `GET /api/meta/auth` report them.

| Variable | Compose default | Meaning |
|---|---|---|
| `APP_AI_MODE` | `off` | `off`: no AI route or bean exists. `mock`: the two assists replay bundled fixtures, no key, no network ([ADR-014](docs/adr/014-ai-switch-and-tenant-flag.md)). `live` is not for compose, which passes no model credential |
| `APP_AUTH_MODE` | `demo` | `demo`: one-click persona logins on sandboxes. `prod`: persona and demo routes are not registered (404), and startup fails if persona logins are enabled. `prod` has local accounts with a password and TOTP instead ([ADR-015](docs/adr/015-auth-modes.md), [ADR-017](docs/adr/017-local-accounts-and-one-time-secrets.md)) |
| `MIZAN_OUTBOX_SPOOL_DIR` | not set | `prod` only: the server directory that receives invitation mails with their link (default `{java.io.tmpdir}/mizan-outbox`). Not passed by the demo compose file |
| `MIZAN_JWT_SECRET` | blank | Session-cookie signing key of 32 bytes or more, for example from `openssl rand -base64 48` in an uncommitted `.env`. Blank means a random key per start, so every restart signs everybody out |
| `MIZAN_COOKIE_SECURE` | `auto` | Secure attribute of the session and CSRF cookies: `auto`, `always` (behind HTTPS) or `never` |

Every credential in `compose.yaml` is a local demo value and is labeled as one there; a real deployment injects its
own.

**Stop, wipe and gate.**

```bash
docker compose -p mizan down       # stop; the database volume is kept
docker compose -p mizan down -v    # stop and delete the database volume; the next start rebuilds the seed
bash scripts/demo-gate.sh          # the release gate: down -v, up --build, wait for health, Playwright tours on Edge
PW_PROJECT=chromium bash scripts/demo-gate.sh   # the same gate with Playwright's Chromium, as in CI
```

The gate deletes the stack's database volume first. It needs Node 24 for Playwright and, locally, Microsoft Edge; on
Windows, run it from Git Bash or WSL.

**Development.** Backend: JDK 25 and the Maven wrapper in `backend/`; `./mvnw verify` runs the unit tests and the
integration tests, which start their own Postgres through Testcontainers (Docker must be running). Web: Node 24; in
`web/`, `npm ci` and then `npm run dev` (http://localhost:5174, with `/api` proxied to the API on port 8082).
Generated API types: [web/src/api/README.md](web/src/api/README.md).

## Optional AI assists

Two, both off by default (`APP_AI_MODE=off`), each beside a manual path that works from R1. No Mizan workflow depends on
AI: the gate runs all five tours with AI off and requires that `GET /api/meta/ai` answers `{"mode":"off"}`, that no
screen has an element marked `data-ai-control`, and that the AI tables stay empty. Try the assists with
`APP_AI_MODE=mock docker compose -p mizan up --build`.

**What has not been done:** the live adapter exists and is tested against a local fake server only. It has never called
a model. The demo's fixtures are hand-written and say so on every badge; there are no eval results
([eval/README.md](eval/README.md)).

| Assist | What it does | Manual path (R1) | How it is kept honest |
|---|---|---|---|
| A. Draft a statement template for a never-seen layout | Sends the headers, at most 20 masked sample rows and the footer or summary region; gets back a template in the closed DSL (a column map and enums, no code) | The template mapper: the analyst picks each column's field, the date format, digit set, sign convention and footer region | Personal data is masked by cell content before the call; every mapped header and sample value must re-parse from the masked copy; the same oracle hierarchy must accept the template; a person activates it, and from then on it runs with zero AI calls. Equivalence with the hand-mapped template is one SHA-256 over the canonical statement lines |
| B. Suggest matches for reconciliation leftovers | For up to 25 leftover bank lines, picks candidates from a closed set built in SQL and quotes the narration text that links them (a batch named in an Arabic narration, a payer alias) | The workbench's candidate finder, over the same SQL candidate sets | The model returns candidate ids, a match type from a two-value enum and verbatim quotes, never amounts; Java recomputes the amounts and checks every quote against the source; only a different user can approve. It is disabled by default in `application.yaml` until a held-out live eval shows more coverage at equal or better precision than a deterministic rule, which covers 48/60 held-out items at 48/48 precision; that eval has not been run. Compose enables it for the replay |

**Switch.** Two keys ([ADR-014](docs/adr/014-ai-switch-and-tenant-flag.md)): the deployment's `app.ai.mode` (`auto`,
`live`, `mock` or `off`, the default) and the
tenant's `ai_enabled` flag, which defaults to false and is set, with an audit entry, by the tenant admin. With `off`, no
AI bean or route exists (AI endpoints answer 404), no fixture is replayed and no `ai_call` row can be written. With the
mode on and the tenant flag off, AI endpoints answer 409 `ai-disabled` and no AI control is rendered.

**Honesty.** In `mock` mode, seeded inputs replay recorded or hand-authored fixtures, shown with a badge; unseen inputs
fall back to the manual path, badged "Offline baseline". Each call writes an `ai_call` row with its tokens and cost,
against a monthly budget per tenant; a call of unknown cost is shown as unknown and charged at an upper bound
([ADR-019](docs/adr/019-ai-cost-and-budgets.md)). An architecture test keeps the AI gateway out of every module except the two
feature services, and no model output reaches the ledger, a match, a template or a claim without a deterministic
validator and a person's action. Evals run on frozen held-out generator splits and are reported as k/n with Wilson 95%
bounds, stamped with commit, model, effort, date and hardware. The R3 gate reruns every earlier tour with AI off and
asserts zero `ai_call` rows and no `data-ai-control` element.

## Shared plumbing

Mizan is one of three projects in a portfolio that share one stack and one set of conventions; the other two are Sanf
(order-to-cash for wholesale distributors) and Tasyeer (field-service operations). All three run Java 25 and Spring
Boot 4.2 as a Spring Modulith modular monolith, Postgres 17 with Flyway, and a Vite, React 19, TypeScript and Tailwind
front end, in a compose file with only `db`, `api` and `web`, where Postgres also carries the queues, outbox, search
and locks. They share tenant isolation with forced RLS from the first migration and separate owner and app roles;
one-click persona logins on sandbox tenants cloned from a seed, behind a cookie JWT with CSRF on one origin;
Server-Sent Events; a demo clock and a "Reset demo" button; the `app.ai.mode` and `app.auth.mode` switches under the
same names; and the rule that every published number comes from a stamped script or test artifact. Mizan's platform
foundation is ported from Sanf's instead of being designed a second time. These conventions are written down in
`PORTFOLIO.md`, which lives in the portfolio's shared folder next to the project folders, not in this repository.

## Business

[docs/BUSINESS.md](docs/BUSINESS.md) is the business case: the problem (deductions nobody checks, cash that never
arrives, no proof of what couriers owe), the buyer to test first (the finance team of a direct-to-consumer brand in
Egypt, then Saudi Arabia, that ships with several couriers or an aggregator), what Mizan does for them, where courier
tools, payout connectors and regional accounting suites stop (with sources), business-model and go-to-market
hypotheses, and a validation plan of human-only tasks: interviews, anonymized real statement layouts and one pilot per
country. What only the owner can do is listed in [docs/HUMAN_TASKS.md](docs/HUMAN_TASKS.md). Everything in the business
case about customers, market and pricing is an assumption to test. There are no customers,
testimonials, traction claims or published prices.

## How this was built

- **Contract first.** [docs/PRODUCT.md](docs/PRODUCT.md) (v2) decides behaviour, scope and the release plan. It was
  revised after a review round with three lenses (a Java hiring manager, a COD merchant's finance buyer, and an
  AI-balance and feasibility critic), and its review log lists every finding with its decision.
  [docs/SPEC.md](docs/SPEC.md) then fixed the structure before any module code: packages, one Postgres schema and
  Flyway range per module, the `v_*` views of the SQL contract, the business events and job payloads between modules,
  the endpoints, the seed story and the R1 tour. The backend's OpenAPI document is the web app's contract and its
  TypeScript types are generated from it; while the R1 contract still moves, some screens type their payloads by hand,
  and the gate requires a regeneration with no diff.
- **Parallel lanes.** After the platform foundation, ported from Sanf, R1 was built in parallel lanes
  ([docs/spec/lanes.md](docs/spec/lanes.md)). Each lane owns one module end to end (its Java
  package, migration range, resources and web feature folder), works in its own copy of the backend, and copies its
  paths back only when they compile and its tests pass. Shared files (the pom, application configuration, platform
  code, the web shell and kit) change only in the platform lane, the design lane or the integration phase. This README
  was drafted by one of those lanes.
- **Boundaries are tests.** `ApplicationModules.verify()` fails on a forbidden Java dependency between modules;
  `SqlContractTest` fails on SQL that reads another module's base table or calls `now()` in business SQL;
  `RowLevelSecurityIT` fails on any readable relation without its policies.
- **Gates per release.** A release or milestone is done when `scripts/demo-gate.sh` passes from a clean state and the
  gate's checklist holds: the tour is green, the invariant report is zero, RLS coverage is complete, regenerated API
  types show no diff, the README's numbers and screenshots are regenerated from artifacts, and decisions have ADRs. The
  numbers in this README come from the gate's artifacts, not from the agents' reports. No R2 work starts before the R1
  gate is green.

## Limitations

- **AI is unproven.** No live model has been called and no eval has been run (see above). Whether assist B beats a plain
  rule is undecided.
- **Masking has limits.** With `live` AI, a person's name in free text without a phone or account number is not recognized
  and would be sent ([SECURITY.md](SECURITY.md), known gaps).
- **CI does not judge speed.** GitHub Actions runs every test and the gate on Chromium. Errors in the month-end rush fail
  it, but its lag targets are only reported there: one early run measured a 6 s numbering lag against the 5 s target on
  a shared runner. The local gate stays strict. The Proof stamps still say "uncommitted": they predate the first commit.
- **No scale benchmark.** The 600,000-order data set was not built. Benchmarks run on the demo seed, on a machine shared
  with other builds; what was not measured reads "missing" on the Proof page. Forecast accuracy on the demo's short
  history is poor and is shown as measured.
- **One detector repeats itself.** On the held-out set DELIVERED_NOT_REMITTED also flags the open rest of parcels that
  another exception already names: precision 15/44, the other six types 100 % (`detector-eval.json`).
- **Not a certified tax or payment product.** The VAT return is computed and locked in Mizan; a person files it. The
  pain.001 file is validated against a hand-written subset of the schema, not the official XSD, and no bank has accepted
  one. Withholding, VAT and payroll rates are seed data to verify per client.
- **Foreign currency needs rates.** Without a recorded SPOT rate an approval takes every level, and an outflow is left out
  of the forecast and listed in the run's inputs instead.
- **Invitations are handed over by an operator.** Mizan sends no real mail; in `prod` the link is in a file on the server
  (ADR-017). No tour and no integration test walks a full invitation and first login in `prod`.
- **Simulated data.** One fictional merchant with fictional couriers, banks and people, produced by a seeded generator;
  every screen's header says "Simulated data". Recovered amounts and overcharges in the demo say nothing about real
  leakage. The statement layouts are generated: no real merchant's files have been collected yet, which is a human task
  listed in `docs/BUSINESS.md`.
- **Mock connectors.** The Shopify-shaped store and the courier feed are in-process mocks that replay generator data as
  signed webhooks. There are no live bank, courier, store, gateway or tax-authority connections, and emails go to a
  simulated outbox. Mizan never moves money, issues e-invoices or files returns.
- **Data to verify.** Egyptian public holidays (the lunar dates are estimates), tax codes and contract terms are seed
  data marked "verify per client".
- **Interface and access.** The back office is in English with Arabic data; there is no Arabic UI yet, though print
  views render Arabic. The API runs as a single instance, with in-process rate limits. The controls described in
  [SECURITY.md](SECURITY.md) are not certified.
- **Measurements.** Spikes and benchmarks run on one shared Windows developer PC and are stamped with its hardware.
  Spike (a), set-based posting, misses its 5,000 postings/s target (1,360/s at the R3 gate, 1,442/s at the R1 gate; not tuned). The local gate runs
  on Edge, the CI gate on Chromium. TypeScript strict mode is off in the web app. There is no
  hosted demo yet.
- **Deliberate deviations from `docs/PRODUCT.md`** (`docs/SPEC.md` section 14). The seed volumes are the SPEC's
  plan; spike (b) counted 4,844 postings in the built seed.

| PRODUCT.md says | This build does | Why |
|---|---|---|
| R1 seed: 4 months, about 6k orders, about 90 statements, about 40k postings | November posted (about 900 orders), August to October reference-only orders open at cut-over, about 15 statements, about 6-10k postings | The R1 tour starts at go-live (step 2), so nothing before the cut-over can be posted; the generator still renders all four months of files for benchmarks |
| Clone ids remapped with UUIDv5 | `md5(old \|\| target)` cast to uuid (a name-based, UUIDv3-style remap) | Postgres has no built-in SHA-1 uuid function; determinism is what the design needs |
| Table inventory R1 = 45 | 51 (33 business, 18 platform): per-line results owned by the module that computes them (`settlement.settlement_line`, `banking.bank_line`, `disputes.claim_line`, `commerce.shipment_line`), the clone registry `public.tenant_clone_step` and the portal-fence registry `public.platform_portal_table` | Storing a per-line result in another module's rows would cross the module boundary; the registries let each module register its own clone steps and fenced tables |
| `work_item` carries external side effects only | It also carries one wake-up item per tenant for the posting worker (`ledger.post-events`, enqueued once) | Reuses the proven cross-tenant claim of the job queue instead of a second poller that would need cross-tenant reads |
| Endpoint budget R1 about 81 | 102 REST operations plus 2 SSE streams, counted from the OpenAPI file | Kept one endpoint per command; the extra ones are the demo files, the claim lease and the business-event view |
| R2: 12 new tables; R3: 2 | Exactly 12 and 2, so 65 in all (the 59 of PRODUCT 10.2 plus the 6 extra tables of R1 above) | The budget is a ceiling |
| Passwords hashed with Argon2id | PBKDF2-HMAC-SHA256 with a format prefix (ADR-017) | No new cryptography dependency |
| Invitations through the outbox | The outbox shows the mail without its link; the link goes to a spool directory (ADR-017) | Everybody in the back office can read the outbox |
