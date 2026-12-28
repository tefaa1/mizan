/**
 * The R1 acceptance tour's steps (PRODUCT 11, "Acceptance tour: `e2e/tours/r1-cod-order-to-cash.spec.ts`"), verbatim
 * with the bold markers removed. They are the tour's `test.step` titles; `tests/tour-steps.spec.ts` compares them with
 * docs/PRODUCT.md, so a change to PRODUCT's text fails until the tour follows it.
 */
export const R1_STEPS = [
  '1. Open the landing page, choose "Open the demo", and pick the accountant. A sandbox is claimed, and the header shows "Simulated data" and the business date. The step first asserts that AI is off: `/api/meta/ai` reports `off` and no AI control is rendered.',
  '2. Go-live. The entity\'s go-live is IMPORTED: the opening trial balance and the couriers\' pending-COD exports are loaded. The accountant runs the tie-outs, which turn green (TIED_OUT), and submits; switch persona to the finance manager (same sandbox), who approves. The opening journal posts and the opening period closes.',
  '3. Switch to the analyst. The cockpit\'s "Cash at couriers" and "Unexplained COD gap" equal the report API\'s values.',
  '4. A seeded delivered COD order shows its delivery journal and its open Cash-at-courier item in the money journey. An exchange and a return pickup net correctly in the waterfall.',
  '5. Upload a statement in a known layout. The template is auto-selected and the badge reads "Summary totals match". It clears pre-go-live AWBs with zero UNKNOWN_SHIPMENT. Re-uploading the same file reports that it was already imported.',
  '6. Upload the hard never-seen layout. The baseline fails in red. In the mapper, map the columns and choose the date format, digit set, sign convention and summary-sheet locator; the oracle passes; activate; the statement posts. The legitimate COD edit, partial delivery and refusal fee raise no exception, the planted short collection does, and the two planted fee overcharges show expected and charged amounts.',
  '7. Upload the courier\'s corrected re-issue of an earlier statement. The diff view lists the changed AWBs, and only the difference posts.',
  '8. Import the seeded bank XLSX with Arabic narrations. Auto-match progress streams over SSE. One credit is matched to three remittances by subset-sum, with connector lines; one ambiguous case waits in review.',
  '9. The analyst proposes a manual match for a leftover, and their Approve button is disabled. Switch to the finance manager, who claims it from the queue and approves with the keyboard; the clearing journal appears.',
  '10. Create a claim from the delivered-not-remitted exceptions; the claimable amounts show the contract cap. Open the bilingual evidence pack, download the CSV (the test checks that no cell starts with an unescaped `=`, `+`, `-` or `@`), send it to the simulated outbox, and record the courier\'s acknowledgement.',
  '11. Import the courier\'s response file: two lines ACCEPTED, one REJECTED with a reason code. Record the courier\'s credit note for the accepted total; it allocates automatically and the claim moves to SETTLED. The finance manager accepts the rejection, and the claim is CLOSED. "Recovered this month" rises by the amount the API computes.',
  '12. Advance the business clock by 10 business days. A planted exception passes its claim window, becomes EXPIRED and proposes a write-off.',
  '13. Export the period\'s summarized journals as the generic CSV. The tie-out shows exported control totals equal to Mizan\'s balances, and bank-side journals are excluded.',
  '14. The trial balance balances, the invariants endpoint returns zero for every check, and the cockpit gap has dropped by exactly the matched and recovered amounts. The minimal Proof page shows the invariant gauges at zero, full RLS coverage and the test counts.',
  '15. "Reset demo" gives a fresh sandbox showing the seed values and the seed\'s business date.',
] as const
