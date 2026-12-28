# Mizan (ميزان): product definition, v2

> **Status.** v2, revised 2026-12-14 after three independent reviews (a Java hiring manager, a domain buyer, and an AI-balance and feasibility critic). Every finding is answered in the review log at the end. v1 (AI-centric) is archived unchanged at `docs/archive/PRODUCT-v1-ai-centric.md`. Its strongest parts (the DB-enforced ledger, oracle-verified statement onboarding, bounded subset-sum matching, dispute packs) are modules of a larger platform here. `docs/SPEC.md` and `docs/BUSINESS.md` are derived from this file. The shared rules in `D:/Freelance/_shared/` (PORTFOLIO.md, AI_GATEWAY_SPEC.md, STACK_NOTES.md) still apply.
>
> **Proposed changes to the shared rules** (for the orchestrator; agents never edit `_shared/`):
> 1. AI_GATEWAY_SPEC section 3: add the mode `off` and a per-tenant AI flag (section 5.3).
> 2. PORTFOLIO section 5.3: for this repo, the R1 exit criteria (section 11) replace "P0 = the 60-second demo path in mock mode + the Proof page". A minimal Proof page ships at the R1 gate; the complete one arrives in R3.
> 3. PORTFOLIO section 1, Mizan row. One-liner: "The finance back office for cash-on-delivery commerce". Backend signature: unchanged. AI pattern: "Two optional assists, each with a manual path: a statement-template draft checked by an oracle of independent totals, and match suggestions from a closed candidate set."
> 4. PORTFOLIO section 5.5 (README order): "how the AI is kept honest" becomes a "Smart features (optional AI)" subsection after the architecture. The three README proof numbers are deterministic: invariant violations, ingestion throughput and auto-match rate.
>
> **Honesty conventions.** "Assumption" marks a product guess (segments, data volumes, generator parameters). Performance numbers are targets until a script measures them. Regulatory and competitor facts cite a source listed in section 13, read on 2026-12-14, in brackets, for example [T1]. A source marked * could not be read in full that day, so its facts come from search-result extracts. Every company in the seed data is fictional, and every external provider in the demo is a labeled mock.

## 1. One-liner and positioning

**One-liner.** Mizan is the finance back office for e-commerce brands in Egypt and Saudi Arabia that sell cash on delivery (COD) and online. It books every order, courier remittance, platform and gateway payout, supplier bill and employee expense into a double-entry ledger. It verifies what couriers charged and returned, recovers what they still owe, proves cash against the bank, pays suppliers under maker-checker control, and closes the month.

**README subtitle.** Finance operations and accounting for cash-on-delivery commerce: audit couriers, recover leaks, pay suppliers, close the month.

**Why COD makes finance hard.** The pain is less the wait for cash than what arrives with it:
- **Fees, statuses and returns that nobody checks.** Each remittance deducts shipping, COD, return and weight fees and the VAT on them. Parcels delivered but never paid, returns charged as deliveries, wrong weight bands, refusal fees and edited COD amounts hide in thousands of lines, while the accounting system sees one deposit.
- **Every provider has its own layout and its own money path.** Courier statements arrive in their own layouts, often with Arabic headers and Arabic-Indic digits. Some couriers run a merchant wallet: collected cash is credited daily, fees are deducted as separate transactions, and cash-outs follow a schedule [T14]. A store platform can collect the COD itself and pay the merchant twice a week [SA1]. Marketplaces net their fees and can end a week with a negative balance [N1*]. Card gateways add payouts, refunds and chargebacks.
- **Float time is shrinking but has not gone away.** Bosta and the aggregator Fincart both advertise next-day COD transfers [B1, F1]. Faster money makes the audit more important, not less: a shorter cycle leaves less time to catch a short payment before the next one arrives.

**Who runs their business on it.** This target segment is an assumption that BUSINESS.md must test.
- The finance team of a D2C brand or multi-channel merchant in Egypt or Saudi Arabia: a founder or CFO, a finance manager, and one to a few accountants and finance-ops analysts. They sell on their own store (Shopify-type or Salla-type platforms) and sometimes on a marketplace, ship with several couriers, an aggregator or their own riders, and get paid through COD remittances, platform wallets, card gateways and marketplace statements.
- Employees who spend company cash, and suppliers who want to see their bills, payments and statement of account, use the portal.
- Bookkeeping firms that serve many merchants are not a v2 segment (section 14).

**Two ways to use it.** Each legal entity runs in one of two modes, enforced as module flags. A disabled module hides its screens, its endpoints return 404, and a test proves it.

