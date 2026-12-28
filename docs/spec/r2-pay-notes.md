# R2 lane PAY: decisions and deviations

Lane PAY (payables, portal) of R2: backend `app.mizan.payables` (+ `payables.portal`), migration `V104__payables_build.sql`,
web `features/payables` and `features/portal`. Decisions taken without asking; each names the spec section it touches.

## Platform seams (r2-contracts-notes)

The contracts phase did not land the platform SPIs payables needs. `payables.internal.PlatformSeams` is the one place
that calls them; `ReflectivePlatformSeams` binds to the beans by class name when they exist:

| Seam | Looks for | When missing |
|---|---|---|
| step-up before release (r2a 5.3) | `app.mizan.platform.StepUp` / `.security.StepUp` / `.auth.StepUp`, `require(Duration)` or `require()` | WARN, release proceeds |
| cash box balance (r2a 4.3 PAID_CASH, REMAINDER_RETURNED) | `platform.BalanceGuards` / `.balance` / `.money` / `.cash`, `move(entityId, "CASHBOX:"+code, delta, currency, ref)` | WARN, no guard |
| payee IBAN decryption (file generation) | `platform.parties` / `.party` / `.payees` bean with a 1-arg method containing `decrypt` | 503 `payee_details_unavailable` |
| refund payee (refunds in runs) | `commerce.RefundPayees` / `commerce.Refunds`, method containing `payee` | 503 |
| portal bank account proposal (Q5 BANK_ACCOUNT) | a `propose` method on the party bank account bean | 503 |

Replace the reflection with direct calls once PLAT and COM publish the interfaces.

## Data and schema (V104)

- `payment.vouchers` (CPV/CRV numbers of cash payments), `bill.attachment_document_ids`, `bill.external_settlements`
  (bank matches that settle a bill directly, idempotent per matchGroupId); cloned by `clone_payables_build_columns`
  (tenant clone step 10040).
- `payables.v_cash_expectation` re-created: bills net of expected WHT, plus a payroll row per open `PAYROLL:yyyy-mm`
  item, due on `payables.payrollPayDay` (default 3) of the next month (R2c).
- Fix of V101 `fn_bill_totals_guard`: plpgsql resolved `new.bill_id` on `payables.bill` rows (CASE does not short
  circuit field resolution); the function now reads the bill id through `to_jsonb`. V101 itself is unchanged.

## Behaviour

- Numbers `{PREFIX}-{entity}-{yyyy}-{seq:6}` under an advisory lock per entity, prefix and year.
- Proposal (r2a 5.2, ADR-018): early-payment discounts are applied, an allocation being gross of its discount; cleared
  prepayments are netted as `SUPADV:` allocations; `includeBillIds` on adjust is ignored (only exclusions).
  A run without `moneyAccountId` uses the entity's `payables.defaultMoneyAccountCode`, else its first active bank account.
- Files: pain.001.001.09 validated against a hand-written SUBSET XSD (`app/mizan/payables/files/pain.001.001.09.xsd`;
  the official XSD was not downloaded), bank CSV (BOM, CRLF), cheque list CSV. Stored as `DocumentKind.PAYMENT_FILE`
  (read with `payments:release`, audited); subject key `payment_run:{id}:v{n}:{format}`.
- Remittance advice: plain-text `PRINT` document, subject key `payables.advice:{paymentId}`, emailed to the party's
  email through the outbox; the portal shows the advice lines from the payment's allocations.
- Approvals: BILL (bills:approve), EXPENSE_CLAIM and ADVANCE (spend:approve), PAYMENT (runs:approve), PAYMENT_RUN
  (runs:approve). MANAGER_APPROVED and RETURNED_FOR_INFO are not driven: `ApprovalSubjectHandler` has no per-level or
  return hook.
- Payroll (`payables.process-payroll`): statement line payload `{costCenter, grossMinor, employeeSiMinor,
  employerSiMinor, salaryTaxMinor, netMinor}`, each line must balance (gross = net + employee SI + tax); emits
  PayrollImported, supersedes revisions (PayrollSuperseded, cancels unpaid TAX payments), requests TAX payments to
  parties `SI-AUTH` (SI:{period}) and `ETA` (SALTAX:{period}) due on `payrollTaxDueDay` (default 15) of the next month.
- `payables.request-tax-payment` (R2b): idempotent on the return's open item key.
- Portal claims: lines coded from the category accounts; policy flags DUPLICATE_RECEIPT, OVER_DAILY_MAX, LATE_CLAIM,
  WEEKEND_SPEND (Fri/Sat); 422 `receipt_required` above `expensePolicy.receiptRequiredAboveMinor`.
- Business dates via AppClock; `now()` only for timestamptz audit columns.

## Contract DTO members added

`BillTransitionRequest.acknowledgeDuplicates, note`; `PortalRequestCommand.advancePaymentId, description, netMinor,
vatMinor`. The web uses only the generated types, so these need the OpenAPI regeneration.

## Not done

Refunds web screens (COM's backend), bill detail and entry screens, claim and supplier-bill forms in the portal, the
portal statement and payments pages, landed cost seam beyond `costComponent`/`consignmentRef` on bill lines, the
`@RequiresMode(BOOKS)` gate on portal endpoints.
