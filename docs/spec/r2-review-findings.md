# R2 review findings (one pass; status is recorded by the fixer)

## Status (22 December 2026)

Every finding was checked against the code and was real; all are fixed. "Test" names the case that covers
the fix; the cases were written with the fixes and were not run against the old code. The cases of SEC-1 (cash), SEC-6, SEC-9,
M7 (bank coding), M16 and of the pending bank change were added at the R3 gate; all six found the fixes correct.

| Finding | Status | Test |
|---|---|---|
| SEC-1 grant caps at release and cash payment | fixed | `PayablesReviewIT.aReleaseAboveTheGrantsCapIsRefused`, `aCashPaymentAboveTheGrantsCapIsRefused` |
| SEC-2 idempotency under the portal fence | fixed by the seed agent (D-S11) | R2a tour, portal steps |
| SEC-3 somebody else's advance | fixed | `PayablesReviewIT.aBillSettlesOnlyItsOwnVendorsPrepayment` |
| SEC-4 call-back number and user links | fixed | `R2PlatformIT.theCallBackNumberAndTheUserLinksNeedTheirOwnPermission` |
| SEC-5 decompression bomb | fixed (40 megapixels) | `ImageScrubberTest` |
| SEC-6 empty receipt part | fixed | `PayablesReviewIT.anEmptyReceiptPartIsNoReceipt` |
| SEC-7 CSV formulas behind white space | fixed | `PaymentFilesTest` |
| SEC-8 last editor approves the bill | fixed | `PayablesReviewIT.whoeverLastEditedABillCannotApproveIt` |
| SEC-9 GIF and WEBP keep their metadata | fixed: refused with 415 | `DocumentsIT.refusesImagesItCannotStrip` |
| M1, M2, M9 VAT return and rules | fixed by the seed agent | R2b tour |
| M3 foreign bill paid in its own currency | fixed (ADR-018) | `LedgerR2IT.aUsdBillPaidInUsdPostsTheRateDifferenceWithoutTradingLegs` |
| M4, M8 discounts and prepayments | fixed (ADR-018) | `PayablesReviewIT.aRunTakesTheEarlyDiscountAndTheLedgerClosesTheBill`, `aRunNetsTheVendorsPrepaymentAndAFailedPaymentGivesItBack` |
| M5 evidence of a credit note | fixed | `PayablesReviewIT.theEvidenceOfACreditNoteMovesNegativeVat` |
| M6 pending VAT of a coded bank line | fixed | `R2RulesTest.pendingVatOfACodedBankLineWaitsForItsEvidence` |
| M7 VAT on a line without VAT treatment | fixed (bills and bank coding) | `PayablesReviewIT.aLineWithoutVatTreatmentRefusesVat`, `BankingFlowIT.codingWithoutVatTreatmentRefusesVat` |

A second list reached the fixer with the task (M10 to M16 and SEC-A1 to SEC-A12; the SEC-A items without a row above):

| Finding | Status | Test |
|---|---|---|
| M10 refund cancelled while its payment is in a run | fixed: 409 `refund_in_payment_run` | `CommerceR2IT.aTransferRefundWalksRequestedApprovedPaidAndBack` |
| M11 void after an evidence event | fixed | `PayablesReviewIT.voidingReversesTheEvidenceEventsToo` |
| M12 evidence before approval | fixed | `PayablesReviewIT.evidenceBeforeApprovalChangesTheLinesAndPostsNothing` |
| M13 payroll imported again | fixed | `PayablesReviewIT.aNewPayrollRevisionCancelsTheRequestedTaxPayments` |
| M14 accrual of a revision retired since | fixed | `CloseFlowIT.aRevisionInForceInThePeriodStillAccruesAfterItsSuccessor` |
| M15 foreign outflows in the forecast | fixed | `ForecastIT.foreignOutflowsAreConverted` |
| M16 subledger check counts scheduled payments | fixed, advances included | `ApAdvancesTieIT`; R2b tour |
| SEC-A2 payment file readable as an export | fixed: `PAYMENT_FILE` | `PayablesReviewIT.aPaymentFileIsAPaymentFileForWhoeverMayReleaseIt` |
| SEC-A4 approval limits ignore the currency | fixed | `ApprovalsIT.aForeignAmountIsJudgedInTheFunctionalCurrency` |
| SEC-A5 who submits and releases a run | fixed | `PayablesReviewIT.onlyThePreparerSubmitsARunAndNeverApprovesIt` |
| SEC-A6 invitation link in the outbox | fixed (ADR-017) | `DocumentsIT.aSecretInAMailReachesOnlyTheOperatorsSpool` |
| SEC-A8 portal permission per request kind | fixed | `PayablesReviewIT.thePortalChecksThePermissionOfTheKind` |
| SEC-A11 tax payment to any party | fixed | `PayablesReviewIT.aTaxPaymentGoesOnlyToAnAuthority` |