| Mode | Modules | What the merchant keeps elsewhere |
|---|---|---|
| Finance-ops | Ledger, Posting rules, Commerce sync, Statement intake, Settlements, Banking, Disputes, Treasury, Profitability, Reporting and exports, and the period lock | The general books (Zoho Books, Qoyod, Odoo or an accountant's system). Mizan exports summarized journals per remittance, payout or day, and a per-period tie-out proves that the exported control-account totals equal Mizan's balances. Bank lines that do not belong to a provider are categorized "booked in the system of record" and never exported |
| Books | All 13 modules | Payroll calculation, fixed-asset registers and stock operations. Depreciation runs as recurring journals; payroll and stock snapshots are imported |

R1 delivers Finance-ops mode; its Treasury and Profitability modules join in R2c. R2 adds Books mode.

**What it replaces.**

| Today | In Mizan |
|---|---|
| Courier statements reconciled in Excel with VLOOKUPs; unexplained gaps written off at month end | Verified statement intake, AWB-level matching, a fee audit against the contract, and exceptions that carry amounts |
| Courier disputes and the founder's approvals in WhatsApp and email threads | Claims with evidence packs, claim windows and liability caps; courier answers imported as files; one approvals inbox with an audit trail |
| Paper petty-cash vouchers and custody (عهدة) notebooks | Cash advances and expense claims with receipt photos, cash-box counts and approvals |
| An accounting suite or legacy ERP that sees one deposit per courier and nothing about orders, fees or VAT on fees | An order-level subledger and posting rules. In Finance-ops mode, Mizan exports summarized journals to the existing books |
| Month-end from memory | A close checklist with automated checks, accruals, late-posting rules and period locks that the database enforces |
| A cash forecast in a spreadsheet | A 13-week forecast built from open items, observed remittance lags, approved bills and payroll |

**Positioning.**
- **Courier and aggregator tools** offer pieces of the job. ClickPost tracks remittances per AWB and runs a recovery workflow for non-remitted orders [C1]. Fincart advertises "accurate and fast cash reconciliation" across 25+ courier partners [F1]. Wasooli matches Pakistani courier payment files to Shopify orders, flags short payments, and costs $9.99 a month [WS1]. Statement-to-order matching alone is a commodity.
- **Payout connectors** (A2X, Synder, Link My Books) summarize marketplace and gateway payouts into QuickBooks or Xero [A1, S1, L1]. The pages reviewed do not mention COD courier statements, fee audits, supplier payments or month-end close.
- **Regional accounting suites** (Zoho Books, Qoyod, Wafeq, Daftra, Odoo with its Egypt localization) cover the ledger, VAT and ETA or ZATCA e-invoicing [Z1, Q1, W1, D1, O1]. To them, a courier remittance is one bank deposit.
- **Mizan's difference** is what happens after matching: a fee audit against effective-dated contracts, claims that end in recovered cash within the courier's claim window, an order-level subledger feeding a real double-entry ledger, VAT evidence for fees, and a close the database enforces. v1's promise, to prove to the piastre what couriers owe, is the R1 core and opens the demo.

**Where AI fits.** Mizan has two optional assists (section 5). Each has a manual path, and with `app.ai.mode=off` the platform is complete. Neither appears in R1 or R2.

**Portfolio boundaries.**
- **Sanf** owns wholesale distribution: trade customers and their invoicing, credit control, AR aging and collections, field cash collection, warehouses, FEFO stock and delivery trips. Mizan has no customer credit, issues no sales invoices, imports no B2B customer invoices and runs no stock operations. Its receivables are what couriers, platforms, gateways, suppliers (advances) and employees owe the business, kept as ledger open items. Sanf's cheque register is for incoming customer cheques; Mizan's cheques are outgoing supplier payments.
- **Tasyeer** owns field service, the portfolio's only optimizer, the technician PWA (Sanf has the sales, driver and van PWA), business-hours SLA clocks with Ramadan windows, and multi-channel customer notifications (WhatsApp, SMS and email with failover). No project in the portfolio sends outbound webhooks; like the others, Mizan offers a cursor-based pull feed (section 6). Mizan is desktop-first. Its portal is an online-only web app, every Mizan deadline is counted in business days, its notifications are a simulated email outbox, and its smart features are rules and statistics, never optimization.
- **Mizan** owns accounting-grade finance: the ledger, chart of accounts and posting rules; courier, platform, gateway and bank reconciliation, disputes and recoveries; payables and employee spend with maker-checker approvals; period close, VAT and its evidence, the cash forecast and profitability; accounting exports; and store and courier integrations through mock connectors and inbound webhooks.

**Design brief.** Finance-grade monochrome, one money accent, tabular numerals. The signature visuals are the COD money waterfall (collected → fees → remitted → banked → unexplained) and the connector lines of the matching workbench.

## 2. Users, roles and apps

### Apps

| App | Form | Used by | Notes |
|---|---|---|---|
| Back-office | Desktop-first SPA at `/app` | The seven internal roles below | Dense virtualized tables, keyboard-first, a Cmd-K palette for navigation (no natural-language bar). The cockpit and the approvals inbox are responsive, so the owner can approve from a phone browser |
| Portal | Responsive, online-only web app at `/portal` | Employees and suppliers | Separate session audience. RLS limits every query to the user's own party. No service worker, no offline queue, not installable: receipts are uploaded from the phone's browser with `<input type=file accept=image/* capture>` and an Idempotency-Key |
| Public pages | Landing page and Proof page | Visitors, reviewers | Required by the portfolio; not counted as apps |

Both apps are entry points of one Vite project with a shared component package, served by the same nginx. The infrastructure stays `db + api + web`.

Couriers have no login. Claims reach them through the simulated email outbox, and their answers come back as files through statement intake (section 4.3), which is how couriers in the region already work.

### Roles

Roles are composable permission sets: one user can hold several, for example accountant and treasurer in a three-person team. Segregation of duties is checked per document against the acting user, so holding two roles never lets one person prepare or approve a payment run and also release it.

| Role | What they do daily | App | Key permissions |
|---|---|---|---|
| Owner or CFO | Checks cash at banks, couriers and in transit; reads margins; gives the final approval on large payments, write-offs, reopening, money-permission grants and control changes | Back-office (cockpit and approvals inbox also work in a phone browser) | Reads everything; final approval above thresholds; approves role grants that carry money permissions, approval-matrix edits and ruleset activation; creates no documents |
| Finance manager (controller) | Runs the close and the VAT return; reviews matches and claims; proposes posting rules, the approval matrix, bank rules and templates | Back-office | Approves bills, payment runs, write-offs and manual journals within limits; proposes ruleset and matrix changes (the owner approves); soft-closes and closes periods; locks VAT returns |
| Accountant | Codes bills and expense claims; posts manual, recurring and accrual journals; prepares payment runs; keeps vendor data; runs go-live imports | Back-office | Creates and submits bills and journals; proposes payment runs; requests vendor bank changes; never approves own work |
| Finance-ops analyst | Imports courier, platform, gateway and bank statements; maps new layouts; works the matching workbench; raises claims and records courier answers | Back-office | Uploads and verifies statements; authors templates; proposes matches and checks other people's matches; creates claims, records acknowledgements and imports responses; cannot write anything off |
| Treasurer | Releases approved payment files; issues advances; keeps the cash box and its counts; watches the cash position and forecast | Back-office | Releases payment files (never for a run they prepared or approved at any level); issues advances; records counts; runs the forecast |
| External auditor | Samples journals and traces them to source documents; exports evidence | Back-office, read-only, time-boxed | Reads within entity scope, including the audit log; exports; no writes |
| Tenant admin | Users, connectors, calendars, AI settings | Back-office | Configuration only. The admin role can never hold an approval permission (enforced in the permission enum and tested). A grant that carries money permissions becomes a pending approval for the owner |
| Employee | Requests advances (عهدة), uploads receipts, submits expense claims; a line manager also approves direct reports' advances and claims | Portal | Own advances and claims; a line manager sees direct reports' items to approve |
| Supplier (external) | Uploads invoices when it is not on the e-invoicing network; tracks approval and payment; reads its statement of account; requests bank-detail changes | Portal | Own company's bills, payments and statement only; a bank change is a request, never an edit |

**Segregation of duties.** Domain services enforce these rules, and the database backs them (section 8.2):
- The maker of a document never approves it at any level, and one person never decides two levels of the same request.
- Neither the preparer of a payment run nor anyone who approved it at any level releases its file.
- The proposer of a match never approves it.
- The requester of a bank-detail change never approves it.
- The author of an UNVERIFIED template cannot sign its spot check.
- Nobody grants themselves a role, and grants that carry money permissions need the owner's approval.
- Approval-matrix edits and ruleset activations are proposed by the finance manager and approved by the owner. They are effective-dated and never retroactive.
- Delegation (for example while the owner travels) is a time-boxed grant with an amount cap; the rules above are checked against the delegate.

Approval thresholds and levels live in an approval matrix, stored as data per entity, not in code. RULE matches auto-approve only below a per-entity amount ceiling set in the matrix.

**Demo personas** (one-click logins, all fictional):
- Back-office: owner, finance manager, accountant, finance-ops analyst, treasurer, auditor, admin.
- Portal: employee (who is also a line manager), supplier.

## 3. Module map

Thirteen functional modules. Each is a Spring Modulith application module with its own Postgres schema (section "Module boundaries and events" below). Expenses and petty cash, a separate module in the first v2 draft, is folded into Payables and Banking: an advance is an open item, an expense claim is a bill from an employee party, and a petty-cash count is a cash-box count.

| # | Module | Purpose | Key entities | Key workflows | Notable business rules | What it proves to a Java hiring manager |
|---|---|---|---|---|---|---|
| 1 | Ledger and chart of accounts | Book of record for every money event, per legal entity and currency | account, journal, posting, fiscal_period, period_balance, fx_rate, open_item | Post; reverse; go-live with opening balances; trial balance and as-of balances; open items; journal numbering; FX revaluation (R2) | Amounts are BIGINT minor units plus an ISO 4217 code (3-decimal currencies work). A posting row is (account, txn_currency, txn_amount_minor, functional_amount_minor, fx_rate_id). Every journal sums to zero in functional currency and per transaction currency; cross-currency legs route through a per-currency trading account (section 4.7). Append-only; corrected only by reversal; a journal is reversed at most once. A journal posts into its document date's period if that period is OPEN, otherwise into the first OPEN period with `late = true` (section 4.6). The DB rejects postings into a CLOSED period. Control accounts accept only rule postings with an open-item key, and an open item's balance never crosses zero. Gapless journal numbers are assigned after commit by a single-runner job | Postgres enforces the invariants: a statement-level AFTER INSERT trigger over the transition table, and separate owner and app roles so REVOKE UPDATE/DELETE binds. Postings are inserted only by the posting service's single set-based statement (`INSERT ... SELECT FROM unnest`), never through JPA or batched inserts, because a statement-level trigger sees one statement. The same statement maintains `open_item`: a data-modifying CTE inserts the postings, pre-aggregates the change per key (ON CONFLICT cannot touch one row twice in a statement), and upserts the balances with keys sorted to avoid deadlocks |
| 2 | Posting rules | Turns business events into journals through versioned, effective-dated rulesets per country pack | posting_ruleset, business_event | Event → rule match → journal draft → validation → post; repost by generation; simulation and trial-balance diff before activation (R2, with the editor) | COD revenue is recognized at delivery on the final COD or the delivered lines. Prepaid receipts are customer deposits until delivery. Refused parcels (RTO) book no revenue. Fee VAT waits in "Input VAT pending evidence" until the provider's fee invoice arrives. Foreign services are reverse-charged. One live journal per event: UNIQUE(business_event_id, generation), and generation n+1 is accepted only after generation n is reversed. The OPENING ruleset is system-only. Activation: the finance manager proposes, the owner approves | A rules engine without scripting: a typed AST of sealed interfaces, records and pattern-matching switches. Versioning and effective dating. Exactly-once posting with audited reposts. Change-impact simulation |
| 3 | Commerce sync | Order-level subledger mirrored from store platforms and courier feeds | sales_order, sales_order_line, shipment, product, product_cost, customer_refund (R2) | Webhook intake and normalization; courier status and COD-change updates; SKU cost import; the order's money journey; customer refunds (R2) | Dedupe by provider event id; a source-ordering guard stops late events from regressing state. Shipment kinds: FORWARD, EXCHANGE, RETURN_PICKUP, CASH_COLLECTION. The expected COD is the last value before out-for-delivery, from a COD history kept on the shipment. Delivered quantity is kept per line for partial deliveries. Orders dated before the entity's cut-over date are reference-only and never post. Customer names and phones are envelope-encrypted, with HMAC blind indexes for matching | Idempotent HMAC webhook processing, tolerance of out-of-order events, projections built from events, field-level envelope encryption with blind indexes |
| 4 | Statement intake | Turns any provider, bank, card or internal export into verified canonical lines | import_file, import_template, statement, statement_line | Upload → dedupe → scan → layout fingerprint → template (stored, baseline, manual mapper, or AI draft in R3) → parse → oracle → publish; revisions of re-issued statements | Statement kinds: REMITTANCE, WALLET, PAYOUT, MARKETPLACE, BANK, CARD, CASH_COUNT, COURIER_RESPONSE, OPENING_TB, OPENING_ITEMS, PAYROLL, STOCK_SNAPSHOT, AD_SPEND, ISSUED_DOCUMENTS, BALANCE_REPORT. SHA-256 dedupe makes a byte-identical re-upload a no-op. A business key, UNIQUE(counterparty, statement_ref, period), turns a corrected re-issue into a revision with a line diff. The oracle hierarchy tries footer or summary totals, then the bank credit plus row count, then the per-row identity on at least 99.5% of rows plus a 5-row spot check; otherwise UNVERIFIED. A wrong template is kept apart from a statement that does not foot; the second is a claim. Templates are versioned and suspended on drift | Streaming XLSX with Apache POI's event API in two passes, merged regions, 1900/1904 dates. COPY staging. Arabic canonicalization. Hardening against zip bombs, XXE and CSV injection. A closed template DSL. Canonical lines as a sealed interface with one record per kind |
| 5 | Settlements | Explains each remittance, wallet cycle and payout: which orders, which fees, and what is still owed | provider_contract, rate_card_line | Line-to-shipment matching; fee audit; remittance and payout posting; multi-hop chains; negative nets; overdue detection; courier balance tie-out (R2); scorecards and leakage report (R2); month-end fee accrual (R2) | Provider kinds: COURIER, AGGREGATOR (its lines name the underlying carrier per AWB), OWN_RIDERS, PLATFORM_WALLET, MARKETPLACE, GATEWAY. An effective-dated contract holds the zone map, rate-card lines (zone × weight band × service), COD %, min/max, return and refusal fees, VAT, rounding mode and level, tolerance, payout cadence, minimum payout, reserve %, claim windows and the liability-cap rule. Only variances beyond tolerance are flagged. A parcel is overdue when its open item is older than the provider's P90 lag (business days) plus grace. A negative net opens `PROVIDER_AP:{statementKey}` | An effective-dated pricing engine with exact minor-unit rounding. Hop-by-hop settlement through the same open-item machinery. Statistics in SQL (`percentile_cont`) |
| 6 | Banking, cash and reconciliation | Matches bank, wallet, card and cash-box lines to what they settle, and proves cash | money_account, bank_rule, match_group, match_item | Statement import (an Egyptian-bank-style XLSX through a template, and MT940, in R1; camt.053 in R2); bank rules; ordered matching; leased review queue; manual match with maker-checker; reversal; reconciliation statement; cash-box counts and own-rider handovers (R2); card statements (R2) | Account kinds: BANK, CASH_BOX, WALLET, CARD. Strategies run in order: exact reference, normalized reference, amount and date tolerance in business days, bounded subset-sum, then fee-netted many-to-many (split transfers, payouts netted with refunds). Ambiguous solutions never auto-match. RULE matches auto-approve only below the matrix ceiling. The checker is never the proposer. Nothing is allocated beyond its open amount (open_item CHECK). Each match stores its strategy, rule version and actor (RULE, HUMAN or AI) | Algorithms under budgets: meet-in-the-middle subset-sum with a second-solution search. A sealed strategy pipeline. A lease-based review queue claimed with SKIP LOCKED. Set-based allocation invariants. An MT940 parser |
| 7 | Disputes and recoveries | Turns leaks into claims, and claims into recovered cash inside the courier's claim window | exception_item, claim, recovery, recovery_allocation | Detect → triage → claim → bilingual evidence pack → send → record acknowledgement → import the courier's response file → record recovery documents and allocate them → post; write-off; expiry | Exposure and the claimable amount (capped by the contract's liability rule) are computed from evidence, never typed. Claim windows count business days per exception type; a queue shows claims expiring within 5 business days, and an exception past its window proposes a write-off. A line is recovered at most up to its claimable amount (CHECK on a running total). A lump-sum compensation is allocated across accepted lines by largest remainder, with approval. Write-off limits depend on the role | A long-running workflow with timers on the demo clock. Deterministic bilingual document generation. Evidence CSVs safe from CSV injection. Allocation invariants in the database |
| 8 | Payables, payments and employee spend | Supplier bills, employee advances and claims, and every outgoing payment, under approvals and fraud controls | bill, bill_line, payment_run, payment | Bill capture: a draft from a received e-document, manual entry, portal upload or CSV; credit and debit notes; coding with remembered suggestions; approval routing; run proposal → approve → file → release with step-up → confirm by bank match; supplier prepayments; advances and expense claims; outgoing cheques; landed-cost allocation (R2c) | Bill kinds: INVOICE, CREDIT_NOTE, DEBIT_NOTE, EXPENSE_CLAIM. Payment kinds: BILL, ADVANCE, PREPAYMENT, REFUND, TAX; methods TRANSFER, CHEQUE, CASH. The matrix routes by entity, amount and category, with n levels; a line manager approves an employee's claim first. Preparer, approvers and releaser are different people. Duplicate bills are detected. A bank-detail change needs dual control and a cooling-off period, and runs skip vendors with a pending change. Egypt withholding is taken at payment. Input VAT depends on e-invoice evidence. A receipt is required above a threshold; one open advance per purpose | An approval engine with segregation of duties in the domain and the database. ISO 20022 pain.001 files generated and validated against their XSD. Immutable, hashed payment files. Idempotent release. Allocation with largest remainder |
| 9 | Tax and e-invoice evidence | VAT and withholding computed from the ledger; returns prepared with drill-down; e-documents checked, never issued | tax_code, vat_return, e_invoice_document | Tax coding at source; reverse charge; fee-invoice tie-out; return build → review → lock (settlement journal and tax-authority payable) → mark filed; withholding report and payable. Egypt: received ETA documents become draft bills; issued documents are checked for coverage. KSA: UBL 2.1 invoices parsed into draft bills; QR checks; store-platform invoice references | Rates and box mappings are effective-dated data per country pack, each with a source and a last-verified date. Seeded rates: Egypt 14% standard and 10% for professional services [T1], KSA 15% [T11*]. A locked return stores its box totals as an immutable JSON snapshot with a hash and a lock watermark; later items flow into the next return, and a LOCKED or FILED return never changes. Output-document coverage must pass before LOCK. Mizan never files a return or issues a document | Tax engine design. Paged, rate-limited sync with continuation tokens. XXE-safe UBL parsing. Binary TLV decoding. Immutable snapshots |
| 10 | Treasury and cash forecast | Where cash is today, and where it will be over the next 13 weeks | forecast_run | Daily cash position across all money accounts; a group cash tile; weekly forecast snapshot; one scenario type; forecast vs actual | Inflows = open items × empirical lag distributions per provider (business days, cadences, minimum payouts). Outflows = approved bills by due date, payment runs, cheques by maturity, payroll, and VAT and withholding payables. Bands at P10/P50/P90. The group tile converts each entity's cash at the day's recorded rate, shows the rate source, and makes no eliminations. No optimizer | Deterministic statistical modeling. Reproducible runs (seeded wherever sampling is used). Snapshots and accuracy tracking |
| 11 | Profitability | Contribution margin per order, rolled up by channel, provider, SKU, region and payment method | order_margin | Margins updated incrementally from events; ad-spend import and allocation; landed SKU costs; an explorer that drills down to the order | Each cost component carries its provenance: ACTUAL, ESTIMATED (from the rate card until the statement arrives) or ALLOCATED. RTO orders carry two-way shipping and no revenue. Ad spend is allocated by orders within channel × day | Event-driven incremental aggregates, ROLLUP and GROUPING SETS, data provenance |
| 12 | Period close | A repeatable, checked and locked month-end | close_task, recurring_journal | Checklist from a template; auto-checks; accruals; FX revaluation; inventory true-up; soft close; close; reopen with the owner's approval; late-postings report | Deadlines count business days (BD+n) on the entity calendar. Close is blocked until the required checks pass or a waiver is approved, and until every journal is numbered. The DB enforces CLOSED. Period balances are frozen at close. Only the latest CLOSED period can reopen | Checks written as SQL invariants. Per-entity advisory locks. Locks enforced by the DB. Auto-reversing accruals across a period boundary |
| 13 | Reporting and exports | Statements, aging, party statements and audit evidence; exports to the system of record | (none: an export is a document with a unique subject key) | Trial balance, GL detail, aging, statements of account; P&L and balance sheet with comparatives; daily finance flash with email subscriptions; summarized or detailed journal exports (generic CSV and JSON feed in R1, a Zoho Books template in R2) with a per-period tie-out | Reports on closed periods read frozen balances. Exports are idempotent per (target, entity, period, version) and carry a checksum. CSV injection is escaped. Print views take a `lang` parameter (en, ar or bilingual) | Reporting SQL at volume (recursive CTEs, window functions, keyset pagination) and careful file generation |

**Platform services** (shared by all modules; not counted in the 13):

| Service | What it does | Tables |
|---|---|---|
| Identity and access | Persona logins (`demo` auth mode) and local accounts (`prod` auth mode, section 8.9); JWT in an HttpOnly cookie, CSRF, role grants with entity scope and validity, a separate portal audience | tenant, legal_entity, app_user, role_grant |
| Approvals engine | Matrix routing, per-level decisions, segregation-of-duties checks, reminders and escalation in business days | approval_policy, approval_request, approval_decision |
| Audit | Append-only log of every state change and decision, hash-chained asynchronously from R2 | audit_event |
| Organization and parties | Legal entities with country pack, mode, functional currency, cut-over date and calendar; parties (providers, suppliers, employees, tax authorities); supplier bank accounts | party, party_bank_account (R2) |
| Business calendar | Weekends and holidays per entity; business-day arithmetic in Java and in SQL | business_calendar |
| Work queue and outbox | Async jobs and external side effects with SKIP LOCKED, retries and dead-letter; API idempotency keys | work_item, idempotency_key |
| Integrations hub | Connectors (secrets envelope-encrypted), the inbound webhook inbox with replay, in-process mock providers | connector, webhook_inbox |
| Documents | Files under RLS; bytes deduplicated by SHA-256 in a blob table readable only through an RLS-protected document row | document, document_blob |
| Demo layer | Sandbox pool, demo sessions and the per-tenant business clock (section 8.1) | (columns on tenant) |
| Notifications | Email messages (claims, remittance advice, approval requests, the daily flash) rendered into a simulated outbox | (uses work_item) |
| AI gateway | As specified in AI_GATEWAY_SPEC, plus the mode `off` and the per-tenant flag (R3) | ai_call, ai_trace_event |

**Module boundaries and events.**
- **Schemas and SQL contracts.** Each module owns a Postgres schema (`ledger`, `commerce`, `intake`, `settlement`, `banking`, ...). It publishes versioned read-only views (`ledger.v_open_item`, `commerce.v_shipment`, `intake.v_statement_line`, `payables.v_payment`, ...) as its SQL API. Other modules' SQL, including the cockpit, close checks and reports, may reference only `v_*` views. A CI test scans the repository's SQL and Flyway migrations and fails on any reference to another schema's base table. `ApplicationModules.verify()` guards the Java dependencies; the SQL-contract test guards the schema.
- **How events move.** A producer inserts its business event into `ledger.business_event` inside its own transaction; the table is a transactional inbox with a unique event id. A worker claims pending events with SKIP LOCKED and posts them, so a crash between the business change and the posting loses nothing. `work_item` carries external side effects only (emails, export files, syncs). Mizan does not use Spring Modulith's event-publication registry and keeps only `spring-modulith-starter-core`, as STACK_NOTES advises when an explicit outbox exists. `webhook_inbox` holds raw inbound payloads until a worker normalizes them.

## 4. Core end-to-end workflows

This section covers six processes and the multi-currency model they share. The postings shown are the default rules of the Egypt country pack. Revenue timing and the VAT tax point are configurable assumptions that the merchant's accountant confirms. The domain enforces every state machine: an illegal transition returns 409 with a typed problem, and every transition writes an audit event. One unit test per state machine replays every transition its release tour uses.

An open item can open on either side (a parcel's COD is owed to the merchant; a refund the courier paid on the merchant's behalf is owed to the courier), and its balance never crosses zero. A movement that would cross zero goes to a separate key, such as `OVERPAY:{statementKey}`.

### 4.1 COD order to cash (R1; platform wallets, marketplaces, gateways and refunds in R2)

1. **Order intake.** A store webhook arrives at `/hooks/{provider}`. Its HMAC is verified, and the raw payload is stored in webhook_inbox, deduplicated by provider event id. A worker normalizes it into sales_order and its lines. The fulfillment webhook or the courier status feed creates the shipment: AWB, courier, kind, expected COD, declared weight and destination zone.
2. **Before delivery.** The merchant can change the COD amount in the courier's dashboard until the parcel is out for delivery [B2]. The courier status feed and the store's order-edited webhook append each change (source, old and new amount, time) to the shipment's COD history.
3. **Delivery, partial delivery, refusal or return.** A status event marks the shipment DELIVERED, PARTIALLY_DELIVERED (delivered quantity per line), RETURNED (refused, RTO) or LOST. Couriers also run exchange, return-pickup and cash-collection orders [B3], and some collect a fee from a customer who refuses delivery while the merchant still owes the original shipping fee (up to 150 EGP in Bosta's FlexShip settings [B4*]). Commerce emits the matching business event in its own transaction.
4. **Revenue posting.** Posting rules turn the event into a journal (table below).
5. **Statement arrives.** The analyst uploads the courier statement or wallet export. Intake verifies it. A file whose business key (courier, statement reference, period) already exists becomes a revision: the diff view lists added, removed and changed AWBs and amounts, and only the difference posts. A revision of a BANKED statement needs the finance manager's approval.
6. **Settlement.** Statement lines are matched to shipments, first by exact AWB, then by normalized AWB or order number, including Arabic-Indic digits. An aggregator's lines name the underlying carrier per AWB, so the fee audit still uses the right contract. Each fee is audited against the rate card. Exceptions:
   - FEE_OVERCHARGE: a variance beyond the contract tolerance.
   - UNKNOWN_SHIPMENT: a line whose AWB matches no shipment and no go-live open item.
   - STATUS_CONFLICT: the statement says delivered while the feed says returned.
   - SHORT_COLLECTION: collected COD below the last expected COD before out-for-delivery, by more than any COD change, partial delivery or refusal fee explains.
   - DUPLICATE_CHARGE: the same AWB and fee type charged twice, or the same AWB's COD credited twice, across statements.
7. **Remittance posting.** `RemittanceVerified` posts one journal per statement and clears each AWB's open item. Fee VAT goes to "Input VAT pending evidence" until the courier's fee invoice is matched (section 4.6). A statement whose fees exceed its COD has a negative net: the deficit opens `PROVIDER_AP:{statementKey}`, which clears through a deduction line in a later statement or a bank debit.
8. **Bank proof.** A bank statement import brings in the credit. Banking matches it to one or more remittance statements, using subset-sum when one transfer covers several statements or wallet days. The approved match posts the bank journal.
9. **Follow-up.** Cash-at-courier items still open after the courier's expected lag become DELIVERED_NOT_REMITTED exceptions, which flow into 4.3.

| Business event | Debit | Credit | Open-item key |
|---|---|---|---|
| OrderDelivered (FORWARD, COD) | Cash at courier (final COD) | Sales and shipping income (net of VAT) on the delivered lines; Output VAT | `SHIPMENT:{awb}` opened |
| OrderDelivered (COGS) | Cost of goods sold | Inventory (delivered quantity × SKU cost at the delivery date) | none |
| PartialDelivery | As OrderDelivered for the delivered lines; the refused lines are treated as an RTO | | `SHIPMENT:{awb}` |
| RefusalFeeCollected | Cash at courier | Refusal-fee income; Output VAT where the country pack says so | `SHIPMENT:{awb}` |
| ExchangeDelivered | Cash at courier (net COD difference, which may be zero); Sales returns and Output VAT on the returned item; Inventory (returned item at its original cost) | Sales and Output VAT on the new item; COGS (returned item) | `SHIPMENT:{awb}` |
| ReturnPickupRefundPaidByCourier | Sales returns; Output VAT; Inventory (at the original cost) | Cash at courier (the courier will deduct the refund); COGS | `SHIPMENT:{awb}` opened on the credit side |
| CashCollected | Cash at courier | Customer deposits for the referenced order | `SHIPMENT:{awb}` |
| RemittanceVerified, aggregated per statement | Remittance in transit (net); courier fees by type; Input VAT pending evidence | Cash at courier (COD per AWB) | `REMIT:{statementKey}` opened; each `SHIPMENT:{awb}` cleared; `FEEINV:{provider}:{period}` |
| RTO fee lines | Courier fees (outbound and return); Input VAT pending evidence | Remittance in transit (deducted) | `REMIT:{statementKey}` |
| Negative net | Courier fees; Input VAT pending evidence | Cash at courier; Provider payable (the deficit) | `PROVIDER_AP:{statementKey}` |
| StatementRevised (line diff only) | The changed lines, as above | The changed lines, as above | `REMIT:{statementKey}` reopened by a higher net; `OVERPAY:{statementKey}` for a lower net after BANKED |
| BankCreditMatched | Bank | Remittance in transit (one credit may clear several statements) | each `REMIT:{statementKey}` cleared |
| ClaimRecovered | Remittance in transit or Bank | Cash at courier for unremitted COD; Courier fees and Input VAT pending evidence for fee credit notes | `SHIPMENT:{awb}` cleared |
| WriteOffApproved | COD losses | Cash at courier | `SHIPMENT:{awb}` cleared |
| Month-end fee accrual (R2) | Courier fees (expected, from rate cards) | Accrued courier fees (auto-reverses on day 1 of the next period) | none |

**Own riders (R2).** A brand that delivers with its own riders sets them up as an OWN_RIDERS provider. The day's rider manifest arrives through intake like any statement, and the cash handed in posts Dr Cash box / Cr Cash at courier. A numbered, bilingual receipt voucher prints from that journal. There is no rider app: field cash apps belong to Sanf and Tasyeer.

**Platform wallets and marketplaces (R2c).** When a merchant ships with carriers inside the store platform's own shipping labels, the platform collects the COD and pays the merchant; Salla, for example, pays on Sundays and Wednesdays [SA1]. The platform is then the provider, and its lines name the carrier per AWB, so the chain AWB → carrier → platform wallet → bank reconciles hop by hop. A marketplace statement (a labeled, noon-shaped mock) carries sales, referral and fulfilment fees, returns, reimbursements and reserves at item and AWB level, with fees exclusive of VAT and VAT in its own column [N1*]. Sales post from the statement's item lines, a reserve opens `RESERVE:{statementKey}`, and a negative week opens `PROVIDER_AP:{statementKey}`.

**Prepaid variant (R2c).** Card and wallet orders:
- `PaymentCaptured`: Dr Gateway clearing [`PSPTX:{id}`] / Cr Customer deposits.
- `OrderDelivered`: Dr Customer deposits / Cr Sales, Output VAT.
- `PayoutVerified`: Dr Payout in transit [`PAYOUT:{id}`], Gateway fees, Input VAT pending evidence / Cr Gateway clearing.
- `BankCreditMatched`: Dr Bank / Cr Payout in transit.
- Refunds and chargebacks reverse through Gateway clearing. A BNPL settlement is another payout layout through intake, not a separate flow.

**Customer refunds after delivery (R2a).** Consumers can return goods within 14 days in Egypt [T20*] and 7 days in Saudi Arabia [SA2]; each country pack stores its window as sourced data marked "verify". A `customer_refund` is requested from the store's refund webhook or by finance, approved through the matrix (refund limits per role; preparer ≠ approver), and paid by bank or wallet transfer in a payment run, as store credit, or as a cash refund the courier deducts from its next statement.
- `CustomerReturnReceived`: Dr Sales returns, Output VAT / Cr Refunds payable [`REFUND:{orderId}`]; Dr Inventory / Cr COGS at the delivery-date cost.
- `RefundPaid`: Dr Refunds payable / Cr Bank or Wallet. Store credit: Dr Refunds payable / Cr Store credit liability.
- To pay a customer, a user with `refund.pay` decrypts the payee details; every decryption is audited. The cockpit shows approved refunds unpaid after N business days. For KSA, the platform's credit-note reference is required evidence.

Stock-count adjustments come from the month-end inventory true-up (section 4.6). Perpetual inventory and stock operations are non-goals.

**State machines.**
- **Shipment money state.** A projection computed from events and open-item balances; nobody edits it.
  - Paths: `IN_TRANSIT → DELIVERED | PARTIALLY_DELIVERED → REMITTED → BANKED`; `IN_TRANSIT → RETURNED → CLOSED` (fees only); `DELIVERED → OVERDUE → CLAIMED → RECOVERED | WRITTEN_OFF | EXPIRED`; `IN_TRANSIT → LOST → CLAIMED`.
  - Guards: OVERDUE when the Cash-at-courier item is older than the courier's P90 lag plus grace, in business days. REMITTED when the item nets to zero against a verified statement; BANKED when that statement's in-transit item clears. EXPIRED when the claim window passes without recovery.
- **Import file.** `UPLOADED → SCANNED → TEMPLATE_FOUND | NEEDS_MAPPING`; `NEEDS_MAPPING → TEMPLATE_FOUND` through the manual mapper (or an AI draft from R3); `TEMPLATE_FOUND → PARSED → VERIFIED | UNVERIFIED | REJECTED`; `VERIFIED → PUBLISHED`. An UNVERIFIED file reaches PUBLISHED only after a 5-row spot check signed by someone other than the template author. A REJECTED file never posts. A file with the same SHA-256 returns the existing file.
- **Statement.** `PUBLISHED → MATCHED → POSTED → BANKED → CLOSED`, where MATCHED allows partial matching. Side state `DOES_NOT_FOOT`: the template passed its structural checks and the bank credit confirms the parsed lines, but the statement's own footer disagrees. That is a courier error: it raises STATEMENT_DOES_NOT_FOOT and posts nothing until a finance manager decides. `POSTED | BANKED → SUPERSEDED` when a revision with the same business key posts its diff; after BANKED this needs the finance manager's approval.
- **Statement template.** `DRAFT → ACTIVE → SUSPENDED → ACTIVE | RETIRED`. A draft becomes ACTIVE only after the oracle passes and a human activates it; an UNVERIFIED draft also needs the second person's spot check. A later file with the template's fingerprint that fails the oracle suspends it. Editing an ACTIVE template creates a new version.
- **Posting ruleset.** `DRAFT → SIMULATED → PROPOSED → ACTIVE → SUPERSEDED`. The finance manager proposes after a simulated trial-balance diff over a past month; the owner approves. For any entity and date, exactly one version is effective. In R1 the system ruleset is seeded ACTIVE and read-only.
- **Customer refund (R2a).** `REQUESTED → APPROVED → PAID | STORE_CREDIT`; `REQUESTED | APPROVED → CANCELLED`.

### 4.2 Bank reconciliation and cash proof (R1; cash box, wallets and cards in R2)

1. **Import.** The R1 hero import is an Egyptian-bank-style XLSX with Arabic narrations, read through a stored template; MT940 is the structured format, and camt.053 arrives in R2. The opening balance must equal the previous closing balance; a gap raises STATEMENT_GAP. PDF bank statements are a known limitation: the manual path is a CSV typed from the PDF.
2. **Bank rules.** Rules categorize lines such as bank charges, own-account transfers and, in Finance-ops mode, "booked in the system of record". The finance manager creates and activates rules; every activation is audited.
3. **Auto-match.** The strategies run in order against open items: remittances in transit, payouts in transit, released payments, cheques presented, cash-box deposits and transfers in transit.
4. **Auto-approval.** A RULE match with a unique solution inside the contract tolerance and below the entity's auto-approval ceiling is approved and posted. Ambiguous cases, larger amounts and leftovers go to the workbench.
5. **Manual proposals.** The analyst proposes a match. A candidate finder ranks options by amount delta, date distance in business days, and trigram similarity on canonicalized narrations. From R3 the analyst can also ask for AI suggestions.
6. **Checking.** The review queue is a lease, not a held lock: a checker claims the next proposal with `UPDATE ... SET claimed_by, claim_expires_at WHERE id = (SELECT id ... FOR UPDATE SKIP LOCKED LIMIT 1) RETURNING`, and approves with If-Match on its version. An expired lease returns the proposal to the queue. Approval posts the clearing journal.
7. **Reconciliation statement.** For each account and date, the bank closing balance is compared with the book balance, and outstanding items are listed. Zero unexplained difference is a close check.

**Cash box, wallets and cards (R2).** The same pipeline serves every money account kind:
- A **cash box** (خزينة, including the petty-cash float held by a custodian) is reconciled against counts: a count by denomination is recorded as the box's CASH_COUNT statement, so book and counted balances are compared like a bank statement. A variance needs approval. Payments from the box are expense claims or bills paid with method CASH, each printing a numbered, bilingual payment voucher; deposits to the bank are matched by banking.
- A **wallet** account (for example a mobile wallet used for refunds) imports its statement through intake.
- A **company card** statement is imported through intake. Ad platforms usually charge a card automatically, so their receipts are matched to card lines, and coding a foreign-service line applies the reverse charge. The card balance clears against the bank debit that settles the card.

**State machines.**
- **Bank line.** `UNMATCHED → PROPOSED → MATCHED → RECONCILED` (RECONCILED is set when the period closes); `PROPOSED → UNMATCHED` on rejection or an expired lease with no proposal left; `MATCHED → UNMATCHED` by reversal, which posts a reversal journal in an open period; `UNMATCHED → CATEGORIZED` by a bank rule or manual coding.
- **Match group.** `PROPOSED → APPROVED → REVERSED`; `PROPOSED → REJECTED` with a reason. The actor is RULE, HUMAN or AI. Only a RULE proposal with a unique solution inside the tolerance and below the ceiling auto-approves.

### 4.3 Exception to recovery (R1; leakage report and e-document credit notes in R2)

| Exception | Deterministic rule (each carries evidence references, an exposure, a claimable amount and a claim deadline) |
|---|---|
| DELIVERED_NOT_REMITTED | The shipment is delivered and its Cash-at-courier item is older than the courier's P90 lag plus grace (business days) |
| SHORT_COLLECTION | Collected COD is below the last expected COD before out-for-delivery, beyond what COD changes, partial deliveries and refusal fees explain |
| FEE_OVERCHARGE | Charged fee minus expected fee exceeds the contract tolerance |
| STATUS_CONFLICT | The statement's status disagrees with the courier feed, for example a return charged as a delivery |
| DUPLICATE_CHARGE | The same AWB and fee type charged twice, or the same AWB's COD credited twice, across statements |
| WEIGHT_BAND_DISPUTE | The billed weight band is above the declared band, beyond tolerance |
| SHORT_REMITTANCE | The bank credit is below the statement net, beyond tolerance |
| STATEMENT_DOES_NOT_FOOT | The statement's footer disagrees with its verified lines |
| LOST_PARCEL | No status for N business days after pickup |
| FEE_INVOICE_MISMATCH (R2b) | A provider's fee invoice differs from the sum of fees on its statements for the period |
| GATEWAY_FEE_MISMATCH, CHARGEBACK (R2c) | A payout fee differs from the contract rate; a chargeback notice arrives |

1. **Detection.** Detectors run after each statement and nightly on the demo clock. Exceptions are deduplicated per evidence key. Each one stores its exposure, a claimable amount capped by the contract's liability rule (declared value, a flat cap by weight, or value plus shipping; Saudi Post's published policy uses all three ideas and a 90-day claim window [P1]), and a deadline counted in business days from the trigger date.
2. **Triage.** The analyst assigns an exception, dismisses it with a reason, or adds it to a claim. A claim groups exceptions per courier and period. A queue shows claims expiring within 5 business days.
3. **Evidence pack.** A print-styled bilingual HTML page with Arabic and English sections, plus a CSV of the cited statement rows with CSV injection escaped. Java fills in every amount, AWB and date; digits are Latin or Arabic-Indic, set per document. The templates are deterministic; no AI is involved.
4. **Send and acknowledgement.** The claim goes to the simulated email outbox with the evidence CSV. When the courier confirms receipt, the analyst records the acknowledgement (date and courier reference).
5. **Courier response.** The courier's answer arrives the way couriers already answer, as a spreadsheet: AWB, decision (ACCEPTED, REJECTED, PARTIAL), reason code and accepted amount. It is imported through intake with its own template (kind COURIER_RESPONSE) and oracle (row count and accepted total). The analyst can also record a decision per line by hand.
6. **Recovery.** A recovery document is recorded and allocated to the accepted lines:
   - a courier credit note, recorded as a typed header (number, date, net, VAT, the PDF attached as evidence). It is allocated automatically only when it equals the accepted total; otherwise the analyst allocates it. From R2b, credit notes received through the ETA document sync are matched to claims;
   - an ADJUSTMENT line in a later statement that references the claim;
   - a bank transfer;
   - a lump-sum compensation that cites no lines, allocated across the accepted lines by largest remainder, with approval.
   The recovery postings follow. No line is recovered beyond its claimable amount.
7. **Write-off and expiry.** A line that cannot be recovered goes through a write-off request approved by the requester's limit. An exception past its claim window becomes EXPIRED and proposes a write-off.
8. **Leakage report (R2a).** Per courier and period: exposure, claimable, claimed, expired and recovered. It is the print view an owner takes to the courier's account manager.

**State machines.**
- **Claim.**
  - Main path: `DRAFT → SUBMITTED → ACKNOWLEDGED → RESPONDED → SETTLED → CLOSED`, with `RESPONDED ⇄ NEGOTIATING`.
  - Escalation: `SUBMITTED | ACKNOWLEDGED → ESCALATED` when the contract's response time, counted in business days on the courier's calendar, passes; `ESCALATED → ACKNOWLEDGED | RESPONDED`.
  - Withdrawal: any state before SETTLED can move to `WITHDRAWN`.
  - CLOSED requires every line to be RECOVERED, WRITTEN_OFF, EXPIRED, or REJECTED with the rejection accepted by the finance manager.
- **Exception.** `OPEN → IN_CLAIM → ACCEPTED | REJECTED | PARTIAL → RECOVERED | WRITE_OFF_REQUESTED → WRITTEN_OFF`; `OPEN | IN_CLAIM → EXPIRED → WRITE_OFF_REQUESTED`; `OPEN → DISMISSED` with a reason.

### 4.4 Procure to pay and employee spend (R2a; KSA documents and landed cost in R2c)

1. **Vendor onboarding.** Tax ID format checks, IBAN check (mod-97), withholding category (Egypt) and payment terms. Bank details enter only through the dual-control flow below. IBANs are envelope-encrypted; an HMAC detects duplicates and changes, and only the last four digits are shown.
2. **Bill capture.** The received e-document is the primary source:
   - **Egypt.** A nightly sync from a mock shaped after the ETA Search Documents API (direction Received; document types invoice, credit note and debit note [T2]) creates DRAFT bills: the vendor is found by issuer tax ID, lines come from the full document (the ETA's full document package includes invoice lines [T18]), tax codes are mapped, and accounts are suggested from remembered coding. The ETA does not accept paper invoices for VAT deduction [T1].
   - **KSA (R2c).** Tax invoices are generated as XML or as PDF/A-3 with the XML embedded [T19*]. Uploading the supplier's UBL 2.1 XML parses it into a draft bill (XXE-safe); the QR check (five Phase 1 fields [T7]) covers invoices without XML. Extracting XML from PDF/A-3 is a cut-order item.
   - **Fallbacks.** Manual entry, CSV import, or a portal upload by a supplier that is not on the e-invoicing network.
   - A duplicate check compares the normalized vendor and invoice number, the amount, and a date window.
3. **Kinds.** INVOICE, CREDIT_NOTE, DEBIT_NOTE and EXPENSE_CLAIM. A supplier credit note is allocated against the vendor's open bills in the next run.
4. **Coding.** Account, cost center, tax code and withholding category. B2B services from non-residents are reverse-charged in Egypt [T1].
5. **Approval.** The matrix routes the bill by entity, amount band and category, level by level. One decision per level, never by the maker, never two levels by one person. A rejection returns the bill to DRAFT with a reason. Pending approvals send reminders and escalate after N business days.
6. **Landed cost (R2c).** Freight, customs and clearance bills carry the goods bill's consignment reference. On approval, their amounts are allocated to the goods lines by value or by quantity (largest remainder). The SKU's new cost is the quantity-weighted average of its previous cost (on-hand quantity from the latest stock snapshot) and the consignment's landed unit cost, stored as a product_cost row with provenance LANDED and a component breakdown.
7. **Payment run proposal.** The accountant asks for a proposal. Ordered rules choose what to pay:
   - approved bills due within the horizon (business days), net of the vendor's open credit notes;
   - early-payment discounts whose deadline falls inside the horizon;
   - approved advances, supplier prepayments, customer refunds and tax payables;
   - skip vendors with a pending bank change or an open dispute;
   - keep the bank balance above a configured floor.
   There is no optimization: ties break by due date, then vendor priority.
8. **Approve and release.** The finance manager approves the run, and the owner above the threshold. Files are generated: pain.001 XML validated against its XSD, a bank CSV template, or a cheque list with numbers and maturity dates for post-dated supplier cheques. Files are immutable documents, hashed and versioned; regenerating a file voids the old version, and both steps are audited. The treasurer releases the run with step-up authentication (section 8.9); a human uploads the file in the bank portal, because there is no live bank API.
9. **Confirmation.** Bank debits are matched to payments, one per payment or one batch debit through subset-sum. A cheque clears when the bank line that presents it is matched, or bounces. Payments become CLEARED and bills PAID. The remittance advice is published to the portal, and Egypt withholding is recorded; every Egyptian entity reports tax withheld from local suppliers on Form 41 [T17].

**Employee spend.**
- **Advance (عهدة).** The employee requests an advance in the portal (purpose, amount, due date). The line manager approves, then the matrix. The treasurer pays it by transfer or from the cash box, which opens `ADV:{id}` on Employee advances; aging comes from that open item.
- **Expense claim.** The employee uploads receipt photos online and submits a claim, against an advance or out of pocket. It is a bill of kind EXPENSE_CLAIM from the employee party. Policy checks: a receipt is required above a threshold; category caps (typed JSON policy per entity); duplicates by image hash or by vendor, amount and date; VAT is recoverable only with a valid tax invoice.
- **Approvals.** The employee's line manager (`manager_user_id` on the employee party) approves first; without one, the first step goes to the finance manager through the matrix. Finance approval follows. Settlement clears the advance; the remainder is returned to the cash box, or the shortfall is reimbursed in the next run.

**Postings.**
- **BillApproved**: Dr expense or inventory lines, Dr Input VAT / Cr Accounts payable [`BILL:{id}`]. Without evidence, the VAT goes to "Input VAT pending evidence" or non-recoverable VAT, by policy.
- **CreditNoteApproved**: opens `BILL:{id}` on the debit side of Accounts payable / Cr expense lines, Input VAT; the run nets it against the vendor's bills.
- **Reverse charge**: Dr Input VAT (RC) / Cr Output VAT (RC).
- **PaymentReleased**: Dr Accounts payable [`BILL:{id}`] (or the advance, prepayment, refund or tax payable) / Cr Payments in transit [`PAY:{id}`], Cr Withholding tax payable [`WHT:{period}`]. Foreign-currency payments follow section 4.7.
- **PrepaymentPaid**: Dr Supplier advances [`SUPADV:{id}`] / Cr Payments in transit; applied to a later bill: Dr Accounts payable / Cr Supplier advances.
- **AdvancePaid**: Dr Employee advances [`ADV:{id}`] / Cr Payments in transit or Cash box.
- **ExpenseClaimApproved**: Dr expense lines, Input VAT / Cr Employee advances [`ADV:{id}`], or Employee payables [`EMP:{claimId}`] for out-of-pocket claims.
- **BankDebitMatched**: Dr Payments in transit / Cr Bank.
- **Remainder returned**: Dr Cash box / Cr Employee advances. **Count variance**: Cash over/short against Cash box.
- **PayrollImported** (Books mode): a PAYROLL file per period (cost center, gross, employer and employee social insurance, salary tax withheld, net) posts Dr Salaries expense, Employer social insurance / Cr Payroll payable, Social-insurance payable, Salary-tax payable. Net pay clears when the bank's payroll debit is matched to Payroll payable. Social insurance and salary tax are paid as TAX payments to the authority party, with due dates as calendar data marked "verify"; they feed the forecast and the close checklist. Payroll calculation, per-employee salary files and WPS files are out of scope.

**State machines.**
- **Vendor bank account.** `REQUESTED → VERIFIED → APPROVED → COOLING_OFF → ACTIVE → RETIRED`; `REQUESTED | VERIFIED → REJECTED`. VERIFIED records the call-back. APPROVED comes from someone other than the requester, with step-up. The previous account stays ACTIVE until the new one becomes ACTIVE.
- **Bill.** `DRAFT → SUBMITTED → APPROVED → SCHEDULED → PARTIALLY_PAID → PAID`; `SUBMITTED → RETURNED_FOR_INFO → SUBMITTED`; `SUBMITTED → REJECTED → DRAFT`; `APPROVED → VOIDED` only while unpaid, posting a reversal. An EXPENSE_CLAIM passes `SUBMITTED → MANAGER_APPROVED → APPROVED`.
- **Payment run.** `DRAFT → PROPOSED → APPROVED → FILE_GENERATED → RELEASED → CONFIRMED | PARTIALLY_FAILED`.
- **Payment.** Payments outside bills (advances, prepayments, refunds, tax) start `REQUESTED → APPROVED`. Then `SCHEDULED → SENT → CLEARED | FAILED`. A cheque is SENT when issued, then `PRESENTED → CLEARED | BOUNCED`, or `SENT → CANCELLED`. FAILED and BOUNCED reopen the payable.

### 4.5 Go-live (R1 for Finance-ops items; R2 adds the full trial balance for Books mode)

A real merchant starts with parcels already at couriers, remittances in transit and bank balances. Without a go-live path, the first courier statement floods the queue with UNKNOWN_SHIPMENT and the first bank reconciliation shows the whole opening balance as unexplained.

1. **Cut-over.** The entity gets a cut-over date and an opening period that ends the day before it.
2. **Chart mapping (R2, Books mode).** The old chart is imported with a mapping to the country-pack chart.
3. **Opening trial balance.** An OPENING_TB file through intake: in Finance-ops mode, the control accounts Mizan manages; in Books mode, the full trial balance.
4. **Open-item detail.** Through intake templates: Cash at courier per AWB from each courier's pending-COD export (AWB, delivery date, COD); remittances in transit per statement; provider payables; bank balances per account. R2 adds open bills, supplier and employee advances, and payments in transit.
5. **Tie-outs.** Posting is blocked until, for every control account, the imported open items sum to its trial-balance line, and every money account's book balance equals the opening balance of its first statement after cut-over.
6. **Approve and post.** The accountant prepares and the finance manager approves. The system OPENING ruleset posts one balanced journal per entity into the opening period, which then closes. In Finance-ops mode the offset goes to "Opening balance clearing (system of record)", which is never exported.
7. **Orders before cut-over.** They are imported as reference data and never post; their AWBs resolve to the imported open items. The first statement after go-live then clears pre-go-live AWBs with zero UNKNOWN_SHIPMENT.

**State machine.** Go-live, per entity: `NOT_STARTED → IMPORTED → TIED_OUT → APPROVED → POSTED`; `IMPORTED | TIED_OUT → IMPORTED` when a file is replaced.

### 4.6 Month-end close and VAT (R2b)

**Late postings.** Every journal has a document date (the event's business date) and a posting period. A journal posts into its document date's period if that period is OPEN. If the period is SOFT_CLOSED or CLOSED, system events post into the first OPEN period with `late = true` and the original period recorded; SOFT_CLOSED still accepts the finance manager's ADJUSTMENT journals. A late-postings report and a close-checklist item list these journals, and a delayed webhook never sits FAILED because its month closed.

1. **Checklist.** Generated from the entity's close template, with deadlines in business days (BD+1 and later).
2. **Auto-checks** (on demand and nightly):
   - every money account is reconciled to period end;
   - no business events for this period or earlier are FAILED or pending;
   - the suspense balance is zero;
   - no UNVERIFIED statements wait for a spot check;
   - no Cash-at-courier item is older than the entity's threshold in business days without a claim or a decision;
   - every open item's balance equals the sum of its postings;
   - AP and advance items tie to bills and payments;
   - every journal is numbered;
   - fee VAT pending evidence older than N business days is listed;
   - output-document coverage has no unexplained gap (EG, and KSA from R2c);
   - the inventory true-up variance is approved;
   - the trial balance balances.
3. **Accruals.** Recurring journals (rent, subscriptions, depreciation in Books mode) and the expected courier fees for delivered, unremitted parcels, priced from the rate cards. Both auto-reverse on day 1 of the next period.
4. **FX revaluation.** Section 4.7.
5. **Inventory true-up.** On-hand quantities from a store or warehouse snapshot (STOCK_SNAPSHOT through intake) times the current SKU cost are compared with the Inventory balance. The variance posts under approval.
6. **Fee-invoice tie-out.** Each provider's fee invoice (an ETA received document, a ZATCA XML, or a marketplace's weekly fee invoice) is matched to the sum of fees on its statements for the period, within tolerance. On a match, the VAT moves from "Input VAT pending evidence" [`FEEINV:{provider}:{period}`] to recoverable Input VAT, linked to the document. On a mismatch, FEE_INVOICE_MISMATCH is raised, and it can join a claim. The seed has one courier with a missing fee invoice.
7. **Output-document coverage.** Issued document ids come from a mock shaped after ETA Search Documents with direction Sent [T2], from a CSV export of e-receipt ids by the certified provider or the store app, and (KSA) from Salla invoice references. They are linked to orders, returns and RTOs. Detectors: DELIVERED_WITHOUT_DOCUMENT, RETURN_WITHOUT_CREDIT_DOCUMENT, DOCUMENT_WITHOUT_ORDER and AMOUNT_MISMATCH. The report "VAT return vs authority documents" compares ledger output VAT per box with valid documents net of credit notes. Issuing stays out of scope.
8. **VAT return.** Built from tax-coded postings that carry evidence, reviewed, then locked. LOCK stores the immutable snapshot (box totals, hash, watermark) and posts the settlement journal: Dr Output VAT / Cr Input VAT / Cr VAT payable [`TAX:{authority}:{period}`] (or a refundable balance), raising a TAX payment request to the tax-authority party. The return is marked filed with the reference a human types in; Mizan does not file. Egypt returns are monthly and due the following month [T1]. A LOCKED or FILED return never changes; differences flow into the next return.
9. **Withholding.** Per Form 41 period [T17], Withholding tax payable settles the same way, through a TAX payment.
10. **Close.** Soft close first: subledgers are frozen and late events go to the next OPEN period. Then close: the DB rejects postings and period balances are frozen. Financial statements and exports follow.
11. **Reopen.** Only the latest CLOSED period can reopen, with the owner's approval and step-up, under the entity's advisory lock. Re-closing recomputes its frozen balances.

**State machines.**
- **Period.** `OPEN → SOFT_CLOSED → CLOSED → REOPENED → CLOSED`. REOPENED is allowed only for the latest CLOSED period of the entity.
- **Close task.** `NOT_STARTED → IN_PROGRESS → DONE | BLOCKED | WAIVED`; WAIVED needs approval.
- **VAT return.** `DRAFT → REVIEWED → LOCKED → FILED`.

### 4.7 Multi-currency posting model (R1 model; realized FX in R2a; revaluation in R2b)

An ADR, "multi-currency posting model", is written before the first migration.
- **Posting row.** (account, txn_currency, txn_amount_minor, functional_amount_minor, fx_rate_id).
- **Balance rules,** checked by the statement-level trigger: (1) every journal sums to zero in functional currency; (2) every journal sums to zero per transaction currency.
- **Cross-currency journals** keep rule 2 by routing each currency leg through a per-currency "Currency exchange (trading)" account (the trading-account method). Example: a USD 1,000.00 ad-platform bill booked at 48.00 is paid with EGP 49,000.00:

| Line | Txn currency and amount | Functional (EGP) |
|---|---|---|
| Dr Accounts payable | USD 1,000.00 | 48,000.00 |
| Cr Currency exchange USD | USD 1,000.00 | 48,000.00 |
| Dr Currency exchange EGP | EGP 48,000.00 | 48,000.00 |
| Dr Realized FX loss | EGP 1,000.00 | 1,000.00 |
| Cr Payments in transit | EGP 49,000.00 | 49,000.00 |

- **Functional-only lines** (a zero transaction amount with a functional amount) are allowed only for the posting-rule types REVALUATION, REALIZED_FX and FX_ROUNDING, which the AST models explicitly. Revaluation posts them at the closing rate on foreign-currency monetary balances and auto-reverses them on day 1 of the next period. Rounding differences go to an FX rounding account.
- **Tests.** Model-based sequences cover a USD bill paid from EGP with a realized loss, a KWD (3-decimal) bill, and a revaluation plus its day-1 auto-reversal across a period boundary.

## 5. Smart features

Mizan has two AI features, both optional and both introduced in R3, after their manual paths have been green since R1. A tenant gets them only when the deployment's AI mode is not `off` and the tenant admin has turned the tenant's AI flag on (default off). The deterministic smart features in 5.4 do the rest of the "smart" work; none of them is AI.

### 5.1 AI feature A: draft a statement template for a never-seen layout

**Problem.** Every provider, bank and card export has its own layout: two-row merged Arabic headers, Arabic-Indic digits, fees in parentheses, totals on a summary sheet or nowhere. A new layout must be mapped before its statements can post. The deterministic baseline (header synonyms plus type detectors) handles clean layouts and fails on hard ones; the manual mapper always works but takes the analyst several minutes.

**How it works.**
1. Intake fingerprints the layout. No stored template matches it, and the baseline fails the oracle.
2. The analyst clicks "Draft with AI" or opens the mapper. Both lead to the same screen.
3. Java masks the sample by cell content, not by column name, because column meanings are exactly what is unknown. It keeps header cells, cells shaped like numbers, dates, amounts or AWBs, and low-cardinality categorical values such as status words. It tokenizes every other free text and anything matching a phone or email pattern. If the PII detector still flags a cell, the call is refused. Java then sends the headers, at most 20 masked sample rows, and the footer or summary region.
4. The model (`claude-opus-5-5`, effort HIGH, structured output) returns a ParsingTemplate in the closed DSL:
   - a column map;
   - enums for the date format (including Excel serial 1900/1904), the decimal and thousands separators (including '٫' and '٬'), the digit set, the sign convention (minus, parentheses, debit/credit columns) and the footer or summary locator;
   - no free-form regex (at most RE2/J patterns, for reference normalization).
5. Java validates the result on the masked copy. Every mapped header must exist verbatim after canonicalization, and every sample value must re-parse to its source cell. Then the oracle hierarchy runs. One repair round is allowed, with the failing evidence sent back.
6. The mapper overlays the proposal on the sheet. Header chips link to their verbatim cells, and the oracle that accepted the template is named. A human activates it. From then on the template runs with zero AI calls.

**Guardrails.** A closed DSL (no code, no unbounded regex); quote-and-verify on the masked copy; the oracle hierarchy; human activation, with a second person's spot check for an UNVERIFIED template; versioning and a layout fingerprint, so a template is never applied to another layout; suspension when a later file fails the oracle; on a refusal or the token limit, the work goes to the manual mapper.

**Manual path.** The template mapper: the analyst clicks a column and picks its canonical field, then chooses the date format, digit set, sign convention and footer region from dropdowns. The same validators and oracle run. Equivalence is semantic: the mapper's template and the AI's template must parse the hero file into the same canonical statement lines (one SHA-256 over the sorted canonical line set) and pass the same oracle tier. Two templates may differ, for example in an optional column or an equivalent footer locator, and still be equivalent.

**AI-off behavior.** The "Draft with AI" button is not rendered. The baseline and the mapper work as before.

**Cost metering.** At most one call per new layout plus one repair. Each call writes an `ai_call` row with tokens and the cost from the price table. The template shows its own AI cost, a per-tenant budget caps spending, and the Proof page shows the cost per onboarded layout, computed from `ai_call`.

### 5.2 AI feature B: suggest matches for reconciliation leftovers

**Problem.** After the deterministic strategies run, a tail of bank lines remains whose link is semantic, not arithmetic: an Arabic narration with typos that names a remittance batch, or a payer name that is an alias of a known provider. Arithmetic patterns (one statement paid in two transfers with a fee netted out, a payout netted against a refund) belong to the deterministic strategy 5, which Java can prove. Today the analyst searches for the semantic tail by hand.

**How it works.**
1. The analyst selects up to 25 leftovers and clicks "Suggest matches".
2. For each leftover, Java builds a closed candidate set from SQL, with at most K candidates: amount windows that include the contract fee tolerance, date windows in business days, trigram similarity on canonicalized narrations, and counterparty hints.
3. The model (effort MEDIUM, structured output) returns, for each leftover, the candidate IDs, a `matchType` enum (NARRATION_REFERENCES_BATCH or COUNTERPARTY_ALIAS), and evidence quotes that are verbatim spans of the narration or of statement cells. It returns no amounts and no free-text reasons.
4. Java validates each suggestion: the IDs belong to the candidate set; the amounts balance within the contract tolerance after the fee Java computes; nothing is allocated twice (DB constraints); each quote appears verbatim in the canonicalized source, which is the only way a quote may contain digits; the `matchType` agrees with the computed facts.
5. Valid suggestions appear dashed in the workbench with the evidence highlighted; rejected ones appear struck through with the validator's reason. Only a different user can approve a suggestion, and approval posts it like any manual match. Java renders the explanation from the enum and the quotes.

**Guardrails.** A closed world (IDs from the candidate set only); Java computes every amount; quotes must match the source verbatim; segregation of duties and no auto-approval; the eval gate in 5.3.

**Manual path.** The workbench's candidate finder uses the same SQL candidate sets, ranked deterministically. The analyst picks a candidate and a checker approves it.

**AI-off behavior.** The "Suggest matches" button is hidden. The candidate finder works as before.

**Cost metering.** One call per batch of up to 25 leftovers, with `ai_call` rows. The Proof page shows the cost per approved suggestion.

### 5.3 Rules shared by both AI features

- **Modes.** `app.ai.mode=auto|live|mock|off`. `off` is a Mizan addition to AI_GATEWAY_SPEC, proposed for all three repos and recorded in an ADR: no AI bean or route exists (AI endpoints answer 404), no `ai_call` row is written, the UI renders no AI controls, and `/api/meta/ai` reports `off`. With the mode on and the tenant flag off, AI endpoints answer 409 problem+json `ai-disabled`. `mock` replays recorded or hand-authored fixtures, badged, for the seeded hero inputs; unseen inputs fall back to the manual path, badged "Offline baseline".
- **Tenant flag.** `tenant.ai_enabled` (default false) is set by the tenant admin and audited. AI controls render, and AI endpoints answer, only when the mode is not `off` and the flag is on. Demo sandboxes have it on in mock mode.
- **ADR-001 invariant, Mizan's version.** No model output reaches the ledger, a match, a template or a claim without a deterministic validator and a human action. Every amount shown or posted comes from Java.
- **Architecture test.** Only the two feature services depend on `AiGateway`; no ledger, posting or matching code does.
- **Privacy.** PII is masked by cell content before any call (5.1), and the validators run on the masked copy.
- **Budget.** Each tenant has a monthly AI budget. When it runs out, the AI buttons are disabled with a notice and the manual paths stay.
- **Evals.**
  - Golden sets come from the generator: 8-10 layouts for feature A; for feature B, leftovers drawn from a fixed distribution that includes unsolvable leftovers, which must get no suggestion.
  - Each set has a dev split and a frozen held-out split. The held-out seeds are committed before any prompt or finder tuning.
  - Feature A is scored on held-out layouts: templates the oracle accepts, as k/n.
  - Feature B and the deterministic pipeline (all strategies plus the candidate finder's top-1) are scored on the same split for coverage (leftovers with a valid suggestion), precision, and false suggestions on unsolvable items, as k/n with Wilson 95% bounds.
  - Feature B is enabled by default only if it raises coverage at equal or better precision. If a deterministic narration rule closes the gap, Mizan ships the rule instead and the ADR records it.
  - `eval-replay` runs in CI; `eval-live` runs manually, with a key.

### 5.4 Deterministic smart features (not AI)

| Feature | Technique | Module | Release |
|---|---|---|---|
| Matching strategies | Exact, then normalized, then tolerance, then bounded meet-in-the-middle subset-sum (candidate cap about 24-30, time budget, second-solution search), then fee-netted many-to-many for split transfers and netted payouts (its own budget and brute-force tests) | Banking, Settlements | R1 |
| Layout recognition | Arabic and English header-synonym lexicon; type detectors for dates, digit sets and signs; a layout fingerprint that auto-selects the stored template | Statement intake | R1 |
| Courier fee audit | Effective-dated rate cards, per-courier rounding mode and level, contract tolerance; aggregators audited per underlying carrier | Settlements | R1 |
| COD-change-aware collection checks | Expected COD = last value before out-for-delivery; partial deliveries and refusal fees explained before SHORT_COLLECTION fires | Settlements | R1 |
| Re-issued statement diff | Business key per statement; line diff; only the difference posts | Statement intake, Settlements | R1 |
| Overdue remittance detection | Empirical P90 remittance lag per provider, in business days, aware of cadence and minimum payout | Settlements | R1 |
| Claim exposure, caps and windows | Liability-cap rules from the contract; deadlines in business days; expiry queue; largest-remainder allocation of lump sums | Disputes | R1 |
| Bank rules and remembered coding | Condition → account, tax code or dimension; suggestions from counterparty-to-account frequencies | Banking, Payables | R1 rules, R2 suggestions |
| Late-posting router | Document date vs period state decides the posting period | Ledger | R1 |
| Duplicate bill and receipt detection | Normalized keys, trigram similarity on vendor names, image hash | Payables | R2a |
| Approval routing and segregation of duties | Matrix rules, per-level decisions, DB triggers, auto-approval ceilings | Platform | R1 basic, R2a full |
| Payment run proposal | Ordered rules (due horizon, credit notes, discount deadlines, holds, cash floor). Deliberately not an optimizer | Payables | R2a |
| Landed-cost allocation | By value or quantity with largest remainder; quantity-weighted average cost | Payables, Profitability | R2c |
| Fee-invoice tie-out and output-document coverage | Sum-of-fees matching within tolerance; anti-joins between orders, returns and authority documents | Tax | R2b |
| Close auto-checks and tie-outs | SQL invariants | Period close | R2b |
| VAT and evidence engine | Tax codes, reverse charge and box mapping; ETA document matching; UBL parsing; ZATCA QR (TLV) decoding | Tax | R2 |
| 13-week cash forecast | Empirical lag distributions, quantile bands, one rule-based scenario type, accuracy as WAPE | Treasury | R2c |
| Business-day arithmetic | Weekend masks and holidays per entity, in Java and as a SQL function | Platform | R1 |

## 6. Integrations

| Integration | Direction | Mechanism | Formats | In the demo | Guarantees |
|---|---|---|---|---|---|
| Store platforms: a Shopify-shaped mock (R1), a Salla-shaped mock (R2c) | In | Webhooks (order created, paid, fulfilled, edited, cancelled, refunded); a one-time cursor backfill of orders still open at cut-over | JSON | Mock connectors replay generator data as signed webhooks | HMAC verification, dedupe on provider event id, ordering guard, replay from the inbox |
| Courier status and COD-change feed | In | Webhook or CSV | JSON, CSV | Mock | Same guarantees; AWB normalization |
| Provider statements: courier remittances and wallets, aggregators, own-rider manifests | In | Back-office upload | CSV, XLSX | Generated files in 3-4 fictional layouts in R1, 8-10 by R3 | SHA-256 dedupe, business-key revisions, file hardening, template plus oracle |
| Courier claim responses | In | Back-office upload | CSV, XLSX | Generated | Same pipeline; row-count and accepted-total oracle |
| Platform wallet and marketplace statements (R2c) | In | Upload | CSV, XLSX | A Salla-shaped wallet settlement and a noon-shaped marketplace statement, both labeled mocks | Same pipeline; negative balances handled |
| Gateway payouts (R2c) | In | Upload or scheduled pull | CSV, JSON | One card-gateway mock; BNPL as one more payout layout | Same pipeline: new data, not a new flow |
| Bank, wallet and card statements | In | Upload | Egyptian-bank-style XLSX through a template and MT940 (R1); camt.053 (R2); card CSV (R2) | Generated, with Arabic narrations | Balance continuity check; XXE-safe XML parsing |
| Bank payment files (R2a) | Out | Download; a human uploads the file in the bank portal | pain.001 XML (XSD-validated), bank CSV template, cheque list | Generated | Immutable, hashed, versioned; no live bank API |
| Egypt ETA documents (R2a received, R2b sent) | In | Paged pull with continuation tokens and date windows | JSON | Mock shaped after the public SDK's Search Documents (direction Received or Sent) and document APIs [T2, T18] | Resumable, idempotent sync that honors the documented defaults: one request every 2 seconds per taxpayer and a 30-day search window [T2] |
| Issued e-receipt ids (R2b) | In | CSV export from the certified provider or the store's e-receipt app | CSV | Generated | Coverage only; Mizan issues nothing. Egypt extends B2C e-receipts in phases [T4]; the eReceipt API [T3] is not mocked, so a second ETA mock is not needed |
| KSA e-invoices (R2c) | In | UBL 2.1 XML upload; QR on PDFs; invoice references on Salla orders | XML, TLV in Base64 | From the generator | XXE-safe parsing; coverage and QR checks only. Store platforms or their apps issue and report invoices to ZATCA [T8, W2], which clears standard invoices and requires simplified invoices to be reported within 24 hours [T6] |
| FX rates | In | Daily pull or manual entry | JSON, CSV | Seeded mock feed | Effective-dated; the source is recorded |
| Ad spend, payroll and stock snapshots (R2) | In | Upload through intake | CSV | Generated files shaped like Meta, Google and TikTok exports, a payroll summary and a stock count | Same pipeline: templates, oracles, dedupe |
| Accounting exports | Out | File export, plus a cursor-based journal feed API | CSV, JSON (R1); a Zoho Books journal-import CSV (R2b) | Real files | A generic summarized-journal CSV and the feed in R1; a Zoho Books journal template in R2b. Xero, QuickBooks Online, Odoo and Qoyod are future templates behind the same mapping SPI, each to be verified against the target's documented import format. Idempotent batches, checksums, CSV injection escaped, a per-period tie-out |
| Notifications | Out | Email messages rendered into a simulated outbox | HTML, text | Outbox viewer | Nothing is sent externally, in any mode |

**Webhook handling.**
1. Verify the signature and timestamp before parsing.
2. Store the raw payload in webhook_inbox and answer 2xx quickly.
3. Process asynchronously from the work queue.
4. Dedupe on the provider event id.
5. Apply events in source order (version or updated-at), so late events never regress state.
6. Failed events go to a replay view.

**Mock providers.**
- They run in-process under `/mock/**` (Spring profile `mocks`) and need no extra container.
- They are shaped after public documentation and make no internet calls.
- The UI labels each one "Mock provider".
- Couriers, platforms, gateways and suppliers in the seed are fictional. Real names (Shopify, Salla, noon, ETA, ZATCA) appear only as integration targets.

**Import and export formats.**
- **Import:** CSV, XLSX, MT940, camt.053 XML, ETA document JSON, UBL 2.1 XML, JSON webhooks, and PDF or images as attachments. Structured e-documents are parsed; PDFs and images are evidence only, never parsed. There is no OCR in Mizan.
- **Export:** CSV, XLSX, pain.001 XML, a JSON journal feed, and print-styled HTML, which the browser prints to PDF.

## 7. Reports and dashboards

| Report or dashboard | Who uses it | Key SQL and analytics techniques | Release |
|---|---|---|---|
| Finance cockpit: cash at banks, at couriers and in transit; unexplained COD gap; claims expiring; pending approvals | Owner, finance manager | Reads `open_item` through `v_*` views with a partial index `WHERE balance_minor <> 0`; as-of balances = frozen period balances + the live delta; LATERAL joins so the page needs one round trip | R1 (R2 adds close, AP, refunds-overdue and the group cash tile) |
| COD money waterfall (collected → fees → remitted → banked → unexplained), drilling down to orders | Owner, finance manager | Account flows decomposed by open-item key. A tested invariant guarantees the bands sum to the total | R1 (animated in R3) |
| Cash-at-courier aging (0-7, 8-14, 15-30, 30+ business days) | Analyst, owner | `open_item` with `width_bucket` on business-day age | R1 |
| Statement of account per party (كشف حساب): opening balance, movements by document, running balance, closing balance, aging | Analyst, accountant, supplier (portal) | Window functions over postings by open-item key; bilingual print view; CSV | R1 couriers; R2 suppliers, employees and providers |
| Reconciliation status: auto-match rate by source and strategy, leftovers aging, review queue | Analyst, finance manager | GROUPING SETS over (source, strategy); FILTER clauses | R1 |
| Bank reconciliation statement | Accountant, auditor | Book vs bank as of a date, with outstanding items by type | R1 |
| Exceptions and claims: open items by type, claims expiring, recovered this month, write-offs | Analyst, finance manager | Deadlines from a business-day SQL function | R1 |
| Trial balance, GL detail, account activity, export tie-out | Accountant, auditor | Recursive CTE over the account tree; window functions for running balances; keyset pagination | R1 |
| Courier scorecard and leakage report: remittance lag P50/P90, overcharge rate, recovery rate, RTO rate, fee per parcel; exposure, claimable, expired, recovered | Finance manager, owner | `percentile_cont`; ratios shown as k/n | R2a |
| Courier balance tie-out: the provider's reported wallet or pending-COD balance vs Cash at courier | Analyst | BALANCE_REPORT lines joined to open items per provider | R2a |
| AP aging and cash requirements; advances and cash box | Accountant, treasurer, finance manager | Open items bucketed by due date on the business calendar | R2a |
| Withholding report (Egypt) | Accountant | Payment postings grouped by vendor and category | R2a |
| Financial statements (P&L, balance sheet) with comparatives | Owner, auditor, external accountant | Account-to-report-line mappings; print CSS; a `lang` parameter (en, ar or bilingual) | R2b (cash flow by the indirect method is a cut-order item) |
| VAT return with drill-down (box → tax code → journal line → source document); VAT return vs authority documents | Finance manager, auditor | Lock watermark (only postings created before the lock), so drill-down re-derives the hashed totals; anti-joins find missing documents | R2b |
| Late postings and close dashboard | Finance manager | Checklist progress; check results with evidence links | R2b |
| Daily finance flash at 08:00 entity time: yesterday's delivered COD and RTO, expected vs received remittances per courier, money-account balances, payments and cheques due, approvals waiting, claims near their window | Owner | One query per tile behind one typed endpoint; email subscription stored in user preferences | R2b |
| 13-week cash forecast with bands; forecast vs actual | Treasurer, owner | `generate_series` weekly buckets; distributions computed in Java; snapshot comparison; WAPE | R2c |
| Profitability explorer: margin by channel, provider, SKU, region and payment method; COD vs prepaid | Owner, finance manager | The `order_margin` fact table maintained incrementally; ROLLUP and CUBE; provenance filters | R2c (polish in R3) |
| Audit log explorer | Auditor, admin | Filtered append-only log; chain verification with the unchained tail reported (R2) | R1 |
| Proof page (public) | Visitors, reviewers | Invariant queries, benchmark artifacts, detector metrics on a held-out set, eval results, AI spend from `ai_call` | R1 minimal (invariant gauges, RLS coverage, test counts); complete in R3 |

## 8. Non-functional requirements

### 8.1 Multi-tenancy, RLS, entity scope and the demo layer

- **Tenant isolation** follows the portfolio standard: `tenant_id` on every business table from migration V1; Postgres RLS with `FORCE ROW LEVEL SECURITY`; a migration-owner role separate from the app role; `set_config('app.tenant_id', ?, true)` at the start of each transaction; a test that lists every table with `tenant_id`, asserts RLS is forced on it, and proves cross-tenant reads return zero rows. The one exception is `document_blob` (content-addressed bytes, readable only through an RLS-protected document row), recorded in an ADR.
- **Entity scope.** A tenant holds one or more legal entities. Each has a country pack (EG in R1, KSA in R2c), a mode (Finance-ops or Books), a functional currency, a time zone, a business calendar and a cut-over date. Each transaction also sets `app.entity_ids`, and entity-owned tables carry a second RLS policy on it, declared `AS RESTRICTIVE` so that it narrows the tenant policy (Postgres ORs permissive policies together, so a permissive second policy would narrow nothing), with an isolation test like the tenant one. Consolidation across entities is a non-goal.
- **Portal fence.** Portal sessions set `app.party_id` (suppliers) or `app.user_id` (employees and line managers). Tables the portal can read carry an `AS RESTRICTIVE` policy keyed on the session's principal kind (`app.principal_kind`, set with the tenant id): staff and system sessions pass, a portal session sees only its own party's or user's rows, and a session with no principal kind, or a portal session whose setting is missing, sees nothing (fail closed). A CI query over `pg_policies` checks that every portal-readable table has it, so a controller bug cannot show one supplier another supplier's bills. This is the fence pattern Tasyeer leads in the portfolio.
- **Demo sessions and the business clock.** An ADR, "demo session and clock", is part of the R1 exit.
  - A demo session owns one sandbox. Only "Open the demo" and "Reset demo" claim one (from a warm pool of 3, with SKIP LOCKED); the persona switcher re-issues the JWT for the same tenant, so a match proposed by the analyst is still there when the finance manager logs in.
  - Each tenant has a business date, `tenant.as_of_date`, pinned by the seed to two business days after the last seeded month. A `java.time.Clock` is resolved from it per request and per job, and SQL receives `:today` as a bind parameter. Business SQL never calls `now()` or `current_date`; the SQL-contract test enforces it. The seed values therefore never drift with the real date.
  - An admin-only "Advance N business days" action moves the clock for the tours (cooling-off, claim windows, escalation, overdue detection).
  - Idle sandboxes are purged after 24 hours, and live sandboxes are capped (20, an assumption sized to the 768 MB database limit).
- **Sandbox cloning.** An ADR, "sandbox cloning", fixes four things:
  1. **Role.** A dedicated cloner role with BYPASSRLS, used only through the pool job's own DataSource and never by request threads. A test proves request threads cannot obtain it.
  2. **Order.** In one transaction: periods inserted OPEN, then journals and postings (one set-based statement, so the balance trigger sees whole journals), then open items and period balances, then each period's status restored. No trigger is relaxed.
  3. **Audit chain.** Hashes are computed over content without tenant-specific ids, so a clone's copied chain still verifies; the pool health check verifies it.
  4. **Documents.** A clone copies document rows, not bytes: seed files live once in `document_blob`, keyed by SHA-256.
  Ids are remapped deterministically to the UUIDv5 of the new tenant id plus the old id, so foreign keys stay consistent without a mapping table. The seed template is built once per image through the real domain services (webhooks, intake, posting), frozen, and checked with the invariant queries before it can be cloned. Day-1 spike (b) measures clone time (section 11).

### 8.2 RBAC, segregation of duties and approvals

- Permissions are a Java enum, grouped into composable roles. `role_grant` holds (user, role, entity scope, valid from and to, amount cap, granted_by, state). `CHECK (granted_by <> user_id)`. A grant that carries a money permission stays PENDING until the owner approves it. The admin role can never hold an approval permission; the enum and a test enforce it. Delegation is a time-boxed grant with an amount cap.
- Method security sits on the application services, and entity scope is backed by RLS (8.1).
- Approval decisions are rows: `approval_decision(request_id, level, decided_by)` with `UNIQUE (request_id, decided_by)`, and `approval_request.maker_id`. A trigger rejects `decided_by = maker_id`, and, for payment runs, rejects a release by the run's preparer or by anyone who approved any level. Match groups carry `CHECK (approved_by <> proposed_by)`; bank-detail approvals compare approver and requester the same way.
- The approval matrix is data. Matrix edits and ruleset activations are themselves approval subjects (the finance manager proposes, the owner approves), effective-dated and never retroactive. Each entity has an auto-approval ceiling for RULE matches.
- Pending approvals send reminders and escalate after N business days through the email outbox. Every decision is audited with the threshold that applied.

### 8.3 Audit log

- `audit_event` is append-only and written in the same transaction as the change, unchained, with `created_xid = pg_current_xact_id()`. It records the actor (user, role, and kind: HUMAN, RULE, AI or SYSTEM), the action and subject, a before/after diff for documents, the correlation id and the time.
- From R2, a single-runner chainer (holding a DB lease) links only rows with `created_xid < pg_snapshot_xmin(pg_current_snapshot())`, in id order; that cutoff guarantees the rows are committed and final. It sets `chain_seq`, `prev_hash` and `hash` once: the app role has column-level UPDATE on those three columns only, and a trigger allows only NULL → value. Business transactions therefore never wait on a tenant-wide lock.
- The verify endpoint recomputes the chained prefix and reports the unchained tail (the chainer lag). The app role cannot update or delete anything else. Auditors can export the log.

### 8.4 Performance targets and data volumes

| Dataset | Content (generator parameters; assumptions) | Used for |
|---|---|---|
| Demo seed, R1 (per sandbox) | One Egyptian entity in Finance-ops mode; 4 months; about 6k orders; 3 fictional couriers, one of them an aggregator; 2 bank accounts; about 90 statements in 3-4 layouts, including one corrected re-issue; go-live files; about 40k postings; planted anomalies with labels | R1 tour, demo |
| Demo seed, R2 additions | The Egyptian entity in Books mode; a KSA entity (3 months); own riders and a cash box; one platform wallet, one marketplace and one card gateway; about 400 bills; about 100 expense claims; payroll and stock snapshots | R2 tours, demo |
| Scale pack (one benchmark tenant, generated on demand, never in the default seed) | 12 months; 600k orders; about 4M postings; about 1.2M statement lines; about 60k bank lines | Benchmarks only |

Scripts measure these targets on the dev PC under the compose memory limits, and publish them with hardware, commit and date. Until then they are goals, not claims.

| Operation | Dataset | Target |
|---|---|---|
| First boot to ready, including building the seed template | Demo | ≤ 3 min, checked by `demo-gate.sh` |
| Open the demo, including the sandbox claim | Demo | p95 ≤ 2 s with a warm pool |
| Sandbox clone (background) | Demo | ≤ 10 s |
| List endpoints (keyset pagination, 50 rows) | Scale | p95 ≤ 300 ms |
| Courier XLSX ingestion, 50k rows (parse, verify, stage) | Scale | ≤ 20 s |
| CSV ingestion, 200k rows | Scale | ≤ 15 s |
| Set-based posting with the balance trigger on and open items maintained | Scale | ≥ 5,000 postings/s |
| Auto-match 20k lines against open items | Scale | ≤ 30 s, with ≤ 200 ms per subset-sum case |
| Trial balance as of any date | Scale | p95 ≤ 1.5 s |
| VAT return build, one month | Scale | ≤ 5 s |
| 13-week forecast run | Scale | ≤ 10 s |
| Cockpit (reads `open_item`) | Scale | p95 ≤ 1 s |
| Journal numbering lag and audit chainer lag during the month-end rush | Scale | ≤ 5 s and ≤ 10 s |

Benchmarks never run while another project on the shared machine is building.

### 8.5 Reliability and data integrity

- **Idempotency.** Every portal command, webhook and upload carries an Idempotency-Key with a stored fingerprint; the same key with a different body returns 422.
- **Exactly-once posting.** `UNIQUE (business_event_id, generation)` on journal, and `reverses_journal_id UNIQUE`, so a journal is reversed at most once. A trigger accepts generation n+1 only if generation n has been reversed, which leaves at most one live journal per event. A repost runs as a batch command with an idempotency key per (ruleset version, entity, period).
- **Inbox and outbox.** Section 3. Exponential backoff, dead-letter and a replay view.
- **Optimistic concurrency.** ETag and If-Match on bills, claims, templates, rulesets, contracts and match proposals.
- **Errors.** Triggers raise custom SQLSTATEs (for example `MZ001` period closed, `MZ002` unbalanced journal, `MZ003` open item would cross zero, `MZ004` segregation of duties). Each maps to a problem+json type, such as `/problems/period-closed` with the period id. The database's message is never echoed to the client.
- **Concurrency tests.** A `ConcurrencyIT` suite (virtual threads and Testcontainers) is part of the R1 exit: N parallel approvers on one match (exactly one wins); duplicate webhook deliveries in parallel (one business event); parallel allocations to one open item (never over-cleared); parallel posting workers (numbers gapless after the numbering job).
- **Money arithmetic.** Amounts are `long` minor units, never `double`; BigDecimal only at parse boundaries; explicit rounding modes; residue allocated by largest remainder; FX rounding differences to a dedicated account (section 4.7).
- **Time.** Timestamps are stored in UTC. Business dates are `LocalDate` values in the entity's time zone (Africa/Cairo, Asia/Riyadh), taken from the tenant's business clock.

### 8.6 i18n: English-first with Arabic data

- The UI is in English, and every UI string goes through an i18n catalog from R1, so adding Arabic later is a translation task. Dates and numbers are formatted with `Intl` and the entity locale. Arabic data is rendered with `dir="auto"` and Tailwind logical properties. There is no global RTL toggle, per the portfolio rule.
- Master data is bilingual: `name_en` and `name_ar` on accounts, report lines, tax codes, parties, dimensions and close-task templates; the EG and KSA packs are seeded in both. Print views take `lang=en|ar|bilingual`, with `dir="rtl"` only on the print root. Exports carry both names. Arabic prints of the trial balance and the VAT return are in the R2 screenshot checks. Whether a client's statutory records must be in Arabic is checked per client; this document makes no claim about it.
- Imported text is canonicalized: NFKC; U+200E, U+200F, U+061C and NBSP stripped; alef, yaa and taa marbuta forms unified, for matching only; Arabic-Indic and Extended Arabic-Indic digits mapped to ASCII; '٫' and '٬' handled as decimal and thousands separators.
- Search uses `pg_trgm` on generated normalized columns.
- Bilingual documents (evidence packs, statements of account, vouchers, remittance advice, withholding notices) are print-styled HTML. Java renders the digits, Latin or Arabic-Indic per document. Fonts are bundled locally.
- Currencies are formatted from their ISO 4217 minor units: 2 decimals for EGP and SAR, 3 for KWD, BHD and OMR. Tabular numerals everywhere.
- **Calendars** are per-entity data: weekends and holidays only, with defaults marked "verify per client". Egypt has a Friday-Saturday weekend, which is also the bank weekend [T13]; KSA has a Friday-Saturday weekend. Public holidays and Eid closures are data and shift remittance and payment dates. Every Mizan deadline counts business days; there are no business-hour clocks.

### 8.7 Accessibility

- The target is WCAG 2.2 AA.
- The workbench, approvals, the mapper and the diff view work fully from the keyboard, with visible focus.
- Data tables use proper table semantics.
- Status is never shown by color alone; an icon and text go with it.
- Screen readers announce amounts with their currency.
- `prefers-reduced-motion` turns off the waterfall animation.
- The Playwright tours run axe checks on the key screens.

### 8.8 Online-only apps

- The portal and the back-office are online-only. There is no service worker, no IndexedDB queue and no install prompt. Offline capture is Tasyeer's and Sanf's pattern, and it adds little to finance work.
- Duplicate submissions are handled on the server: every portal command and upload carries an Idempotency-Key.

### 8.9 Security and privacy

- **Authentication modes.** `app.auth.mode=demo|prod`, the portfolio's names.
  - `demo` keeps the portfolio's one-click persona logins.
  - `prod` has no persona logins (startup fails if they are enabled in it); from R2a it has invited users with Argon2id passwords, TOTP enrollment, an idle timeout and audited logins.
  - From R2a, in both modes, a step-up (a TOTP entered within the last 5 minutes) guards payment-run release, bank-detail approval, period reopening and grants that carry money permissions. The demo shows each persona's seeded TOTP in a panel labeled "demo authenticator".
  - A JWT in an HttpOnly cookie, CSRF through `CookieCsrfTokenRepository`, and same-origin everywhere. Portal sessions have their own audience and a shorter lifetime.
- **Field encryption.** Connector secrets, supplier IBANs, and customer names, phones and payee details are envelope-encrypted with AES-GCM (key from the environment, a key id per row for rotation). HMAC blind indexes serve matching and duplicate detection, and screens show only the last four digits of an IBAN. Decryption happens only in payment-file generation and refund payment, behind a permission, and every full read is audited.
- **Money controls.** RLS by tenant, entity and party; segregation of duties in the domain and the DB; dual control with cooling-off on bank details; hashed payment files. Nothing moves money live.
- **Files.** Size caps, POI ZipSecureFile limits and XXE-safe XML parsers (camt.053, pain.001, UBL); CSV injection escaped on every export; content sniffing on uploads; images re-encoded with metadata stripped. Documents are stored in Postgres: rows under RLS, bytes deduplicated by SHA-256 in `document_blob`, at most 25 MB each, with a document-store size metric.
- **Webhooks.** HMAC verification, timestamp tolerance, and replay protection by event id.
- **Privacy.** PII is masked before any AI call. The hosted demo accepts synthetic files only and auto-deletes uploads. A real audit runs locally (`docker compose up`; nothing leaves the machine). SECURITY.md covers Egypt's PDPL (Law 151 of 2020) and Saudi Arabia's PDPL. Retention periods for documents and the audit log are per-country-pack data marked "verify".
- **Secrets.** No secrets in code, configuration, fixtures or images.
- **Rate limits.** In-process token buckets on the portal and webhook endpoints (a single API instance).

### 8.10 Observability and operations

- Micrometer metrics on the Prometheus endpoint, including business metrics: statements verified, match rate, exceptions opened and recovered, queue depth, outbox lag, numbering lag, chainer lag and document-store size.
- Structured JSON logs with correlation id and tenant id; health and readiness probes.
- `scripts/demo-gate.sh` and Playwright traces.
- **Backup and exit.** `scripts/backup.sh` runs a nightly `pg_dump` in custom format with rotation. `scripts/restore-drill.sh` restores into a scratch database and runs the invariant queries; CI runs it on the demo seed. A tenant export job writes journals, open items, master data and documents to a zip with a manifest of SHA-256 hashes, so a client can leave with its data.

### 8.11 Infrastructure footprint

- The compose file has `db`, `api` and `web` only.
- **Extra component: none.** Mock providers, the job queue, the outbox, the scheduler and the documents all live in api and Postgres.
- Memory limits follow PORTFOLIO.md (api 1536m, Postgres 768m). Host ports are 5434, 8082, 5174 and 3002.

## 9. Technical showcase map

| Skill | Where it is demonstrated |
|---|---|
| Domain modeling with records and sealed types | Money (minor units plus currency), the posting-rule AST (including REVALUATION, REALIZED_FX and FX_ROUNDING lines), canonical statement lines per kind, matching strategies, exception and claim types, the template DSL |
| Transactions and invariants enforced by the database | The two-rule balance trigger over transition tables; the closed-period trigger; open-item balances that never cross zero; one live journal per event and one reversal per journal; segregation-of-duties triggers; the owner/app role split; custom SQLSTATEs |
| Concurrency | Set-based posting with open-item keys sorted to avoid deadlocks; deferred gapless numbering by a single runner under a per-entity advisory lock; the asynchronous audit chainer with an xmin cutoff; a leased review queue; ETag/If-Match; `ConcurrencyIT` on virtual threads; the month-end rush |
| State machines | Import file, statement, template, ruleset, shipment money state, bank line, match, exception, claim, go-live, bill, payment run, payment, vendor bank account, customer refund, period, close task, VAT return |
| Rules engines | Posting rules, bank rules, the approval matrix, provider contracts and rate cards, claim caps and windows, tax codes and box mappings, close checks, expense policies, the late-posting router |
| Algorithms with budgets | Meet-in-the-middle subset-sum with ambiguity detection; fee-netted many-to-many matching; candidate generation with `pg_trgm`; lag quantiles; largest-remainder allocation |
| Async and scheduled processing | The transactional event inbox; the work queue; schedulers holding DB leases (ETA sync, claim deadlines, approval reminders, journal numbering, the audit chainer, forecast, sandbox pool, the daily flash); SSE progress |
| Integration patterns | HMAC webhooks with dedupe and ordering guards; a paged, rate-limited, resumable sync; MT940, camt.053, pain.001 and UBL 2.1; a mapping SPI for accounting exports; a journal feed API |
| Data engineering | Streaming XLSX (POI event API), COPY staging, `unnest` batch inserts, data-modifying CTEs, Unicode and Arabic canonicalization |
| SQL and reporting | Window functions, GROUPING SETS and ROLLUP, recursive CTEs, LATERAL joins, `percentile_cont`, keyset pagination, partial indexes on `open_item`, frozen period balances, business-day functions |
| Security | RLS by tenant, entity and party; RBAC and segregation of duties in the domain and the DB; step-up TOTP; envelope encryption with blind indexes; CSRF with a cookie JWT; file hardening; dual control; a hash-chained audit log |
| Multi-tenancy | FORCE RLS from V1, role separation, a dedicated cloner role, a sandbox pool with deterministic UUID remapping, a per-tenant business clock |
| Modular monolith | A schema per module, `v_*` views as SQL contracts with a CI test, `ApplicationModules.verify()`, a transactional inbox instead of the Modulith registry, module flags per entity mode |
| API design | OpenAPI-first with generated TypeScript types; one typed endpoint per command and per report; problem+json types mapped from SQLSTATEs; idempotency keys; ETags; cursor pagination |
| Testing | Seeded model-based ledger tests against a reference ledger (1,000 sequences covering FX, late events, reopen, repost and reversal; the failing seed is printed); `ConcurrencyIT`; subset-sum checked against brute force; golden files for parsers and payment files (XSD); Testcontainers; RLS isolation tests for tenant, entity and party; the module-flag and SQL-contract tests; Playwright tours with an AI-off matrix; a test that disables the guard and proves the gauges turn red; the restore drill |
| Performance engineering | The scale pack, day-1 spikes with stamped artifacts, hot queries reviewed with EXPLAIN |
| Frontend engineering | Virtualized tables, a keyboard-first workbench, the connector-line overlay, the template mapper over a spreadsheet grid, the statement diff view, print CSS for bilingual documents |
| AI engineering (optional) | The AiGateway port with live, mock and off modes and a tenant flag; content-based PII masking; fixture replay through the real validators; oracle verification; metering and budgets; evals against the deterministic pipeline with Wilson bounds |

## 10. Scale targets and an honest complexity budget

### 10.1 Scale targets

| Measure | Portfolio band | R1 | R2 | R3 |
|---|---|---|---|---|
| Functional modules | 10-14 | 9: Ledger, Posting rules, Commerce sync, Statement intake, Settlements, Banking, Disputes, plus tax codes and a reporting subset | 13 | 13 (plus the AI gateway) |
| Roles | 5+ | 7 back-office | 9 (plus employee and supplier) | 9 |
| Client apps | 2 | Back-office | Back-office and portal | Same |
| Tables | about 35-60 | 45 | 57 | 59 (2 come from the AI spec) |
| REST endpoints | 80-150 | about 81 | about 142 | about 147 |
| Screens | 25-45 | 26 | 42 | 44 |
| State machines | | 11 | 18 | 18 |
| Playwright tours | 1 per release | R1 | R1, R2a, R2b, R2c | All five, plus the AI-off matrix |
| Country packs | | EG | EG, KSA | Same |

### 10.2 Table inventory (59)

Unmarked tables arrive in R1.

| Module | Tables |
|---|---|
| Platform (17) | tenant (sandbox state, business date, AI flag), legal_entity (country pack, mode, cut-over, go-live state), app_user (local-auth credentials), role_grant, approval_policy, approval_request, approval_decision, audit_event, party, party_bank_account (R2a), business_calendar, work_item, idempotency_key, connector, webhook_inbox, document, document_blob |
| Ledger (7) | account, journal, posting, fiscal_period, period_balance, fx_rate, open_item |
| Posting rules (2) | posting_ruleset, business_event |
| Commerce sync (6) | sales_order, sales_order_line, shipment, product, product_cost, customer_refund (R2a) |
| Statement intake (4) | import_file, import_template, statement, statement_line |
| Settlements (2) | provider_contract, rate_card_line |
| Banking, cash and reconciliation (4) | money_account, bank_rule, match_group, match_item |
| Disputes and recoveries (4) | exception_item, claim, recovery, recovery_allocation |
| Payables, payments and employee spend (4, R2a) | bill, bill_line, payment_run, payment |
| Tax and e-invoice evidence (3) | tax_code, vat_return (R2b), e_invoice_document (R2a) |
| Treasury (1, R2c) | forecast_run (weekly lines as a JSON snapshot) |
| Profitability (1, R2c) | order_margin |
| Period close (2, R2b) | close_task, recurring_journal |
| Reporting and exports (0) | Exports are document rows with a unique subject key |
| AI (2, R3) | ai_call, ai_trace_event |

Sum: 17 + 7 + 2 + 6 + 4 + 2 + 4 + 4 + 4 + 3 + 1 + 1 + 2 + 0 + 2 = 59.

The count stays near 60 by reuse, not by leaving things out:
- One intake pipeline carries every inbound file: statements of all kinds, courier responses, go-live files, payroll, stock snapshots, ad spend, issued-document ids and reported balances. Their canonical lines share `statement_line` (common columns plus a typed JSONB payload).
- A cash count is the cash box's statement. An advance, a prepayment, a refund and a tax payment are payments; an expense claim is a bill.
- The COD history is a JSON array on the shipment; the zone map is JSON on the contract; dimensions, expense policies and close templates are typed JSON settings with bilingual names.
- Delegation is a time-boxed role grant. Payment files and exports are documents. The audit chain lives in columns of `audit_event`.

### 10.3 Endpoint budget

One endpoint is one HTTP method plus path. Each command (`POST /bills/{id}/submit`, `POST /payment-runs/{id}/release`) and each report (`GET /reports/statement-of-account`) is its own typed endpoint with its own DTO and problem types. Approvals are decided through one typed resource, `POST /approval-requests/{id}/decisions`, for every subject. Mock-provider endpoints are not counted. SPEC v2 fixes the exact list; these budgets are ceilings.

| Module | R1 | R2 | R3 | Total |
|---|---|---|---|---|
| Platform and demo (sessions, personas, clock, users, grants, approvals, audit, settings, parties, calendars, connectors, webhook inbox, outbox, documents, meta) | 20 | 3 | 0 | 23 |
| Ledger and go-live | 12 | 2 | 0 | 14 |
| Posting rules | 2 | 3 | 0 | 5 |
| Commerce sync | 5 | 3 | 0 | 8 |
| Statement intake | 10 | 0 | 0 | 10 |
| Settlements | 4 | 2 | 0 | 6 |
| Banking, cash and reconciliation | 10 | 2 | 0 | 12 |
| Disputes and recoveries | 10 | 1 | 0 | 11 |
| Payables, payments and employee spend | 0 | 16 | 0 | 16 |
| Tax and e-invoice evidence | 1 | 8 | 0 | 9 |
| Treasury | 0 | 2 | 0 | 2 |
| Profitability | 0 | 2 | 0 | 2 |
| Period close | 0 | 7 | 0 | 7 |
| Reporting and exports | 7 | 4 | 0 | 11 |
| Portal | 0 | 6 | 0 | 6 |
| AI and Proof | 0 | 0 | 5 | 5 |
| **Total** | **81** | **61** | **5** | **147** |

### 10.4 Screens (44)

| # | Screen | App | Main users | Release |
|---|---|---|---|---|
| 1 | Landing page and persona picker | Public | Visitors | R1 (polished in R3) |
| 2 | Cockpit | Back-office | Owner, finance manager | R1 |
| 3 | Approvals inbox | Back-office | Approvers | R1 |
| 4 | Go-live (imports, tie-outs, approval) | Back-office | Accountant, finance manager | R1 |
| 5 | Orders and shipments | Back-office | Analyst | R1 |
| 6 | Order money journey | Back-office | Analyst, owner | R1 |
| 7 | Import center | Back-office | Analyst | R1 |
| 8 | Template mapper | Back-office | Analyst | R1 |
| 9 | Statement detail and revision diff | Back-office | Analyst | R1 |
| 10 | Providers and contracts (rate cards, terms, caps, windows) | Back-office | Finance manager | R1 |
| 11 | Matching workbench | Back-office | Analyst, checker | R1 |
| 12 | Money accounts and bank rules | Back-office | Finance manager, treasurer | R1 |
| 13 | Bank reconciliation statement | Back-office | Accountant, auditor | R1 |
| 14 | Exceptions (including the expiring-claims queue) | Back-office | Analyst | R1 |
| 15 | Claim detail (responses, recoveries, allocations) | Back-office | Analyst, finance manager | R1 |
| 16 | Evidence pack (print view) | Back-office | Analyst | R1 |
| 17 | Chart of accounts | Back-office | Accountant | R1 |
| 18 | Journals (list and detail) | Back-office | Accountant, auditor | R1 |
| 19 | Trial balance and GL detail | Back-office | Accountant, auditor | R1 |
| 20 | Reports hub (aging, statements of account, reconciliation status; daily flash from R2b) | Back-office | Everyone | R1 |
| 21 | Posting rules viewer (editor and simulation in R2b) | Back-office | Finance manager | R1 |
| 22 | Exports and journal feed (with the tie-out) | Back-office | Accountant | R1 |
| 23 | Settings (entity, mode, calendar, approval matrix) | Back-office | Admin, finance manager | R1 |
| 24 | Users and role grants | Back-office | Admin, owner | R1 |
| 25 | Audit log | Back-office | Auditor, admin | R1 |
| 26 | Integrations (connectors, webhook inbox with replay, email outbox) | Back-office | Admin, analyst | R1 |
| 27 | Bills (list with a detail drawer) | Back-office | Accountant | R2a |
| 28 | Payment runs and payments (cheques included) | Back-office | Accountant, treasurer | R2a |
| 29 | Vendors and bank-detail changes | Back-office | Accountant, owner | R2a |
| 30 | Employee spend (advances, claims, cash-box counts) | Back-office | Treasurer, finance manager | R2a |
| 31 | Customer refunds | Back-office | Accountant, finance manager | R2a |
| 32 | Scorecards and leakage | Back-office | Finance manager, owner | R2a |
| 33 | VAT returns | Back-office | Finance manager | R2b |
| 34 | E-invoice documents and coverage | Back-office | Accountant, finance manager | R2b |
| 35 | Close checklist and late postings | Back-office | Finance manager | R2b |
| 36 | Financial statements (print views) | Back-office | Owner, auditor | R2b |
| 37 | Treasury forecast | Back-office | Treasurer, owner | R2c |
| 38 | Profitability explorer | Back-office | Owner | R2c |
| 39 | Portal home | Portal | Employees, suppliers | R2a |
| 40 | My advances and expense claims (and team approvals for line managers) | Portal | Employees | R2a |
| 41 | Supplier bills, payments and statement of account | Portal | Suppliers | R2a |
| 42 | Supplier profile and bank-detail change request | Portal | Suppliers | R2a |
| 43 | AI usage and traces | Back-office | Admin | R3 |
| 44 | Proof page | Public | Visitors, reviewers | R1 minimal, R3 complete |

### 10.5 Honest complexity budget

**Honest reading.** Tables sit just under the band's top, endpoints near it, screens at 44 of 45. This works only because each release must be green before the next starts, R1 alone is a usable product (Finance-ops mode), and the cut order below is decided in advance. R1 holds 45 of 59 tables and about 81 of 147 endpoints, so it gets the largest share of effort.

| Work item | Size | Share of effort (planning estimate) | Release | Why it is hard |
|---|---|---|---|---|
| Data generator: all sources, layouts, shipment kinds, labeled anomalies, the held-out configuration | L | 6% | R1, extended later | The demo, the tests and the evals depend on it |
| Ledger, posting engine, open items, multi-currency model, numbering, go-live | L | 12% | R1 | Set-based posting with statement-level triggers; generations and reversals; tie-outs |
| Statement intake and the template mapper UI | XL | 11% | R1 | Two-pass POI streaming, merged headers, Arabic text, the oracle, revisions, the mapper's UX |
| Settlements: contracts, fee audit, shipment kinds, negative nets | M | 7% | R1 | Rounding, COD history, aggregators |
| Matching engine and workbench | L | 8% | R1 | Subset-sum budgets and ambiguity; the leased review queue; connector lines |
| Disputes: caps, windows, response files, recoveries | M | 5% | R1 | Allocation invariants and timers on the business clock |
| Platform: tenancy and entity RLS, demo sessions and clock, cloning, approvals, audit, auth | L | 8% R1 + 3% R2 | R1, R2 | Everything depends on it |
| Payables, payments, employee spend, pain.001, portal | L | 14% | R2a | Cross-cutting approval rules; XSD validation; party RLS |
| Tax, e-documents, VAT return, close | L | 10% | R2b | Regulatory detail; late postings; locks |
| KSA, platform wallets, marketplace, gateway, treasury, profitability | M | 8% | R2c | Breadth of data shapes; statistics and provenance |
| AI features, evals, Proof page, polish | M | 8% | R3 | Fixtures, oracles, held-out evals, honest labels |

Release split: about 57% R1, 35% R2, 8% R3.

**Kept simple on purpose.**
- No optimizer anywhere: payment runs and forecasts are rules and statistics.
- One store connector per release, one card gateway, one marketplace shape, one export template.
- Payroll, stock and fixed assets arrive as imported files or recurring journals.
- Reports are a fixed set with typed endpoints; there is no report builder.
- Business days only; no business-hour clocks.

**Cut order if a release runs late** (the first item is cut first):
- R2:
  1. camt.053 (MT940 and the bank XLSX template stay);
  2. the BNPL payout layout;
  3. the cash-flow statement (indirect method);
  4. XML extraction from PDF/A-3 (UBL XML upload stays);
  5. email subscriptions for the daily flash (the print view stays);
  6. landed-cost allocation and the inventory true-up (imported SKU costs stay);
  7. forecast scenarios and WAPE tracking (the P10/P50/P90 forecast stays);
  8. the marketplace statement;
  9. the KSA entity with Salla and the gateway (R2c then ships an Egypt-only forecast and profitability);
  10. the audit hash chain (append-only stays).
- R3:
  1. AI feature B;
  2. analytics polish (the waterfall animation);
  3. landing-page polish.

**Never cut:**
- the ledger invariants (both balance rules, closed periods, open items, one live journal per event);
- go-live with tie-outs;
- intake hardening, the oracle and statement revisions;
- matching, including subset-sum;
- maker-checker and segregation of duties;
- claims through to recovery;
- bill → approval → payment file;
- close with DB-enforced locks and late postings;
- RLS (tenant, entity, party) and the sandbox pool;
- `ConcurrencyIT`, the release tours and the AI-off matrix.

### 10.6 Lanes for agent teams

Each release starts by agreeing its Flyway schema (per module schema and its `v_*` views) and its OpenAPI contract. Lanes are vertical: each owns its modules end to end, from migration and API to screens and its tour steps. Lane D owns the shell, the design system and a component kit (virtualized table, money cell with tabular numerals, status chip with icon and text, drawer, print layout), shipped in R1's first week, plus the two complex widgets and the landing page. `ApplicationModules.verify()` and the SQL-contract test keep the lanes from coupling.

| Lane | R1 modules | R1 screens (section 10.4) | R1 tour steps (section 11) |
|---|---|---|---|
| A | Platform, Ledger, Posting rules, go-live | 3, 4, 17, 18, 19, 21, 23, 24, 25 | 1, 2, 14, 15 |
| B | Generator (including the held-out configuration), Commerce sync, Statement intake | 5, 6, 7, 8 (with lane D's grid), 9, 26 | 4, 5, 6, 7 |
| C | Settlements, Banking, Disputes, Reporting and exports | 2, 10, 11 (with lane D's connector lines), 12, 13, 14, 15, 16, 20, 22 | 3, 8, 9, 10, 11, 12, 13 |
| D | Shell, design system, component kit, mapper grid, connector-line overlay | 1 | Tour scaffolding and axe checks |

## 11. Release plan

This plan replaces the P0/P1 split of PORTFOLIO.md section 5.3 for this repo (a proposed shared-rule change, listed in the status block). The hour-one gate, the contract-first step and `scripts/demo-gate.sh` stay. Every release ends with `demo-gate.sh`: `docker compose -p mizan down -v`, `up --build`, wait for health, run that release's tours (locally on Edge, in CI on Chromium), and regenerate the README numbers (and, from R3, the Proof page numbers) from artifacts. No R2 work starts before the R1 gate is green, and no R3 work before the R2 gates are green.

**R1 day-1 spikes.** Mizan's risky bets are proven before the lanes start, with pass or fail thresholds and stamped artifacts. If any spike fails, R1 is re-scoped first.
- (a) Set-based posting: one `INSERT ... SELECT FROM unnest` with the two-rule balance trigger on and `open_item` maintained in the same statement, at ≥ 5,000 postings/s on a scale-pack slice.
- (b) Seed and clone: the R1 seed template builds through the real services within the boot budget, and a clone completes in ≤ 10 s under the 768 MB Postgres limit.
- (c) The hard layout (two-row merged Arabic headers, a summary sheet) parses with the POI event API to a golden output.
- (d) Subset-sum at the candidate cap stays within 200 ms per case and agrees with brute force on small sets.

### R1: COD order to cash, booked and reconciled (Finance-ops mode)

**Goal.** A merchant could go live on Mizan and run courier COD reconciliation, bank proof and recovery on it, exporting balanced, tied-out summarized journals to its existing books.

**Modules.**
- **Platform:** tenancy with tenant, entity and party RLS; demo sessions, the business clock and the sandbox pool; personas; role grants; approvals (match checking, UNVERIFIED spot checks, write-offs, revisions after BANKED, go-live, money-permission grants); the audit log (unchained); the event inbox, work queue and outbox; business days; documents with blob dedupe; the integrations hub with the Shopify-shaped mock; the email outbox.
- **Egypt country pack:** a bilingual chart of accounts, and tax codes for sales and fees.
- **Ledger:** go-live, open items, the numbering job, the multi-currency model, late-posting routing.
- **Posting rules:** the seeded system ruleset and a viewer.
- **Commerce sync:** shipment kinds, COD history, partial deliveries, refusal fees; the go-live backfill of orders still open at cut-over.
- **Statement intake:** the baseline and the manual mapper; 3-4 courier layouts, an aggregator, the Egyptian-bank XLSX template, MT940; courier response files; revisions.
- **Settlements:** courier and aggregator contracts, the fee audit, overdue detection, negative nets.
- **Banking:** all five strategies, the leased review queue, bank rules, the reconciliation statement.
- **Disputes:** claims with caps and windows, response files, recoveries, write-offs, expiry.
- **Reporting subset:** cockpit, static waterfall, cash-at-courier aging, courier statements of account, reconciliation status, bank reconciliation statement, trial balance, GL detail, audit log explorer, the generic journal export and feed with the tie-out.
- **Landing page** (first version).
- **Proof page** (minimal): invariant gauges, RLS coverage and test counts, all from stamped artifacts.
- **AI off:** the api boots with `app.ai.mode=off` and `GET /api/meta/ai` reports `off`; no AI code exists yet.

Not in R1: a second store connector, CSV order import, ruleset simulation and the editor, camt.053, the KSA entity, and anything AI.

**Exit criteria.**
- `scripts/demo-gate.sh` passes from a clean state, and the R1 tour is green.
- The invariant queries return zero.
- Passing tests: the model-based ledger tests (including FX, late events, repost and reversal sequences); `ConcurrencyIT`; RLS isolation for tenant and entity, the principal-kind fence for staff, portal, system and missing-principal sessions, and coverage of every relation the app role can read; the module-flag test (Books-only endpoints return 404 in Finance-ops mode); the SQL-contract test; `ApplicationModules.verify()`; the break-the-guard test (disable the balance trigger in a scratch DB and prove the invariant query catches it); one test per state machine replaying the tour's transitions; the restore drill on the seed.
- The OpenAPI contract is published, with generated TypeScript types, and regenerating them shows no diff.
- The minimal Proof page renders the invariant gauges, RLS coverage and test counts from stamped artifacts.
- ADRs: 001 (the invariant), multi-currency posting model, open items derived from the ledger, posting-rule AST and generations, go-live and opening balances, module schemas and SQL contracts, the event inbox (no Modulith registry), demo session and clock, sandbox cloning, documents and blob dedupe, journal numbering, entity modes and module flags.

**Acceptance tour: `e2e/tours/r1-cod-order-to-cash.spec.ts`**
1. Open the landing page, choose "Open the demo", and pick the accountant. A sandbox is claimed, and the header shows "Simulated data" and the business date. The step first asserts that AI is off: `/api/meta/ai` reports `off` and no AI control is rendered.
2. **Go-live.** The entity's go-live is IMPORTED: the opening trial balance and the couriers' pending-COD exports are loaded. The accountant runs the tie-outs, which turn green (TIED_OUT), and submits; switch persona to the finance manager (same sandbox), who approves. The opening journal posts and the opening period closes.
3. Switch to the analyst. The cockpit's "Cash at couriers" and "Unexplained COD gap" equal the report API's values.
4. A seeded delivered COD order shows its delivery journal and its open Cash-at-courier item in the money journey. An exchange and a return pickup net correctly in the waterfall.
5. Upload a statement in a known layout. The template is auto-selected and the badge reads "Summary totals match". It clears pre-go-live AWBs with zero UNKNOWN_SHIPMENT. Re-uploading the same file reports that it was already imported.
6. Upload the hard never-seen layout. The baseline fails in red. In the mapper, map the columns and choose the date format, digit set, sign convention and summary-sheet locator; the oracle passes; activate; the statement posts. The legitimate COD edit, partial delivery and refusal fee raise no exception, the planted short collection does, and the two planted fee overcharges show expected and charged amounts.
7. Upload the courier's corrected re-issue of an earlier statement. The diff view lists the changed AWBs, and only the difference posts.
8. Import the seeded bank XLSX with Arabic narrations. Auto-match progress streams over SSE. One credit is matched to three remittances by subset-sum, with connector lines; one ambiguous case waits in review.
9. The analyst proposes a manual match for a leftover, and their Approve button is disabled. Switch to the finance manager, who claims it from the queue and approves with the keyboard; the clearing journal appears.
10. Create a claim from the delivered-not-remitted exceptions; the claimable amounts show the contract cap. Open the bilingual evidence pack, download the CSV (the test checks that no cell starts with an unescaped `=`, `+`, `-` or `@`), send it to the simulated outbox, and record the courier's acknowledgement.
11. Import the courier's response file: two lines ACCEPTED, one REJECTED with a reason code. Record the courier's credit note for the accepted total; it allocates automatically and the claim moves to SETTLED. The finance manager accepts the rejection, and the claim is CLOSED. "Recovered this month" rises by the amount the API computes.
12. Advance the business clock by 10 business days. A planted exception passes its claim window, becomes EXPIRED and proposes a write-off.
13. Export the period's summarized journals as the generic CSV. The tie-out shows exported control totals equal to Mizan's balances, and bank-side journals are excluded.
14. The trial balance balances, the invariants endpoint returns zero for every check, and the cockpit gap has dropped by exactly the matched and recovered amounts. The minimal Proof page shows the invariant gauges at zero, full RLS coverage and the test counts.
15. "Reset demo" gives a fresh sandbox showing the seed values and the seed's business date.

### R2: run the finance department (Books mode)

R2 has three milestones. Each has its own tour file, starts from a fresh sandbox with seeded preconditions, and is its own gate. R2 exits when all three tours and the R1 tour are green. From R2 the seed's Egyptian entity runs in Books mode; Books mode is a superset, so the R1 tour still applies.

- **R2a, pay and spend:** Payables, payments and employee spend; ETA received documents as draft bills; the portal for employees and suppliers; customer refunds; the cash box and own riders; card statements; payroll import; local auth mode and step-up; delegation and approval reminders; scorecards, the leakage report and the courier balance tie-out; statements of account for suppliers and employees.
- **R2b, tax and close:** the VAT return with its settlement journal; withholding settlement; the fee-invoice tie-out; output-document coverage for Egypt; close with accruals, FX revaluation, the inventory true-up, late postings and last-in-first-out reopening; P&L and balance sheet; the Zoho Books export; the posting-rules editor and simulation; the audit chainer; camt.053; the daily flash.
- **R2c, cash and margin:** the KSA entity (Salla-shaped store, platform-wallet chain, UBL bills, QR checks, output coverage from Salla references); card-gateway payouts and the BNPL layout; the marketplace statement; the treasury forecast; profitability with landed cost; the group cash tile.

**Exit criteria.**
- The R2a, R2b and R2c tours are green, and the R1 tour is still green.
- Closing a seeded month passes every auto-check.
- VAT return drill-downs tie to the ledger.
- A supplier cannot read another supplier's bills (party RLS test).
- `ConcurrencyIT` adds parallel decisions on one approval level and parallel release attempts on one run.

**Acceptance tour: `e2e/tours/r2a-pay-and-spend.spec.ts`**
1. The mock ETA sync turns a received three-line invoice into a DRAFT bill with vendor, lines, tax codes and suggested accounts; evidence reads VALID. A supplier credit note arrives the same way.
2. The accountant codes and submits the bill; the finance manager approves, and the accountant cannot. The owner approves the bill above the second threshold.
3. The admin tries to grant themselves the finance-manager role and is refused with a segregation-of-duties problem type. Granting the role to the accountant instead becomes a pending approval for the owner.
4. The supplier (portal) requests a bank-detail change. The accountant records the call-back, and the owner approves with step-up (the demo authenticator panel). The vendor shows COOLING_OFF and is skipped by the next run.
5. The accountant proposes a payment run: the credit note reduces the vendor's total, and one vendor is paid by post-dated cheque. The finance manager approves. The treasurer generates an XSD-valid pain.001, whose hash is shown, and releases it with step-up. The approver cannot release it, and a user who holds both the accountant and treasurer roles cannot release a run they prepared.
6. A bank statement with the run's debit is imported. Payments become CLEARED and bills PAID. The supplier portal shows "Paid", the remittance advice with its withholding line, and the statement of account.
7. The employee requests an advance; the line manager approves it in the portal, then finance; the treasurer pays it from the cash box. The employee uploads two receipts and submits a claim; a second submission with the same Idempotency-Key is deduplicated. The claim is approved and settles the advance, the remainder is returned to the cash box, and the cash count balances.
8. A customer refund for a returned COD order is approved within limits and paid in a run; Sales returns and Output VAT are reversed.
9. The courier scorecard and the leakage report render, and the courier balance tie-out flags a difference against the reported wallet balance.

**Acceptance tour: `e2e/tours/r2b-tax-and-close.spec.ts`**
1. The fee-invoice tie-out matches one courier's fee invoice and reclassifies its VAT; the seeded missing invoice is listed by the close check.
2. Output-document coverage flags the planted DELIVERED_WITHOUT_DOCUMENT and RETURN_WITHOUT_CREDIT_DOCUMENT cases, and the "VAT return vs authority documents" report renders.
3. The finance manager builds the Egypt VAT return, drills from a box down to the reverse-charged ad charge on the company card, and locks it: the settlement journal posts and a TAX payment request appears. The return is marked filed with a typed reference.
4. The close auto-checks run, and one fails on a planted unreconciled bank line. The analyst fixes it and the checks pass. The accrual, the FX revaluation and the inventory true-up run; then soft close, then close.
5. A delayed OrderDelivered webhook dated in the closed month is replayed. It posts into the next open period with `late = true` and appears in the late-postings report.
6. Posting a manual journal into the closed period returns 409 with the problem type `/problems/period-closed` and the period id, and no database text.
7. Reopening an older period is refused. Reopening the latest one needs the owner's approval with step-up; re-closing recomputes its balances.
8. The P&L and balance sheet print views render in English and Arabic. The Zoho Books export shows its checksum, and re-exporting the same batch is idempotent.
9. The audit chain verifies its chained prefix and reports the tail lag.

**Acceptance tour: `e2e/tours/r2c-cash-and-margin.spec.ts`**
1. On the KSA entity, an order shipped with the platform's labels reconciles hop by hop: AWB → carrier → platform wallet (the Sunday or Wednesday settlement) → bank.
2. A supplier's UBL XML invoice parses into a draft bill. Another invoice's QR decodes and matches its bill, and a planted mismatch is flagged.
3. A card-gateway payout is matched to orders and to the bank, and a chargeback becomes an exception.
4. A marketplace week with a negative balance opens `PROVIDER_AP` and clears against the next week's statement.
5. A freight bill allocated to a consignment changes the SKU costs (landed cost).
6. The 13-week forecast shows P10/P50/P90 bands, with payroll and VAT payable among the outflows. The scenario "courier B pays one week late" moves inflows from week 2 to week 3.
7. Profitability by courier and payment method renders; an order drill-down shows its ACTUAL and ESTIMATED components; the group cash tile names its rate source.

### R3: smart features, Proof page and polish

**Scope.**
- AI feature A and AI feature B (mock fixtures, plus a live `record` profile for the owner's key).
- `app.ai.mode=off`, the tenant flag, metering, budgets and the trace drawer.
- The eval scripts and golden sets.
- The complete Proof page:
  - invariant gauges, including `open_item` = sum of postings per key, one live journal per event, and reversed at most once;
  - benchmarks with hardware stamps;
  - deterministic detector recall and precision on a held-out generator configuration (a different seed and different anomaly ranges, frozen before detector work starts and owned by lane B, not lane C), as k/n with Wilson bounds, labeled "synthetic, held-out". It includes one deliberately hard class (overcharges just above tolerance, and a status conflict hidden in a partial delivery), where recall below 100% is expected and shown;
  - forecast accuracy on simulated history, labeled as a simulation;
  - AI evals as k/n with Wilson bounds;
  - AI spend.
- The month-end rush: parallel ingestion, matching and posting workers on a sandbox, with the invariant gauges and the numbering and chainer lags.
- Analytics polish: the waterfall animated over SSE with a pacing flag.
- The final landing page and the README GIF.
- Hosted-demo packaging: images and a deploy script; not deployed.
- The ADR for `app.ai.mode=off` and the tenant flag.

**Exit criteria.**
- A CI matrix runs the R1, R2a, R2b, R2c and R3 tours with `app.ai.mode=off`, and the R3 tour also in `mock` mode.
- The architecture test passes: only the two feature services depend on `AiGateway`.
- Every Proof number comes from an artifact stamped with commit, model, effort, date and hardware.

**Acceptance tour: `e2e/tours/r3-smart-features-and-proof.spec.ts`**
- *Mock run:*
  1. The hard layout's baseline fails. "Draft with AI" replays the badged fixture; the mapper shows header chips on verbatim cells and the oracle that accepted the template. Activate it.
  2. "Suggest matches" shows two dashed suggestions with highlighted Arabic evidence (a batch named in a narration, a payer alias) and one struck-through suggestion with the validator's reason. The finance manager approves the two with the keyboard.
  3. The trace drawer shows the mock call, its fixture provenance and the validator events.
  4. On the Proof page the gauges read zero. Run the month-end rush; the gauges stay at zero. The benchmark, detector, eval and AI-spend tables render, with mock spend excluded from real spend.
- *Off run:*
  5. No AI controls are rendered, `/api/meta/ai` returns `off`, AI endpoints answer 404, and no `ai_call` row is written. In the mock stack, switching the tenant flag off makes them answer 409 `ai-disabled`.
  6. The same hard file goes through the manual mapper. Its template parses the hero file to the same canonical statement-lines hash as the AI template and passes the same oracle tier.
  7. The leftovers are matched through the candidate finder.

**Human tasks** (agents list them, never fake them): collecting anonymized real courier and bank layouts; recording live AI fixtures with the owner's key; verifying country-pack values marked "verify"; testing the portal-adoption assumptions in BUSINESS.md; deploying the hosted demo.

## 12. Demo tour

### Full tour, about 2:50

Personas change through the persona switcher inside one sandbox. All companies and amounts are fictional seed data. No AI appears before the optional beat at 2:25.

| Time | What the viewer sees |
|---|---|
| 0:00-0:15 | The landing page, then "Open the demo". The cockpit of a fictional Cairo skincare brand with a Riyadh subsidiary: cash at banks, at couriers and in transit; the unexplained COD gap; claims nearing their window; approvals waiting. |
| 0:15-0:40 | The analyst drops in a statement in a known layout: the template is auto-selected, the badge reads "Summary totals match", and pre-go-live AWBs clear. Then a never-seen Arabic XLSX: the baseline fails in red, the analyst maps it in the manual mapper, the oracle passes, and the lines post. |
| 0:40-1:05 | A bank XLSX with Arabic narrations. The waterfall's red band shrinks as matching runs. One credit resolves to three remittances by subset-sum, and its connector lines draw. A leftover is matched through the candidate finder, and the finance manager claims and approves it with the keyboard. |
| 1:05-1:25 | Delivered-not-remitted parcels become a claim with amounts capped by the contract and a bilingual evidence pack. The courier's response spreadsheet is imported, the credit note is allocated to the accepted lines, and "Recovered this month" ticks up. |
| 1:25-1:50 | An ETA invoice arrives as a draft bill and routes for approval. The payment run nets a supplier credit note, the treasurer releases the pain.001 with step-up and its hash shown, the bank debit matches, and the supplier portal shows "Paid" with its statement of account. |
| 1:50-2:05 | Close: the checks turn green, a late webhook lands in the next period flagged as late, the VAT return drills down to the reverse-charged ad charge and locks with its settlement journal, and a posting into the closed period is refused. |
| 2:05-2:25 | The P&L print view in English and Arabic. Profitability by courier and by COD vs prepaid, tagged ACTUAL or ESTIMATED. The 13-week forecast band. |
| 2:25-2:40 | "Optional AI assist": the same hard file replayed with AI on (badged mock) drafts the template that the oracle accepts, and two dashed match suggestions appear. The AI-off toggle removes the controls; nothing else changes. |
| 2:40-2:50 | The Proof page: the invariant gauges at zero after the month-end rush. |

### 60-second cut (README GIF, no AI)

| Time | Shot |
|---|---|
| 0-6 s | Cockpit: cash at couriers and the unexplained gap |
| 6-16 s | A known layout auto-selected; the hard Arabic file mapped in the manual mapper; the oracle badge; the lines post |
| 16-28 s | Matching runs and the gap shrinks; subset-sum connector lines; the checker approves |
| 28-38 s | A claim with capped amounts; the courier's response file; "Recovered" |
| 38-48 s | An approved payment run, the pain.001 file, and the supplier seeing "Paid" |
| 48-56 s | Close: checks green, period locked, a posting refused |
| 56-60 s | Proof page: gauges at zero |

## 13. Competitive feature parity

Mizan's column shows the release in which each capability is planned; nothing in it is built yet. "n/s" means not stated on the pages read, which is not the same as absent. Cells state only what the cited page says. All pages were read on 2026-12-14; a source marked * comes from search-result extracts. Marketplaces such as noon and Amazon are data sources for Mizan (section 6), not competitors, so they have no column.

### 13.1 COD and courier tools

| Capability | Mizan (planned) | ClickPost | Fincart (aggregator) | Bosta (courier) | Wasooli |
|---|---|---|---|---|---|
| COD tracked per AWB or per order | R1 | "COD remittance at AWB-level granularity" [C1] | "accurate and fast cash reconciliation"; granularity n/s [F1] | A merchant wallet credits collected cash and deducts fees daily [T14] | Every courier payment row linked to its Shopify order [WS1] |
| Courier files ingested | Any layout, verified by an oracle (R1); AI draft (R3) | Remittance file logs [C1] | n/s | n/s (its own network) | Named Pakistani couriers' exports [WS1] |
| Fee audit against contract rates | R1 | n/s | n/s | n/s | n/s |
| Short payment and non-remittance detection | R1 | Non-remittance reports to carriers [C1] | n/s | n/s | Short-paid and never-paid parcels flagged [WS1] |
| Recovery workflow | R1, with liability caps and claim windows | A workflow for retrieving funds [C1] | n/s | n/s | n/s |
| Exchanges, returns, cash collection | Shipment kinds (R1) | n/s | n/s | A "Returns and exchanges" listing section [B1]; cash-collection orders in its plugin [B3] | A returned status [WS1] |
| Speed of COD payout | Not applicable: Mizan moves no money | n/s | "Next-day COD Payments" [F1] | "next-day COD (Cash on Delivery) transfers" [B1] | A courier holding-time report [WS1] |
| Double-entry ledger, payables, close | R1 ledger; R2 payables and close | n/s (the page describes no ledger) [C1] | n/s | n/s | n/s |
| Price | Not applicable | n/s | n/s | n/s | $9.99 a month [WS1] |

### 13.2 Accounting and payout tools

| Capability | Mizan (planned) | A2X | Zoho Books | Wafeq | Qoyod | Odoo (Egypt localization) | Daftra |
|---|---|---|---|---|---|---|---|
| Gateway or marketplace payouts reconciled to orders | R2c | Payout summaries; Subledger links payouts to orders and SKUs [A1, A3] | n/s | n/s | n/s | n/s | n/s |
| Bank reconciliation with auto-matching | R1 | Bank reconciliation listed [A2] | Yes [Z1] | "AI does the matching" [W1] | Statement import and auto-match [Q2] | Claims to match 95% of bank transactions automatically [O2] | n/s |
| Double-entry ledger and chart of accounts | R1 | No own ledger: posts summaries to QuickBooks, Xero, NetSuite or Sage [A1] | Yes [Z1] | Yes [W1] | Yes [Q1] | Yes [O2] | n/s |
| Bill approval workflow | R2a | n/s | Multi-level [Z3] | Choose who submits, approves and posts [W1] | Approvals n/s [Q1, Q2] | n/s [O2] | n/s |
| Supplier payment files | R2a: pain.001, bank CSV, cheques; released by a human | n/s | n/s | Pay many suppliers in one go [W1] | n/s | Batch payments and SEPA credit-transfer files [O2] | n/s |
| Supplier portal | R2a | n/s | On some plans [Z2] | n/s | n/s | Customer portal only [O2] | n/s |
| Expense claims, advances, petty cash | R2a | n/s | n/s | n/s | n/s | n/s (an Expenses app is linked) [O2] | n/s |
| E-invoicing | Evidence checks only (ETA documents, UBL, ZATCA QR), R2; issuing is a non-goal | n/s | ZATCA Phase 2 [Z1] | Reports to ZATCA [W1] | ZATCA Phase 1 and 2 [Q1, Q2] | ETA e-invoicing integration [O1] | ETA e-invoicing and e-receipts [D1] |
| VAT return preparation | R2b (EG); KSA in R2c | Tax rules per transaction type [A1] | Yes [Z1] | n/s | Yes [Q2] | Country-specific tax reports [O2] | VAT calculated automatically; returns n/s [D1] |
| Period lock and close | R2b: checklist, late postings, a DB-enforced lock | n/s | Transaction locking [Z4] | n/s | n/s | Lock dates and closing checks [O2] | n/s |
| Multi-currency, multi-entity | Model in R1; KSA entity R2c | Multi-currency, multi-store [A2] | Multi-currency [Z1] | Multi-entity [W1] | Multi-currency with FX revaluation [Q2] | Multi-currency and multi-company [O2] | n/s |
| Profitability per order, SKU or channel | R2c | A2X Clarity, with COGS [A1] | n/s | n/s (a consolidated P&L is listed [W1]) | n/s | n/s | n/s |
| Cash-flow forecast | R2c, 13 weeks | n/s | n/s | n/s | n/s | n/s [O2] | n/s |
| Store integrations | Shopify-shaped (R1) and Salla-shaped (R2c) mocks | Shopify, Amazon, eBay, Etsy, Walmart, TikTok Shop, PayPal [A1] | n/s | Salla and Zid one-click; Shopify through the API [W2] | Salla, Zid, WooCommerce, Shopify [Q1, Q2] | n/s | n/s |

**Also reviewed.**
- Synder syncs per transaction or as summaries, using clearing accounts [S1].
- Link My Books posts settlement summaries and applies VAT rules [L1].
- Xero lists 30-, 60- and 180-day cash-flow forecasts, auto-matching of bank lines, multi-currency and expenses [X1].
- QuickBooks Online Advanced lists custom roles, approval workflows and AI-assisted bank-feed matching [QB1].

**Where competitors are ahead, by design.** Couriers and aggregators pay faster than any reconciliation tool can (next-day COD [B1, F1]); Mizan moves no money. Suites such as Odoo and Zoho cover POS, inventory, manufacturing, payroll, fixed assets, e-invoice issuing and live bank feeds. Those are non-goals (section 14).

**Where Mizan is different.** Matching alone is a commodity [WS1]. Mizan's difference is what follows it:
- a fee audit against effective-dated contracts, also through aggregators (an aggregator is a provider whose lines name the carrier per AWB);
- claims with caps and windows that end in recovered cash;
- an order-level subledger feeding a real double-entry ledger, with open items derived from it;
- fee VAT held until the provider's fee invoice is evidenced;
- a close whose locks the database enforces, with late postings routed instead of lost.

**Sources** (read 2026-12-14; * = search-result extracts).

*Products*
- [A1] A2X: https://www.a2xaccounting.com/
- [A2] A2X Sync on the Shopify App Store: https://apps.shopify.com/a2x
- [A3] A2X, how A2X works with Shopify Plus: https://www.a2xaccounting.com/ecommerce-accounting-hub/how-a2x-works-with-shopify-plus
- [B1] Bosta Shipping on the Shopify App Store: https://apps.shopify.com/bosta-shipping-app
- [C1] ClickPost COD reconciliation: https://clickpost.ai/cod-cash-on-delivery-reconciliation
- [D1] Daftra, electronic invoicing in Egypt: https://daftra.com/en/egy-electronic-invoice
- [F1] Fincart Shipping on the Shopify App Store: https://apps.shopify.com/fincart-shipping-app
- [L1] Link My Books on the Xero App Store: https://apps.xero.com/nz/function/other/app/link-my-books
- [O1] Odoo 19 documentation, Egypt fiscal localization (ETA e-invoicing module): https://www.odoo.com/documentation/19.0/applications/finance/fiscal_localizations/egypt.html
- [O2] Odoo Accounting features: https://www.odoo.com/app/accounting-features
- [Q1] Qoyod accounting software: https://www.qoyod.com/en/accounting-software/
- [Q2] Qoyod FAQ: https://www.qoyod.com/en/faq/
- [QB1] QuickBooks Online Advanced features: https://quickbooks.intuit.com/r/midsize-business/quickbooks-online-advanced-features/
- [S1] Synder on the Xero App Store: https://apps.xero.com/us/app/synder
- [W1] Wafeq features: https://www.wafeq.com/en-sa/features
- [W2] Wafeq, integrating e-commerce platforms with ZATCA (updated 2026-07-27): https://www.wafeq.com/en-sa/tax-and-reporting/how-to-integrate-e-commerce-platforms-with-zatca-fatoora-portal
- [WS1] Wasooli COD reconciliation on the Shopify App Store: https://apps.shopify.com/wasooli-cod-reconciliation
- [X1] Xero accounting software: https://www.xero.com/us/accounting-software/
- [Z1] Zoho Books, Saudi Arabia: https://www.zoho.com/sa/books/
- [Z2] Zoho Books vendor portal help (global help page): https://www.zoho.com/books/help/vendor-portal/
- [Z3] Zoho Books transaction approval workflow (global help page): https://www.zoho.com/books/help/transaction-approval/transaction-approval-workflow.html
- [Z4] Zoho Books transaction locking (India help page): https://zoho.com/in/books/help/accountant/transaction-lock.html

*Couriers, platforms and marketplaces*
- [B2] Bosta help center, order modifications: the COD amount can be changed until the order is out for delivery: https://bosta.freshdesk.com/en/support/solutions/articles/36000421217
- [B3] Bosta WooCommerce plugin (changelog 2.9.6 "Add cash collection orders"; 4.0.3 adds the FlexShip option): https://wordpress.org/plugins/bosta-woocommerce/
- [B4*] Bosta plugin, FlexShip settings: the merchant sets an amount collected from a customer who refuses delivery (maximum 150 EGP) and remains responsible for the original shipping fees: https://cdn.jsdelivr.net/wp/plugins/bosta-woocommerce/trunk/components/settings/flexship/flexship.html
- [N1*] noon Partners help center: the Statement Detail Report shows fees exclusive of VAT, with VAT in its own column, at item and AWB level; a statement is negative when net sales after returns are below the fees due; weekly fee invoices: https://helpcenter.noon.partners/en/category/finance-and-payments/new-statement-detail-report and https://helpcenter.noon.partners/en/category/finance-and-payments/understanding-the-noon-fees-invoices
- [P1] Saudi Post (SPL) compensation policy: claims within 90 days; insured parcels capped at declared value plus shipping fees; fixed amounts by weight for uninsured parcels: https://splonline.com.sa/en/compensation-policy/
- [SA1] Salla help: for carriers inside Salla's shipping labels, Salla collects the COD and transfers it to the merchant on Sundays and Wednesdays: https://help.salla.sa/article/1285886393
- [SA2] Salla help, the Saudi E-Commerce Law: a 7-day return right from receipt, with exclusions: https://help.salla.sa/en/article/e-commerce-law/di3p4uro9bna3ezsld2fjznr
- [T14] Bosta help center, merchant wallet: https://bosta.freshdesk.com/en/support/solutions/articles/36000310695-bosta-wallet

*Regulation*
- [T1] Deloitte, Egypt Highlights 2026 (updated June 2026). The standard VAT rate is 14% and professional services are taxed at 10%. B2B services from non-residents are reverse-charged. VAT returns are monthly. The ETA does not accept paper invoices for VAT deduction: https://www.deloitte.com/content/dam/assets-shared/docs/services/tax/2026/dttl-tax-egypthighlights-2026.pdf
- [T2] ETA eInvoicing SDK, Search Documents API (direction Sent or Received; types including invoice, credit and debit notes; one request every 2 seconds per taxpayer and a 30-day window by default): https://sdk.invoicing.eta.gov.eg/einvoicingapi/16-search-documents/
- [T3] ETA eReceipt API: https://sdk.invoicing.eta.gov.eg/ereceiptapi
- [T4] Comarch on ETA Resolution 281 of 2025, which extends B2C e-receipts by tax office from 2025-09-15: https://www.comarch.com/trade-and-services/data-management/legal-regulation-changes/egypt-expands-e-receipt-requirements-for-b2c-transactions-from-september-2025/
- [T5] ZATCA, Phase 2 wave 25 (published 2026-07-24): taxpayers whose revenue exceeded SAR 187,500 in any year from 2022 to 2025 must integrate by 2027-02-01: https://zatca.gov.sa/en/MediaCenter/News/Pages/Wave25-E-invoicing.aspx
- [T6] OECD FTA case study, Saudi Arabia e-invoicing: standard invoices are cleared, and simplified invoices are reported within 24 hours: https://search.oecd.org/tax/forum-on-tax-administration/tax-technology-tools-and-digital-solutions/itti-case-study-description-saudi-arabia-e-invoicing.pdf
- [T7] ZATCA simplified e-invoicing guide (QR fields): https://zatca.gov.sa/en/E-Invoicing/Introduction/Guidelines/Documents/Simplified%20guide_En.pdf
- [T8] Salla help, activating the ZATCA e-invoicing integration: https://help.salla.sa/en/article/activate-zatca-e-invoicing-integration/cezia1wnc93ng3c75e90ll74
- [T9] Fonoa, UAE e-invoicing (2026-08-13): the pilot started 2026-07-01; businesses with revenue of AED 50m or more must comply from 2027-01-01 and all others from 2027-07-01; PINT-AE over Peppol; B2C excluded for now: https://www.fonoa.com/resources/blog/uae-e-invoicing
- [T11*] PwC Worldwide Tax Summaries, Saudi Arabia, VAT at 15% since 2020-07-01: https://taxsummaries.pwc.com/saudi-arabia/corporate/other-taxes
- [T13] Summary of CBE Regulation Book 1.7, bank working days (a secondary source): https://regalert.today/document/cbe-regulation-book-1-7-working-hours-7051d207-5846-41b4-94b3-ca9d07f7600d/text
- [T17] Microsoft Learn, Egypt withholding tax declaration (Forms 41 and 11): https://learn.microsoft.com/en-us/dynamics365/finance/localizations/mea/emea-egy-wht-declaration
- [T18] ETA eInvoicing SDK, Request Document Package: processed asynchronously; a full package includes invoice lines: https://sdk.invoicing.eta.gov.eg/einvoicingapi/05-request-document-package/
- [T19*] ZATCA E-Invoicing Implementation Resolution (2023-05-19): invoices and associated notes are generated as XML or as PDF/A-3 with embedded XML (the PDF could not be read directly): https://zatca.gov.sa/en/E-Invoicing/Introduction/LawsAndRegulations/Documents/20230519_E-Invoicing%20Implementation%20Resolution%20English.pdf
- [T20*] UNESCWA summary of Egypt's Consumer Protection Law 181 of 2018, Article 17: return or exchange within 14 days with a refund (verify against the Arabic text): https://unescwa.org/sites/default/files/inline-files/ABLF-2023-consumer-CP-Egypt-english.pdf

Where a source could not confirm a value, such as Egypt's withholding rate per payment category, social-insurance due dates or the VAT registration thresholds, the country pack seeds it as configuration labeled "verify with the current authority schedule". It is never stated as fact.

## 14. Out of scope and non-goals

- **E-invoices and filing.** Mizan does not issue e-invoices or e-receipts, and it files nothing with the ETA or ZATCA. It prepares returns and checks evidence in both directions. Documents are issued by a certified provider or the store platform's app, and humans file the returns.
- **Customer side (Sanf).** Sales invoicing to trade customers, customer credit limits, B2B customer invoices and receivables, AR aging, collections and field cash collection.
- **Stock and delivery (Sanf).** Warehousing, reservations, picking and dispatch. Perpetual inventory valuation is out of scope: COGS uses effective-dated SKU costs, and a month-end true-up compares imported stock snapshots with the ledger.
- **Field service and optimization (Tasyeer).** Scheduling, route optimization, booking portals, business-hours SLA clocks with Ramadan windows, and multi-channel customer notifications. Offline field PWAs and WhatsApp belong to Sanf (sales, driver and van app; order intake) and Tasyeer (technician app; notifications). No project in the portfolio sends outbound webhooks; Mizan offers its cursor-based journal feed instead. Mizan has no optimizer of any kind, including payment timing.
- **Bookkeeping firms.** A practice layer (firm staff working across client tenants, a firm dashboard) is future work. A firm can run each client as its own tenant.
- **Other accounting areas.** Payroll calculation, per-employee salary files and WPS (Books mode imports payroll journals); a fixed-asset register (depreciation runs as recurring journals); budgeting beyond the cash forecast; consolidation and intercompany eliminations (the group cash tile converts and adds, nothing more); zakat and corporate income tax; multi-GAAP; balance-confirmation letters (the statement of account serves as the attachment).
- **Live connections.** No live bank feeds or bank APIs, and no live store, courier, gateway, marketplace or tax-authority APIs. All of them are mocked in-process.
- **UAE.** No UAE country pack and no UAE e-invoicing (PINT-AE over Peppol, mandatory from 2027 [T9]); both are future work.
- **OCR.** No receipt or invoice OCR: AI in Mizan reads no images. Sanf owns the photo-extraction pattern in the portfolio.
- **Adjacent products.** POS, CRM, card issuing, and marketing attribution beyond ad-spend allocation.
- **Arabic UI (RTL).** UI strings are externalized from R1 and layouts use logical properties, so adding it later is a translation task. Print views already render in Arabic.
- **Platform.** No server-side PDF, no native mobile apps, no SSO (the `prod` auth mode, local accounts with TOTP, is the production profile).
- **Finance products.** Lending or financing against receivables; crypto.

## 15. Risks and mitigations

| Risk | Impact | Mitigation |
|---|---|---|
| 13 modules and two apps outgrow one PC and the agent teams | Nothing ships polished | Day-1 spikes before the lanes start; release gates; the cut order in section 10; contract-first per release; vertical lanes bounded by `ApplicationModules.verify()` and the SQL-contract test |
| Accounting bugs that still balance | Wrong books that look right | Two DB balance rules; model-based tests against a reference ledger (FX, late events, reopen, repost); independent SQL tie-outs; the break-the-guard test proves the gauges can turn red |
| A posting-rule change silently restates the books | Loss of trust | Versioned, effective-dated rulesets; the finance manager proposes after a simulated trial-balance diff and the owner approves; closed periods never repost; reposts are audited generations |
| Concurrency design serializes the month-end | The showcase contradicts itself | No tenant-wide lock in the posting path: deferred numbering, the asynchronous chainer, leased review queues; `ConcurrencyIT` from R1; numbering and chainer lags measured |
| Go-live balances do not tie | Day one starts with noise | Tie-outs block the opening journal; the R1 tour asserts zero UNKNOWN_SHIPMENT on the first statement |
| Courier operations are richer than the model (COD edits, exchanges, refusal fees, re-issued statements, aggregators) | False claims against couriers | Shipment kinds, COD history, statement revisions and aggregator lines; the generator seeds every variant; the tour asserts zero exceptions on legitimate variants |
| Regulatory content is wrong or goes stale (VAT, withholding, e-invoicing, consumer return windows) | A reviewer can disprove a compliance claim | Country packs are data with a source and a last-verified date; unconfirmed values are labeled "verify"; Mizan prepares and checks, humans file |
| ETA or ZATCA specifications change; ZATCA keeps adding Phase 2 waves (wave 25 must integrate by 2027-02-01 [T5]) | Rework | Evidence-only scope; mocks behind ports, shaped after public docs; no issuing |
| Real statement layouts are messier than the generated ones | The flagship flow fails on a client's own file | The oracle hierarchy with an UNVERIFIED path and spot check; baseline plus manual mapper; suspension on drift. Collecting anonymized real layouts is a human-only task |
| Subset-sum blows up, or finds a wrong match that looks proven | A wrong cash proof | Candidate caps, a time budget, the second-solution search, the review queue, and the strategy recorded on each match |
| Performance on a shared PC | Missed targets and noisy benchmarks | `open_item` instead of re-summing history; frozen period balances; set-based posting; the scale pack generated on demand; benchmarks only while no other build runs |
| Sandbox cloning weakens isolation or trips the invariants | The demo breaks, or the isolation claim is void | A dedicated cloner role used only by the pool job; ordered inserts with no relaxed trigger; invariants checked on the template; clone time measured in a day-1 spike |
| The AI features show no lift over the deterministic pipeline | "AI for its own sake" criticism | An eval gate on frozen held-out splits that includes unsolvable items; without lift the feature ships disabled, or the deterministic rule ships instead; the AI-off CI matrix proves the platform is complete without AI |
| AI cost or runaway calls | Surprise spending | The tenant flag (off by default), per-tenant budgets, one call per new layout, bounded batches, metering, a mock-only hosted demo |
| Privacy (Egypt PDPL, Law 151 of 2020; Saudi PDPL) | Clients will not upload customer data | A synthetic-only hosted demo with auto-delete; a local audit mode; envelope-encrypted customer PII with blind indexes; content-based masking before AI; EXIF stripped |
| Payment fraud (bank-detail change, duplicate payment, file tampering, insider role abuse) | Money lost | Dual control with step-up and cooling-off; encrypted IBANs with change detection; duplicate checks; distinct preparer, approvers and releaser enforced by DB triggers; admins can never approve; immutable hashed files; confirmation by bank match |
| External portal users widen the attack surface | Data leaks between suppliers | A separate audience; fail-closed party RLS; rate limits; upload hardening; tests proving no party can read another's records |
| Suppliers and employees may not adopt the portal | A screen nobody uses | E-documents and email are the primary channels; the portal is optional; BUSINESS.md labels adoption as an assumption |
| Overlap with Sanf or Tasyeer | A repetitive portfolio | The boundaries in sections 1 and 14: no customer AR, stock, field app, offline PWA, business-hours SLA engine, WhatsApp, outbound webhooks or optimizer |
| Arabic rendering and bidi in documents | Broken evidence packs and statements | Browser printing with bundled fonts; `dir="auto"`; canonicalization; Playwright screenshot checks of English and Arabic print views |
| Multi-currency and 3-decimal currencies | Rounding drift or mis-posted FX | The trading-account model; functional-only lines limited to three rule types; an FX rounding account; largest-remainder allocation; tests with USD and KWD amounts |
| Demo data feels fake, or numbers look invented | Lost credibility | Generator parameters labeled as assumptions; "Simulated data" in the UI; fictional names; detector metrics only on a held-out configuration; every Proof number from an artifact |
| Business calendars (weekends, holidays) set wrong | Wrong deadlines, due dates and forecasts | Per-entity data with defaults marked "verify"; business-day arithmetic unit-tested across weekends and Eid closures |
| Data loss, or a client cannot leave | No trust in a system of record | Nightly backups, a restore drill in CI, and a tenant export with a hash manifest |

## Review log

Three independent critics reviewed the first v2 draft on 2026-12-14: a Java hiring manager (JHM), a domain buyer (DB) and an AI-balance and feasibility critic (AB). Every finding is listed once, in the critics' order. "Accepted" means applied as proposed or with the stated change; "partly" names what was rejected and why. No finding was rejected outright.

| # | Lens | Severity | Decision | What changed, or why not |
|---|---|---|---|---|
| JHM-1 | Java hiring manager | Blocker | Accepted | Posting row is (account, txn_currency, txn_amount_minor, functional_amount_minor, fx_rate_id); the trigger checks both balance rules; cross-currency legs use per-currency trading accounts; functional-only lines are limited to REVALUATION, REALIZED_FX and FX_ROUNDING; ADR before the first migration; three model-based FX sequences (§3, §4.7) |
| JHM-2 | Java hiring manager | Major | Accepted | Deferred gapless numbering by a single-runner job, with the close check "every journal numbered"; unchained audit rows plus an asynchronous chainer with an xmin cutoff (column-level UPDATE instead of a new table); a leased review queue; `ConcurrencyIT` in the R1 exit (§3, §4.2, §8.3, §8.5, §11) |
| JHM-3 | Java hiring manager | Major | Accepted | Document date and posting period on every journal; late events route to the first OPEN period with `late = true`; SOFT_CLOSED accepts the finance manager's adjustments; a late-postings report and checklist item; last-in-first-out reopening; LOCKED or FILED VAT returns never change; R2b tour step 5 replays a late webhook (§4.6, §11) |
| JHM-4 | Java hiring manager | Major | Accepted | `ledger.open_item` maintained in the posting statement through a data-modifying CTE with per-key pre-aggregation and sorted keys; a CHECK stops balances crossing zero (OVERPAY and PROVIDER_AP keys take the rest); a partial index on non-zero balances; a Proof gauge; counted in §10 |
| JHM-5 | Java hiring manager | Major | Accepted | UNIQUE (business_event_id, generation); `reverses_journal_id UNIQUE` on journal gives "reversed at most once" without a separate journal_reversal table; a trigger allows generation n+1 only after generation n is reversed; reposts are batch commands with an idempotency key; both invariants are gauges (§3, §8.5, §11) |
| JHM-6 | Java hiring manager | Major | Accepted | Money-permission grants need the owner's approval; CHECK granted_by <> user_id; the admin role can never hold an approval permission; matrix edits and ruleset activation are proposed by the finance manager and approved by the owner; `approval_decision` with UNIQUE (request_id, decided_by) and a maker check; release blocked for the preparer and every approver; an auto-approval ceiling for RULE matches; R2a tour step 3 (§2, §8.2) |
| JHM-7 | Java hiring manager | Major | Accepted | "Sandbox cloning" ADR: a cloner role with BYPASSRLS on the pool job's own DataSource; ordered inserts with no relaxed trigger; audit hashes without tenant ids; blob dedupe; a seed template built once through the real services and checked by the invariants; clone time measured in day-1 spike (b) (§8.1, §11) |
| JHM-8 | Java hiring manager | Major | Accepted, partly | Shopify-shaped mock in R1 and Salla-shaped in R2c (WooCommerce and Zid dropped); Zoho Books plus a generic feed behind one mapping SPI; MT940 and a bank XLSX template in R1, camt.053 in R2 at the top of the cut order; outbound webhooks removed; BNPL is a payout layout; Expenses folded into Payables and Banking, giving 13 modules; tables recounted from the entity lists (59). Rejected: removing cheques. They stay as a payment method on `payment` (no register table) because post-dated supplier cheques are routine in Egypt (DB-9) |
| JHM-9 | Java hiring manager | Major | Accepted | Go-live workflow with an OPENING ruleset and tie-outs (§4.5, R1 tour step 2); VAT LOCK posts the settlement journal and raises a TAX payable to the authority party; withholding is settled per Form 41 period; both flow into payment runs and the forecast (§4.6) |
| JHM-10 | Java hiring manager | Major | Accepted | Shipment kinds FORWARD, EXCHANGE, RETURN_PICKUP and CASH_COLLECTION with a posting rule each; delivered quantity per line; generator variants and an R1 tour assertion. Statements get a business key, a SUPERSEDED state and line-diff posting (only the difference posts, which also works after BANKED); DUPLICATE_CHARGE covers duplicate COD credits (§4.1) |
| JHM-11 | Java hiring manager | Major | Accepted | A Postgres schema per module; versioned `v_*` views as SQL contracts; a CI test that fails on cross-schema base-table references; one paragraph on event flow: producers insert into `ledger.business_event` in their own transaction, `work_item` carries external side effects only, no Modulith registry (§3) |
| JHM-12 | Java hiring manager | Major | Accepted | (a) R1 commands to record the acknowledgement and per-line answers, with the courier's response file as the main path; (b) a credit note is a typed header, auto-allocated only when it equals the accepted total; ETA credit notes matched from R2b; (c) a line manager on the employee party, falling back to the finance manager; (d) business days everywhere; one test per state machine replays its tour transitions (§2, §4.3, §4.4, §11) |
| JHM-13 | Java hiring manager | Major | Accepted | The portal is online-only (no service worker, IndexedDB or install); the offline tour step and demo segment are gone; EXIF stripping stays as hygiene only; claim deadlines in business days with no Ramadan windows; outbound webhooks deleted; numbering is the deferred job. Couriers were also removed from the portal (DB-8) |
| JHM-14 | Java hiring manager | Minor | Accepted | Feature B's matchType is limited to NARRATION_REFERENCES_BATCH and COUNTERPARTY_ALIAS; split and netted cases belong to strategy 5 with its own budget and brute-force tests; the eval compares against the full deterministic pipeline plus the finder's top-1; template equivalence is one hash over the canonical lines plus the same oracle tier (§5) |
| JHM-15 | Java hiring manager | Minor | Accepted | A held-out generator configuration (other seed, other anomaly ranges) frozen before detector work and owned by lane B; detector metrics only on it, as k/n with Wilson bounds, labeled "synthetic, held-out", with one deliberately hard class (§10.6, §11 R3) |
| JHM-16 | Java hiring manager | Minor | Accepted | One typed endpoint per command and per report, counted honestly (147); approvals decided through one typed decisions resource; custom SQLSTATEs (MZ001...) mapped to problem types; the database message is never echoed (R2b tour step 6) (§8.5, §10.3) |
| JHM-17 | Java hiring manager | Minor | Accepted | AES-GCM envelope encryption with key ids for connector secrets, supplier IBANs (HMAC for change detection, last four shown) and customer PII; decryption only in payment-file generation and refund payment, audited; `app.entity_ids` with entity RLS and an isolation test (§8.1, §8.9) |
| JHM-18 | Java hiring manager | Minor | Accepted | §13.1 compares ClickPost, Fincart, Bosta and Wasooli from their own pages; §1 leads with fee, status and return verification and puts float time second; the difference is what follows matching; an AGGREGATOR provider kind names the carrier per AWB; bookkeeping firms dropped as a v2 segment |
| DB-1 | Domain buyer | Blocker | Accepted | Merged with JHM-9: cut-over date, chart mapping (R2, Books mode), opening trial balance and open-item imports through intake, tie-outs that block posting, pre-cut-over orders as reference only, R1 tour steps 2 and 5, an ADR. No migration_batch table: the go-live state lives on `legal_entity` and the files reuse intake |
| DB-2 | Domain buyer | Blocker | Accepted | Shipment kinds; a COD history on the shipment (a JSON array instead of a shipment_cod_change table); SHORT_COLLECTION only for differences that COD edits, partial deliveries and refusal fees do not explain; rules for partial delivery, refusal fee, exchange, return pickup and cash collection; R1 tour step 6. The refusal fee is cited as "up to 150 EGP" [B4*]; the lower bound and ShipBlu's Try & Buy could not be confirmed, so they are not cited |
| DB-3 | Domain buyer | Major | Accepted, partly | Provider kinds PLATFORM_WALLET, MARKETPLACE, AGGREGATOR and OWN_RIDERS; cadence, minimum payout and reserve on the contract; hop-by-hop chains; marketplace events; negative nets open PROVIDER_AP; a Salla-wallet chain and a noon-shaped mock in R2c. Rejected: importing B2B channel invoices as open items, because Sanf owns B2B customer invoicing, AR aging and collections; and noon or Amazon as §13 columns, because they are data sources, not competitors (they appear in §6) |
| DB-4 | Domain buyer | Major | Accepted | `customer_refund` (R2a) with matrix approval and postings; refunds paid in runs, as store credit or as a courier cash refund; return windows per country pack (14 days EG [T20*], 7 days KSA [SA2]) marked "verify"; customer PII envelope-encrypted with blind indexes; `refund.pay` with audited decryption; a refunds-overdue tile on a configurable business-day threshold (not a legal deadline); the KSA credit-note reference as evidence (§4.1) |
| DB-5 | Domain buyer | Major | Accepted | R1 books fee VAT to "Input VAT pending evidence" under `FEEINV:{provider}:{period}`; the R2b fee-invoice tie-out reclassifies it or raises FEE_INVOICE_MISMATCH; a close check lists old unevidenced fee VAT; one seeded courier lacks its fee invoice (§4.1, §4.6) |
| DB-6 | Domain buyer | Major | Accepted | "Sanf in this portfolio" replaced by "a certified provider or the store platform's app"; output-document coverage is an R2b core check (EG) and R2c (KSA, from Salla references); four detectors; the "VAT return vs authority documents" report must pass before LOCK. E-receipt ids arrive by CSV instead of a second ETA mock (AB-14) (§4.6, §6, §14) |
| DB-7 | Domain buyer | Major | Accepted | Merged with JHM-10: business key, revision line diff, SUPERSEDED with the finance manager's approval after BANKED, a higher net reopening REMIT and a lower net opening OVERPAY; a seeded re-issue; R1 tour step 7 |
| DB-8 | Domain buyer | Major | Accepted, extended | Claim windows, liability-cap rule and insurance % on the contract; exposure and capped claimable amounts; an expiring-claims queue and EXPIRED exceptions that propose a write-off; response files through intake; lump sums allocated by largest remainder with approval; a leakage report (R2a). Went further than proposed: courier portal logins are removed entirely, since couriers answer by spreadsheet; the old R2 step 17 and the demo's portal segment are rewritten |
| DB-9 | Domain buyer | Major | Accepted | Received ETA documents become draft bills (R2a); UBL XML parsing in R2c, with PDF/A-3 extraction in the cut order; bill kinds INVOICE, CREDIT_NOTE, DEBIT_NOTE, EXPENSE_CLAIM; supplier prepayments under `SUPADV:{id}`; cheques are a payment method in R2a and off the cut list, paid for by cutting the UAE pack and outbound webhooks; R2a tour steps 1 and 5 |
| DB-10 | Domain buyer | Major | Accepted, adjusted | Finance-ops and Books modes as module flags, with a test that disabled modules hide screens and return 404; §1 rewritten. The mode is set per legal entity rather than per tenant, so one seed runs Finance-ops in R1 and Books in R2 (and a group can mix modes). The R1 tour runs in Finance-ops mode, the R2 tours in Books mode |
| DB-11 | Domain buyer | Major | Accepted, partly | `app.auth.mode` with demo and local values; local uses Argon2id, TOTP, an idle timeout and audited logins; step-up on run release, bank-detail approval, reopening and money-permission grants; delegation as a time-boxed role grant; reminders and escalation in business days by email; the demo authenticator panel. Not taken: step-up on every approval (it would make the inbox unusable for routine bills), WhatsApp reminders (Tasyeer's channel), and the user_credential and approval_delegation tables (columns and role grants do the job) |
| DB-12 | Domain buyer | Major | Accepted, partly | Statement of account (R1 couriers; R2 suppliers, employees and providers) as a bilingual print view and CSV, shown in the supplier portal; a courier balance tie-out against reported wallet balances (R2a). Rejected: balance-confirmation letters, to stay inside the table budget; the statement print view serves as the attachment, and §14 lists confirmations |
| DB-13 | Domain buyer | Major | Accepted | Landed-cost allocation in R2c (by value or quantity, largest remainder) writes product_cost rows with provenance LANDED and a breakdown, so no landed_cost_allocation table; a month-end inventory true-up from stock snapshots; both are cut-order items; extra allocation methods dropped (§4.4, §4.6) |
| DB-14 | Domain buyer | Minor | Accepted | Money-account kinds BANK, CASH_BOX, WALLET and CARD; counts as the cash box's statement; numbered bilingual vouchers as print views; own riders as an OWN_RIDERS provider whose handover posts to the cash box; card statements with ad receipts and reverse charge (R2b tour step 3); an Egyptian-bank XLSX as the R1 hero bank import, MT940 second, camt.053 in R2; PDF bank statements listed as a limitation (§4.2) |
| DB-15 | Domain buyer | Minor | Accepted | A daily finance flash at 08:00 entity time (R2b) with email subscriptions kept in user preferences (no new table; WhatsApp is Tasyeer's); a group cash tile in R2c that converts at the recorded rate, shows the source and makes no eliminations (§7, §3) |
| DB-16 | Domain buyer | Minor | Accepted | A PAYROLL import posts salaries, social insurance and salary tax; net pay clears by matching the bank's payroll debit (per-employee files and WPS are out of scope); social insurance and salary tax are TAX payments with due dates marked "verify", feeding the forecast and the checklist (§4.4) |
| DB-17 | Domain buyer | Minor | Accepted | `name_en` and `name_ar` on master data; print views with a `lang` parameter (en, ar or bilingual); an i18n catalog and `Intl` formatting from R1; Arabic prints of the trial balance and VAT return in the R2 screenshot checks; any Arabic statutory-record requirement is a per-client check, not a claim (§8.6) |
| DB-18 | Domain buyer | Minor | Accepted | The "drop" option: bookkeeping firms are not a v2 segment, and the practice layer is future work in §14 |
| DB-19 | Domain buyer | Minor | Accepted | `backup.sh`, a restore drill that runs the invariant queries (in CI on the seed), a tenant export with a SHA-256 manifest, retention periods per country pack marked "verify", and a document-store size metric (§8.9, §8.10) |
| DB-20 | Domain buyer | Minor | Accepted | Paid for by cutting the courier portal, the UAE pack, outbound webhooks, fee-anomaly z-scores, WooCommerce, Zid and extra export targets, and by reusing intake for opening items, revisions, responses, manifests, payroll and snapshots. Restated counts: 59 tables, 44 screens, about 147 endpoints. Kept P10/P50/P90 bands rather than P50 alone, since bands cost little once lags exist; scenarios are in the cut order |
| AB-1 | AI balance and feasibility | Blocker | Accepted | A demo session owns one sandbox and the persona switcher keeps it; `tenant.as_of_date` drives a per-request Clock and a `:today` bind parameter, with `now()` and `current_date` banned from business SQL by the SQL-contract test; "Advance N business days"; a 24-hour idle purge and a cap; an ADR in the R1 exit (§8.1) |
| AB-2 | AI balance and feasibility | Major | Accepted, partly | One store mock in R1; no CSV order import; camt.053, simulation and the rules editor moved to R2; business days only; R1 approvals limited, with the finance manager activating bank rules directly; 3-4 layouts in R1 and 8-10 by R3; an Egypt-only R1 seed; R1 restated at 45 tables, about 81 endpoints and 26 screens, with about 57% of effort. Kept: a one-time cursor backfill of orders still open at cut-over, which go-live needs |
| AB-3 | AI balance and feasibility | Major | Accepted | No AI before 2:25 in the full tour; a 15-second optional AI beat that ends with the AI-off toggle; the tour ends on the invariant gauges; the 60-second cut has no AI; the status block lists the proposed changes to PORTFOLIO §1, §5.3 and §5.5 (§12) |
| AB-4 | AI balance and feasibility | Major | Accepted | The R3 exit runs all five tours with `app.ai.mode=off` in CI and the R3 tour in mock mode; step 6 checks the canonical-lines hash and the oracle tier; an architecture test limits `AiGateway` to the two feature services (§5.3, §11) |
| AB-5 | AI balance and feasibility | Major | Accepted | Same change as JHM-13: §8.8 now says online-only with server-side idempotency; R2a step 7 deduplicates a second online submission; no phone frame in the demo; portal adoption is labeled an assumption for BUSINESS.md |
| AB-6 | AI balance and feasibility | Major | Accepted | Every deadline counts business days; Ramadan windows and the two sources that supported them (formerly T15 and T16) are removed; notifications are an email-only outbox; WhatsApp and multi-channel notifications are listed under Tasyeer in §14 |
| AB-7 | AI balance and feasibility | Major | Accepted | Vertical lanes; lane D ships the component kit in R1's first week and owns the mapper grid, connector lines and landing page; §10.6 assigns every R1 screen and tour step to a lane |
| AB-8 | AI balance and feasibility | Major | Accepted | Four day-1 spikes with thresholds and stamped artifacts, and a re-scope if any fails (§11); §3 states that postings are inserted only by the single set-based statement, never through JPA or batched inserts |
| AB-9 | AI balance and feasibility | Major | Accepted | The seed template is built once per image through the real services and frozen, with a boot-to-ready budget in `demo-gate.sh`; seed bytes live once in `document_blob` (the ADR records the RLS exception); the demo seed is smaller and Egypt-only in R1; clone time is measured in spike (b) (§8.1, §8.4) |
| AB-10 | AI balance and feasibility | Major | Accepted | Same change as JHM-4; only "as of" reports for past dates aggregate postings |
| AB-11 | AI balance and feasibility | Major | Accepted, adjusted | Cross-module events are crash-safe: producers insert into `ledger.business_event` in their own transaction (a transactional inbox), which JHM-11 proposed, rather than into `work_item`; only `spring-modulith-starter-core`. Generations and `reverses_journal_id UNIQUE` adopted; the mutable event_posting row was not needed, because the generation trigger and the uniqueness constraints already leave one live journal per event |
| AB-12 | AI balance and feasibility | Major | Accepted, adjusted | The asynchronous audit chainer as proposed (lag reported by the verify endpoint). For numbering, the deferred numbering job (JHM-2) replaces a single poster per entity, so posting stays parallel; the Proof page shows the numbering lag |
| AB-13 | AI balance and feasibility | Major | Accepted | Three R2 spec files, each from a fresh sandbox with seeded preconditions and each its own gate; R2 exits when all three and R1 are green; the courier-portal step is gone (responses are files in R1); the cut order gains "KSA entity, Salla and the gateway" and "forecast scenarios and WAPE" |
| AB-14 | AI balance and feasibility | Major | Accepted | Zoho Books plus the generic feed (other targets are future templates); one store mock per release; one card gateway, with BNPL in the cut order; e-receipt coverage by CSV and the cash-flow statement in the cut order; the UAE pack and outbound webhooks in §14; the recount includes rate_card_line, open_item, approval_decision, role_grant and document_blob, with the zone map as contract JSON. Cheques kept (DB-9) |
| AB-15 | AI balance and feasibility | Minor | Accepted | A fixed leftover distribution with unsolvable items; held-out seeds committed before tuning; coverage, precision and false suggestions scored for both matchers with Wilson bounds; feature B on by default only if coverage rises at equal or better precision; a deterministic rule ships instead if it closes the gap (§5.3) |
| AB-16 | AI balance and feasibility | Minor | Accepted | `tenant.ai_enabled` (default false, admin-set, audited) gates controls and endpoints; masking by cell content, with the call refused if the detector still flags a cell (§5.1, §5.3) |
| AB-17 | AI balance and feasibility | Minor | Accepted | Same change as JHM-11; §10.6 and §15 now say `verify()` plus the SQL-contract test |
| AB-18 | AI balance and feasibility | Minor | Accepted | Line manager on the employee party, approving in the portal, with the finance manager as fallback; roles are composable and segregation of duties is checked per document on the acting user; R2a step 5 blocks a user holding accountant and treasurer roles from releasing a run they prepared (§2, §4.4) |
| AB-19 | AI balance and feasibility | Minor | Accepted | Same change as JHM-12 (b): the R1 tour records the credit note through a structured form with the PDF as evidence, and the allocation invariant blocks over-recovery (§4.3) |
| AB-20 | AI balance and feasibility | Minor | Accepted | An Odoo column from its Egypt localization and accounting pages [O1, O2]; Daftra moved into the table; the Zoho column renamed "Zoho Books", with Z2-Z3 marked as global and Z4 as India help pages (§13.2) |
| PP-1 | Portfolio pass | Minor | Accepted | Boundary corrections: no project in the portfolio sends outbound webhooks (each offers a pull feed); offline field PWAs and WhatsApp belong to Sanf and Tasyeer; Tasyeer leads multi-channel notifications. Mizan's own scope is unchanged (§1, §14) |
| PP-2 | Portfolio pass | Major | Accepted | The entity policy and the portal fence are declared `AS RESTRICTIVE`, because Postgres ORs permissive policies with the tenant policy, so a permissive second policy narrows nothing. The fence is keyed on the principal kind, fails closed, and is checked over `pg_policies` in CI. This reuses the fence Tasyeer leads instead of a second variant (§8.1) |
| PP-3 | Portfolio review | Minor | Accepted | The portfolio's names and gates: `app.auth.mode=demo|prod` (was demo and local), and startup fails if persona logins are enabled in `prod`; `GET /api/meta/ai` and the AI-off assertion exist from R1; a minimal Proof page (invariant gauges, RLS coverage, test counts from artifacts) ships at the R1 gate and the complete one in R3; the RLS test covers every relation the app role can read, and the fence is tested for staff, portal, system and missing-principal sessions |

PP rows come from the portfolio pass and review of 2026-12-14, which checked the three briefs against each other. They change no module or table count; PP-3 moves the Proof page's first version into R1.
