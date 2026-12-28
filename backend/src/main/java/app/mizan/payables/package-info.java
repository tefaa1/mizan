/**
 * Payables (R2a, PRODUCT module 7; docs/spec/r2a.md): supplier bills, expense claims, advances, payment runs, payments
 * and payment files; the portal controllers ({@code payables.portal}) serve employees and suppliers.
 *
 * <p>Public API (this package, additive changes only after the contracts phase): the business-event payloads
 * ({@link app.mizan.payables.BillApproved}, {@link app.mizan.payables.BillVoided},
 * {@link app.mizan.payables.BillEvidence}, {@link app.mizan.payables.PaymentReleased},
 * {@link app.mizan.payables.PaymentFailed}, {@link app.mizan.payables.AdvanceReturned},
 * {@link app.mizan.payables.PayrollImported}, {@link app.mizan.payables.PayrollSuperseded}) and the job payload
 * {@link app.mizan.payables.SendRemittanceAdvice}. SQL contract: {@code payables.v_*} (V102).
 */
// docs/spec/r2a.md 13.4 (Modulith-verified): the only modules this one may use.
@ApplicationModule(allowedDependencies = {"platform :: *", "ledger", "intake", "tax", "banking", "commerce"})
package app.mizan.payables;

import org.springframework.modulith.ApplicationModule;