## SEC-1 (blocker) backend/src/main/java/app/mizan/payables/internal/RunService.java

Delegation amount caps are never enforced on money commands. Releasing a payment run and paying cash (PAID_CASH) skip UserGrants.requireWithinCap, so a capped delegate can move any amount.

Evidence: RunService.releaseRun (lines 691-707) checks permission, then SoD, then step-up, with no cap check. PaymentService.paidCash (line 240, which moves cash at 257) has no cap check either. A grep shows requireWithinCap (UserGrants.java:77) has no callers. r2a B8/B12 and D7 require 403 amount_cap_exceeded. Breaking input: the seeded delegation 0003-...0201 gives the accountant treasurer rights capped at 200,000.00 EGP. A run of 300,000.00 in FILE_GENERATED, released by that user with step-up, ends RELEASED instead of 403.

Fix: In releaseRun, after the SoD checks and before seams.requireStepUp(), call grants.requireWithinCap(user, PAYMENTS_RELEASE, run.entityId(), run.totalMinor(), today). In paidCash, call it with CASH_MANAGE and p.amountMinor() before moveCash.

## SEC-2 (blocker) backend/src/main/java/app/mizan/platform/web/IdempotencyStore.java

Inside a portal session, the idempotency reservation inserts idempotency_key without user_id. The table has a portal fence on user_id, so the insert breaks the policy's WITH CHECK and every POST /api/portal/requests fails. Even if it got through, replay could never find the row.

Evidence: IdempotencyStore.reserve (lines 33-44) inserts only (tenant_id, scope, key, fingerprint). V9_3__platform_r2a_portal.sql:271 calls platform_enable_portal_fence('idempotency_key', null, 'user_id', ...). The predicate for kind 'portal' is user_id = platform_portal_user_id(), which is NULL here, so the row is rejected. TenantSessionFilter (lines 95-98) binds callAsPortal before the HandlerInterceptor runs, so the REQUIRES_NEW transaction gets app.principal_kind=portal. Breaking input: the r2a tour step 7 claim from Salma with an Idempotency-Key should give 201 and then a replay; instead the RLS violation returns 500/403. find() is fenced the same way, so the replay header cannot work either.

Fix: Have reserve/find/complete/release write and filter user_id = EntityScope.portalUserId().orElse(null), or set the column from a trigger default of platform_portal_user_id(). Add a portal case to IdempotencyIT.

## SEC-3 (major) backend/src/main/java/app/mizan/payables/internal/BillService.java

A portal employee can attach another employee's advance to their own claim. On approval, the claim is settled against that other person's open advance.

Evidence: PortalService.claim (lines 324-327) passes c.advancePaymentId() from the request straight into BillInput without checking that the advance belongs to `me`. BillService.approved (lines 458-468) runs as the staff approver, so RLS does not stop it. It loads the advance by id, reduces its open amount and marks the claim PAID. The only check is CLEARED with an open amount; the advance's party_id is never compared. Breaking input: line manager Youssef sees his report's advance id in Q2 `team`. He submits a CLAIM with advancePaymentId = that id. Once approved, the report's advance is cleared without any cash coming back, and Youssef's claim is marked PAID.

Fix: In the portal claim path and again in approved(), require adv.partyId().equals(b.partyId()) and kind = 'ADVANCE'. Otherwise answer 422 advance_not_own, and do not settle at approval.

## SEC-4 (major) backend/src/main/java/app/mizan/platform/payees/PartyService.java

Anyone with vendors:manage can change the vendor-master callbackPhone, the portal identity link (user_id) and manager_user_id directly, with no approval. That defeats bank-detail dual control and the portal fence.

