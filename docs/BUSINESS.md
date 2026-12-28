# Mizan: business case

> Derived from `docs/PRODUCT.md` (v2). **Everything about customers, market and pricing below is an assumption to
> test, not a finding.** Competitor statements cite PRODUCT.md section 13's sources, read on 2026-12-14 (a source marked
> `*` came from search-result extracts). Numbers about the demo come from scripts and are stamped where they appear;
> there are no customers, testimonials or traction claims, because there are none.

## 1. The problem

E-commerce brands in Egypt and Saudi Arabia still collect much of their revenue cash on delivery. The money arrives
through couriers, aggregators and platform wallets, net of fees, days or weeks after delivery, in statements whose
layouts differ per provider and are often in Arabic with Arabic-Indic digits.

What goes wrong is less the waiting than what arrives with the cash:
- **Unchecked deductions.** Shipping, COD, return and weight fees and the VAT on them are deducted line by line. Wrong
  weight bands, returns charged as deliveries, refusal fees and edited COD amounts hide in thousands of lines while the
  accounting system sees one deposit.
- **Cash that never arrives.** Parcels delivered but never remitted, short collections and duplicate charges are found
  late or never, after the courier's claim window has closed.
- **No proof.** Founders cannot answer "how much cash is at couriers right now, and how much of it is overdue?" without
  a spreadsheet afternoon. Month-end writes the unexplained gap off.

Couriers are paying faster (Bosta and Fincart advertise next-day COD transfers [B1, F1]); a shorter cycle makes the
audit more urgent, because there is less time to catch a short payment before the next one arrives.

## 2. Who buys (assumption)

The first segment to test: the finance team of a direct-to-consumer brand or multi-channel merchant in Egypt (then
Saudi Arabia) that ships with several couriers or an aggregator: a founder or CFO, a finance manager, one to a few
accountants or finance-ops analysts. They sell through their own store (Shopify-type or Salla-type platforms), sometimes
a marketplace, and keep their general books in Zoho Books, Qoyod, Odoo or an accountant's system.

Signals that would confirm the segment (to collect in interviews, not yet collected):
- at least two couriers or one aggregator, and statements reconciled in spreadsheets today;
- a named person who spends days per month on courier reconciliation;
- disputes with couriers handled in chat threads, with recoveries the team cannot quantify.

Not a v2 segment: bookkeeping firms serving many merchants (a firm can run each client as its own tenant; a practice
layer is future work).

## 3. What Mizan does for them

| Job | Today | With Mizan |
|---|---|---|
| Know what couriers owe | Excel and VLOOKUPs | Every parcel's COD as a ledger open item; cash at couriers, in transit and in banks on one cockpit |
| Check what couriers deducted | Rarely done | A fee audit against effective-dated contracts and rate cards, also through aggregators |
| Get leaked cash back | Chat threads, missed windows | Exceptions with exposure and claimable amounts, claims with bilingual evidence packs, claim windows in business days, courier answers imported as files, recoveries allocated and posted |
| Prove cash against the bank | Month-end guesswork | Bank statements matched to remittances, including one transfer covering several statements, under maker-checker |
| Keep the books right | One deposit per courier in the books | An order-level subledger feeding a double-entry ledger; summarized journals exported with a tie-out (Finance-ops mode), or the full books (Books mode, R2) |
| Pay suppliers and staff safely (R2) | Paper vouchers, WhatsApp approvals | Bills, approvals, payment files, advances and expense claims with segregation of duties |
| Close the month (R2) | From memory | A checklist with automated checks, late-posting rules and a lock the database enforces |
| See the cash and margin ahead (R2) | A spreadsheet | Cash position, a 13-week forecast with bands, contribution margin per order; on the demo's short history the forecast is poor, and the Proof page says so |
| Read a new layout, explain leftovers (R3, optional) | By hand | Two AI assists that only propose, off by default, each beside the manual path. Not a selling point yet: no live model has been tried |

All of it is built and runs on simulated data. Nothing is deployed, and no real bank, courier, store or tax connection
exists: files go in and out by hand.

## 4. Competition and positioning

- **Courier and aggregator tools** cover pieces: ClickPost tracks COD per AWB and runs a recovery workflow [C1]; Fincart
  advertises fast cash reconciliation across its partners [F1]; Wasooli matches Pakistani courier files to Shopify orders
  and flags short payments for $9.99 a month [WS1]. **Statement-to-order matching alone is a commodity.**
