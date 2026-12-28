/**
 * Disputes (SPEC 5.7, PRODUCT 4.3, internal design in {@code docs/spec/disputes.md}): exceptions raised by settlement,
 * banking and the disputes detectors, claims against couriers with their evidence packs, courier responses, recoveries
 * and write-offs.
 *
 * <p>This base package is the module's public API and changes only additively:
 * <ul>
 *   <li>job payloads other modules enqueue: {@link app.mizan.disputes.RaiseExceptions} of
 *       {@link app.mizan.disputes.ExceptionDraft}s (settlement, banking), plus the job type names in
 *       {@link app.mizan.disputes.DisputesJobs};</li>
 *   <li>the business event payloads disputes submits to the ledger: {@link app.mizan.disputes.ClaimRecovered} and
 *       {@link app.mizan.disputes.WriteOffApproved} (SPEC 4.3);</li>
 *   <li>the enums those payloads and the SQL views ({@code disputes.v_exception}, {@code v_claim}, {@code v_recovery},
 *       {@code v_claim_line}, {@code v_recovery_allocation}) use.</li>
 * </ul>
 * Other modules never inject a disputes bean (SPEC 4.1): they enqueue {@code disputes.raise-exceptions} with
 * {@code JobQueue.enqueue(DisputesJobs.RAISE_EXCEPTIONS, new RaiseExceptions(drafts))} in their own transaction, and read
 * disputes data through the views. Disputes reads contract terms only through the SQL view
 * {@code settlement.v_contract_terms}, never through settlement's Java API.
 */
// SPEC 4.1 (Modulith-verified): the only modules this one may use.
@ApplicationModule(allowedDependencies = {"platform :: *", "ledger", "intake"})
package app.mizan.disputes;

import org.springframework.modulith.ApplicationModule;