Evidence: Lines 104-109 merge request.settings (including payables.callbackPhone) into the party with no control. Lines 133-136 overwrite user_id and manager_user_id from the request. The audit at lines 141-147 lists only 'settings' and does not list userId at all. JdbcPayeeBankAccounts.onLevelApproved (line 277) trusts settings.payables.callbackPhone as the independent number. Breaking input: the AP clerk does PUT /api/parties/{DELTA-PKG} with settings.payables.callbackPhone set to an accomplice's phone, then proposes a new IBAN. The verifier 'calls back' the accomplice and the change passes VERIFY. Alternatively, PUT with userId set to supplier user Hany moves Hany's portal session to another party's bills, payments and bank details.

Fix: Treat callbackPhone, user_id and manager_user_id as controlled fields. Reject changes to them through PUT unless the actor holds bankaccounts:approve (or the change goes through an approval). Never take userId from the request on update unless the user is an admin. Audit old and new values.

## SEC-5 (major) backend/src/main/java/app/mizan/platform/documents/ImageScrubber.java

Images are fully decoded with no pixel-dimension limit, so a portal user can crash the JVM with a decompression bomb.

Evidence: Line 22: ImageIO.read(content) on any JPEG/PNG upload, receipts and supplier invoices included (DocumentService line 72). The only limit is 25 MB of compressed size, and the heap is -Xmx768m. Breaking input: a roughly 50 KB PNG declaring 30000x30000 pixels, sent as a receipt part of POST /api/portal/requests kind=CLAIM, makes ImageIO allocate about 3.6 GB and throws OutOfMemoryError.

Fix: Use ImageIO.getImageReaders, read getWidth(0)/getHeight(0) from the header first, and refuse above about 40 MP with 422 image_too_large before decoding.

## SEC-6 (minor) backend/src/main/java/app/mizan/payables/internal/PortalService.java

An empty receipt part gets around the receipt-required policy.

Evidence: Line 285 only checks receipt == null. A 0-byte part is not null, so no 422 is raised. Line 290 then skips storing it because isEmpty(), and the line is saved with receiptId null and no policy flag. Breaking input: a CLAIM line over receiptRequiredAboveMinor with receiptPart naming a 0-byte file goes through.

Fix: Treat receipt == null || receipt.isEmpty() as missing before the receipt_required check.

## SEC-7 (minor) backend/src/main/java/app/mizan/payables/internal/PaymentFiles.java

The payment-file CSV writer does its own formula neutralization and misses leading tab, CR and leading-space variants that CsvSafe.text covers. Supplier-controlled text reaches the bank CSV and the cheque list.

Evidence: csv() at lines 203-213 only checks charAt(0) against "=+-@". The reference and invoices columns carry vendor_invoice_number, which a supplier sets through portal Q5 BILL. Breaking input: vendorInvoiceNumber "\t=HYPERLINK(\"http://x\",\"1\")" or " =1+1" is written to the cheque list unescaped.

Fix: Use app.mizan.platform.text.CsvSafe.text for every text cell in bankCsv and chequeList.

## SEC-8 (minor) backend/src/main/java/app/mizan/payables/internal/BillService.java

Maker-checker on bills binds only the submitter. The user who created or last edited a bill's amounts and coding can still approve it if someone else clicks submit.

Evidence: markSubmitted (lines 359-371) opens the approval with maker = s.userId(), the submitter. created_by (line 134) and the editor of a RETURNED or REJECTED bill (update, line 154) are never treated as makers, and ApprovalService only blocks makerId and earlier deciders. Breaking input: clerk A creates or edits a bill to 95,000.00, clerk B submits it, and A (holding bills:approve) approves level 1 without a 409.

Fix: Record last_edited_by on bill create and update. Refuse submit when the submitter differs from last_edited_by, or pass last_edited_by as the approval maker.

## SEC-9 (minor) backend/src/main/java/app/mizan/platform/documents/DocumentService.java

Only JPEG and PNG are scrubbed. GIF and WEBP uploads, which ContentSniffer accepts, keep their EXIF/XMP (GPS) metadata, against PRODUCT 8.9 'EXIF stripped'.

Evidence: Line 72 calls ImageScrubber only for image/jpeg and image/png. ContentSniffer (line 76) accepts GIF and WEBP. Breaking input: a portal receipt sent as a .webp with GPS EXIF is stored unchanged and served back through document content.

Fix: Refuse GIF and WEBP for UPLOAD kinds (422 unsupported_image), or convert them to PNG through the scrubber.

## M1 (blocker) backend/src/main/java/app/mizan/tax/internal/VatReturns.java

The VatReturnLocked settlement journal does not balance whenever input VAT exists, so the VAT lock never posts.

