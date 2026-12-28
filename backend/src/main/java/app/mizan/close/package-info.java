/**
 * Close (R2b, PRODUCT module 8; docs/spec/r2b.md): the month-end checklist, close procedures (accruals, FX
 * revaluation, inventory true-up), recurring journals and period transitions.
 *
 * <p>Public API: the business-event payloads {@link app.mizan.close.RecurringJournalPosted},
 * {@link app.mizan.close.EventReversal}, {@link app.mizan.close.FxRevalued},
 * {@link app.mizan.close.InventoryTrueUpApproved}, the job payload {@link app.mizan.close.RunChecks} and the job types of
 * {@link app.mizan.close.CloseJobs}. SQL contract: {@code close.v_*} (V131).
 *
 * <p>Lane CLS decisions (R2 build):
 * <ul>
 *     <li>"Unverified statement" ({@code no_unverified_statements}) = an intake statement still {@code PENDING} (spot
 *     check or revision approval outstanding; intake has no UNVERIFIED statement state), kinds REMITTANCE, WALLET,
 *     PAYOUT, MARKETPLACE, BANK, CARD.</li>
 *     <li>{@code fee_vat_pending} reads {@code tax.fn_fee_invoice_tieout} for the period's month only; it is never FAIL.</li>
 *     <li>{@code inventory_true_up} is PENDING (not PASS) between the approval and the POSTED event.</li>
 *     <li>A CHECK outcome moves its task: PASS or NOT_APPLICABLE -> DONE, a BLOCKING FAIL -> BLOCKED, WAIVED stays.
 *     Humans finish MANUAL tasks only (a human DONE on a CHECK goes through the MZ024 guard; on a PROCEDURE it is
 *     refused).</li>
 *     <li>Without a stock count the INVENTORY_TRUE_UP procedure answers 409 {@code stock_snapshot_missing}; the task is
 *     then waived (CLOSE_WAIVER) to soft-close.</li>
 *     <li>The ACCRUALS task is DONE by rule when its recurring keys and the {@code ExpectedFees*} keys settlement
 *     submitted for the period are POSTED (the fee jobs that have not run yet are not waited for).</li>
 *     <li>Reopen refusals answer 409 {@code period_transition_refused} with {@code rule} (r2b 7.1), checked by close
 *     before {@code ledger.Periods.reopen}.</li>
 *     <li>{@code PeriodTransition.balances} sums come from {@code ledger.fn_period_movements} of the period.</li>
 *     <li>The nightly scheduler of {@code close.run-checks} is the clock listener only (demo clock advances); no cron.</li>
 * </ul>
 */
// docs/spec/r2b.md 13.5 (Modulith-verified).
@ApplicationModule(allowedDependencies = {"platform :: *", "ledger", "settlement", "banking", "intake"})
package app.mizan.close;

import org.springframework.modulith.ApplicationModule;
