/**
 * The R2 acceptance tours' steps (PRODUCT 11, "Acceptance tour: `e2e/tours/r2*-*.spec.ts`"), verbatim with the bold markers
 * removed, like R1_STEPS. They are the tours' `test.step` titles.
 */
export const R2A_STEPS = [
  '1. The mock ETA sync turns a received three-line invoice into a DRAFT bill with vendor, lines, tax codes and suggested accounts; evidence reads VALID. A supplier credit note arrives the same way.',
  '2. The accountant codes and submits the bill; the finance manager approves, and the accountant cannot. The owner approves the bill above the second threshold.',
  '3. The admin tries to grant themselves the finance-manager role and is refused with a segregation-of-duties problem type. Granting the role to the accountant instead becomes a pending approval for the owner.',
  '4. The supplier (portal) requests a bank-detail change. The accountant records the call-back, and the owner approves with step-up (the demo authenticator panel). The vendor shows COOLING_OFF and is skipped by the next run.',
  '5. The accountant proposes a payment run: the credit note reduces the vendor\'s total, and one vendor is paid by post-dated cheque. The finance manager approves. The treasurer generates an XSD-valid pain.001, whose hash is shown, and releases it with step-up. The approver cannot release it, and a user who holds both the accountant and treasurer roles cannot release a run they prepared.',
  '6. A bank statement with the run\'s debit is imported. Payments become CLEARED and bills PAID. The supplier portal shows "Paid", the remittance advice with its withholding line, and the statement of account.',
  '7. The employee requests an advance; the line manager approves it in the portal, then finance; the treasurer pays it from the cash box. The employee uploads two receipts and submits a claim; a second submission with the same Idempotency-Key is deduplicated. The claim is approved and settles the advance, the remainder is returned to the cash box, and the cash count balances.',
  '8. A customer refund for a returned COD order is approved within limits and paid in a run; Sales returns and Output VAT are reversed.',
  '9. The courier scorecard and the leakage report render, and the courier balance tie-out flags a difference against the reported wallet balance.',
] as const

export const R2B_STEPS = [
  '1. The fee-invoice tie-out matches one courier\'s fee invoice and reclassifies its VAT; the seeded missing invoice is listed by the close check.',
  '2. Output-document coverage flags the planted DELIVERED_WITHOUT_DOCUMENT and RETURN_WITHOUT_CREDIT_DOCUMENT cases, and the "VAT return vs authority documents" report renders.',
  '3. The finance manager builds the Egypt VAT return, drills from a box down to the reverse-charged ad charge on the company card, and locks it: the settlement journal posts and a TAX payment request appears. The return is marked filed with a typed reference.',
  '4. The close auto-checks run, and one fails on a planted unreconciled bank line. The analyst fixes it and the checks pass. The accrual, the FX revaluation and the inventory true-up run; then soft close, then close.',
  '5. A delayed OrderDelivered webhook dated in the closed month is replayed. It posts into the next open period with `late = true` and appears in the late-postings report.',
  '6. Posting a manual journal into the closed period returns 409 with the problem type `/problems/period-closed` and the period id, and no database text.',
  '7. Reopening an older period is refused. Reopening the latest one needs the owner\'s approval with step-up; re-closing recomputes its balances.',
  '8. The P&L and balance sheet print views render in English and Arabic. The Zoho Books export shows its checksum, and re-exporting the same batch is idempotent.',
  '9. The audit chain verifies its chained prefix and reports the tail lag.',
] as const

export const R2C_STEPS = [
  '1. On the KSA entity, an order shipped with the platform\'s labels reconciles hop by hop: AWB → carrier → platform wallet (the Sunday or Wednesday settlement) → bank.',
  '2. A supplier\'s UBL XML invoice parses into a draft bill. Another invoice\'s QR decodes and matches its bill, and a planted mismatch is flagged.',
  '3. A card-gateway payout is matched to orders and to the bank, and a chargeback becomes an exception.',
  '4. A marketplace week with a negative balance opens `PROVIDER_AP` and clears against the next week\'s statement.',
  '5. A freight bill allocated to a consignment changes the SKU costs (landed cost).',
  '6. The 13-week forecast shows P10/P50/P90 bands, with payroll and VAT payable among the outflows. The scenario "courier B pays one week late" moves inflows from week 2 to week 3.',
  '7. Profitability by courier and payment method renders; an order drill-down shows its ACTUAL and ESTIMATED components; the group cash tile names its rate source.',
] as const