Evidence: Lines 323-337 send lines = sum(amount_minor) from tax.fn_return_postings for boxes O2, RC2, I2 and I3. V127:79 signs I2 and I3 debit-positive, so INPUT_VAT and INPUT_VAT_RC arrive as positive amounts. The rule at eg-system.json:182-187 posts them unchanged, which means Dr Input VAT again instead of Cr. Net (boxesJson: O2+RC2-I2-I3) is credited to VAT_PAYABLE. Example from the tour data: O2=14,000.00, I2=5,000.00 gives Dr 19,000 against Cr 9,000. The journal is unbalanced and the event FAILS. R2RulesTest:165-171 passes only because it feeds I2 as -500000, which this producer never sends. TaxIT only checks that the event row exists.

Fix: Negate the I2 and I3 line amounts in lockReturn: select sum(case when box in ('I2','I3') then -amount_minor else amount_minor end). Add an IT that asserts the VatReturnLocked journal is POSTED and that OUTPUT_VAT, INPUT_VAT, OUTPUT_VAT_RC and INPUT_VAT_RC come to zero.

## M2 (blocker) backend/src/main/resources/postingrules/r2a.json

Reverse-charge VAT on a foreign-currency bill is posted as EGP using the bill-currency minor amount, with no FX conversion.

Evidence: BillService.writeLines:220-223 sets rc_vat_minor = bp(netMinor, rate) in the bill currency (USD cents). r2a.json:8-9 and 21-22 post rcVatMinor with currency $.functionalCurrency. BillApproved has no functionalCurrency member, so the path is null and the ledger defaults to EGP. For the Orbit bill (USD 1,000.00 at 48.00), rcVatMinor=14000 posts EGP 140.00 instead of EGP 6,720.00. The r2b tour asserts rcAmountMinor 672_000 (e2e/tours/r2b-tax-and-close.spec.ts:140,277). RC2/I3 and the VAT return are understated by about 48 times.

Fix: Either post the RC lines in the bill currency (amount rcVatMinor, currency $.currency) and let the ledger convert at the document-date rate, or compute an EGP rc amount at approval and put it in the payload. Drop the dead $.functionalCurrency path.

## M3 (major) backend/src/main/java/app/mizan/ledger/internal/PostingService.java

Any PaymentReleased in a non-functional currency fails to post. Foreign-currency payments that D18 says are supported cannot be booked.

Evidence: The payment-released rule (r2a.json:38-46) puts the AP allocation as CARRYING and Payments in transit (PIT) in $.currency (USD). In resolve() (lines 478-519) the CARRYING line is skipped from the residue, but the USD PIT line is converted (converted=1, residue=-49,000.00). That exceeds 1, so it throws fx_residue at :517. Even past that point, carry() (:392-441) adds CURRENCY_EXCHANGE_USD -T while the PIT already holds -T USD, so the USD total is -T and checkBalanced fails. Breaking input: a run in USD paying a USD bill from a USD bank account (RunService groups by currency).

Fix: When the money leg is in the item's currency, skip CARRYING and trading legs for that currency. Post the PIT at the spot rate and put AP carrying minus spot into REALIZED_FX directly. Alternatively, exclude non-carrying lines of the carried currency from the resolve() residue check and net them in perCurrency.

## M4 (major) backend/src/main/java/app/mizan/payables/internal/RunService.java

Supplier prepayments (SUPADV) are never applied to later bills. The vendor is paid in full again and Supplier advances never clear.

Evidence: Run netting (lines 204-227) nets only CREDIT_NOTE bills, and there is no SUPADV or PREPAYMENT handling anywhere in RunService (grep finds only the comment at 248). PRODUCT 4.4 and D17 require 'applied to a later bill: Dr Accounts payable / Cr Supplier advances' by netting inside runs. Breaking input: PREPAYMENT of 10,000 is CLEARED, then a 30,000 bill from the same vendor is proposed for 30,000 and SUPADV:{id} stays open.

Fix: In step 4, after credit notes, add allocations {openItemKey: SUPADV:{id}, accountKey: SUPPLIER_ADVANCES, amountMinor: -take} for the party's CLEARED PREPAYMENT payments with advanceOpenMinor > 0. Increase advance_settled_minor when the run is approved.

## M5 (major) backend/src/main/java/app/mizan/payables/internal/BillService.java