- **Payout connectors** (A2X, Synder, Link My Books) summarize marketplace and gateway payouts into QuickBooks or Xero
  [A1, S1, L1]; the pages read do not mention COD courier statements, fee audits, supplier payments or close.
- **Regional accounting suites** (Zoho Books, Qoyod, Wafeq, Daftra, Odoo) cover ledgers, VAT and e-invoicing [Z1, Q1,
  W1, D1, O1]; to them a courier remittance is one bank deposit.
- **Where competitors are ahead by design:** couriers pay faster than any tool can (Mizan moves no money); suites cover
  POS, inventory, payroll, fixed assets, e-invoice issuing and live bank feeds (non-goals).

**Mizan's difference is what follows the match:** the fee audit against contracts, claims that end in recovered cash
inside the window, an order-level subledger in a real double-entry ledger, fee VAT held until the provider's fee
invoice is evidenced, and a close the database enforces.

## 5. Business model (assumptions to test)

| Assumption | Why it might hold | How to test |
|---|---|---|
| A monthly subscription per legal entity, tiered by monthly order volume, with Finance-ops below Books | Value scales with parcels audited; Finance-ops buyers keep their accounting suite | Price-sensitivity questions in interviews; a pilot with a fixed fee |
| Onboarding as a paid service (mapping the client's courier and bank layouts, go-live tie-outs) | Every client has its own layouts; go-live needs care | Track mapping time per layout in pilots |
| Recovered cash pays for the product | Fee overcharges and unremitted parcels are found and claimed | Measure recoveries per 1,000 parcels in pilots; never extrapolate from the simulated demo |
| Local deployment matters to privacy-sensitive clients | Customer data and PDPL concerns | Offer `docker compose up` local audits; ask in interviews |

No price is published in this repository: any figure would be invented. The demo's "recovered this month" and
"overcharges found" values are simulated data from a seeded generator and say nothing about real leakage.

## 6. Go-to-market hypotheses

1. Start with founders and finance managers of D2C brands that use two or more couriers (direct outreach, store-platform
   app listings later).
2. Offer a **one-month courier audit** as the entry product: upload last month's statements, see the overcharges,
   unremitted parcels and an evidence pack per courier, locally or in a sandbox.
3. Expand to bank proof, exports to the existing books (Finance-ops), then payables and close (Books mode).
4. Partnerships with aggregators and accounting firms are channels to explore, not assumptions this plan depends on.

## 7. Validation plan (human-only tasks)

- Ten interviews with finance owners of COD merchants (Egypt first): current process, hours spent, disputes, tools.
- Collect anonymized real statement layouts (couriers, aggregators, banks) with permission, to test the intake mapper
  and oracle against messier files than the generator's. This is the most important input the project lacks.
- Confirm the regulatory data marked "verify" with a local accountant: VAT codes, withholding categories, holidays,
  return windows, retention periods.
- One pilot per country with a fixed scope: one month of statements, go-live tie-outs, recoveries tracked to cash.

## 8. Risks

| Risk | Mitigation |
|---|---|
| Real layouts are messier than generated ones | Oracle hierarchy with an UNVERIFIED path and a second-person spot check; manual mapper; template suspension on drift |
| Couriers pay faster and fix their own errors | Mizan's value moves to proof, recovery tracking and the books, which faster payouts do not provide |
| Clients will not upload customer data | Synthetic-only hosted demo; local audit mode; encrypted customer PII with blind indexes |
| Regulatory content goes stale | Country packs are data with a source and last-verified date; Mizan prepares and checks, humans file |
| The suites add courier reconciliation | The fee audit, claims and the enforced close are deeper than a matching feature; test whether buyers value them |

## 9. Regulatory notes (sources in PRODUCT.md 13)

Egypt: standard VAT 14%, professional services 10%, reverse charge on B2B services from non-residents, monthly returns,
no paper invoices for VAT deduction [T1]; e-invoices through the ETA SDK [T2, T18]. Saudi Arabia: VAT 15% [T11*];
ZATCA e-invoicing with clearance and 24-hour reporting [T6]. Mizan issues and files nothing; it prepares and checks.
Where a value could not be confirmed (withholding rates per category, social-insurance due dates, registration
thresholds), the country pack seeds it as configuration labeled "verify with the current authority schedule".