E-invoice evidence linked to a PENDING_EVIDENCE credit note posts with the wrong sign: it increases recoverable Input VAT instead of reducing it.

Evidence: linkEvidence (:578-584) sends vatLines() with positive vat_minor for every bill kind. The bill-evidence-received rule (r2a.json:26-31) always posts Dr INPUT_VAT / Cr INPUT_VAT_PENDING [EVID:{id}]. A credit note's CreditNoteApproved already opened EVID:{cnId} on the credit side (Cr pending), so the evidence posting grows that item instead of clearing it, and books Dr I2. Breaking input: a manual CN with VAT 140 and evidence MISSING, approved, then ETA sync links the received credit note. I2 goes up by 140 when it should go down by 140, and EVID never closes. evidenceChanged (:612-618) has the same problem for BillEvidenceCancelled.

Fix: Negate vatMinor in the BillEvidence lines when b.isCreditNote(), or add credit-note variants of both rules.

## M6 (major) backend/src/main/resources/postingrules/eg-system.json

A coded bank line with vatTreatment PENDING_EVIDENCE books its VAT as recoverable INPUT_VAT, so it reaches VAT return box I2 without evidence.

Evidence: BankLineCodingService.TREATMENTS (:46) allows PENDING_EVIDENCE. The CODED VAT lines at eg-system.json:113 and :117 send every treatment other than NON_RECOVERABLE and NONE to INPUT_VAT. That breaks PRODUCT 4.4: without evidence, VAT goes to Input VAT pending evidence. Breaking input: a bank line of -1,140 coded as net 1,000, VAT 140, PENDING_EVIDENCE gives Dr INPUT_VAT 140 tagged EG-VAT-14, which lands in I2 and lowers VAT payable.

Fix: Add a PENDING_EVIDENCE branch that posts to INPUT_VAT_PENDING with key EVID:BANKLINE:{bankLineId} and tax code EG-VAT-14-PEND (both directions), and restrict INPUT_VAT to RECOVERABLE.

## M7 (major) backend/src/main/java/app/mizan/payables/internal/BillService.java

A line with treatment NONE (or a no-VAT tax code) plus a client-supplied vatMinor > 0 produces an unbalanced BillApproved journal.

Evidence: writeLines:224-225 sets lineVat = l.vatMinor() for NONE or no-VAT codes, and total = net + vat (:269). The bill-approved rule has no VAT line for NONE (r2a.json:4-10), so AP is credited net+vat while only net is debited. The DB check bill_line_rc_check does not forbid vat_minor > 0 with NONE. The bill reaches APPROVED and the event FAILS. BankLineCodingService:97-105 has the same hole: treatment NONE with vatMinor > 0 counts in total, but eg-system.json:110-117 posts no VAT line, so BankLineCategorized is unbalanced.

Fix: Reject vatMinor > 0 when the treatment is NONE or the code is no-VAT (422 invalid_amount) in both BillService.writeLines and BankLineCodingService. Alternatively, force vat to 0 there.

## M8 (minor) backend/src/main/java/app/mizan/payables/internal/RunService.java

Early-payment discounts are never taken: bills are pulled into the run for their discount deadline but paid gross.

Evidence: The proposal query (:140) includes bills with early_discount_until >= value date. BillService:143 computes early_discount_minor. Yet every allocation is written with discountMinor 0 (:192), so the PURCHASE_DISCOUNTS line in payment-released is always 0. PRODUCT 4.4 step 7 says early-payment discounts whose deadline falls in the horizon are taken.

Fix: When value <= early_discount_until, set the allocation's discountMinor to b.earlyDiscountMinor() (pro rata if partially paid) and subtract it from d.gross, so that payment amount = gross - discount - wht.

## M9 (minor) backend/src/main/java/app/mizan/tax/internal/VatReturns.java

When a VAT return nets to zero (for example a period with only reverse charge, where RC2 equals I3), no settlement journal posts, and the RC/VAT balances are never cleared.

Evidence: lockReturn submits VatReturnLocked only if net != 0 (:347-349). The next return excludes those postings through prev_watermark, so OUTPUT_VAT_RC and INPUT_VAT_RC (or offsetting OUTPUT_VAT and INPUT_VAT) carry balances indefinitely. Breaking input: a month whose only tax postings are the Orbit reverse charge.

Fix: Submit the event whenever any settlement line is non-zero. The rule already omits the VAT_PAYABLE and VAT_REFUNDABLE lines when net is 0.
