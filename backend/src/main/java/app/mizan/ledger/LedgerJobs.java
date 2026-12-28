package app.mizan.ledger;

import java.util.Objects;
import java.util.UUID;

/**
 * Job types of the ledger (SPEC 4.2) and the advisory-lock names that make their wake-ups race-free
 * (docs/spec/ledger.md 8.1).
 *
 * <p>Both jobs are "wake up and drain" items enqueued with {@code JobQueue.enqueueOnce}. An enqueue is suppressed
 * while an identical job is READY or RUNNING, and a RUNNING drain cannot see work committed after its last read. So the
 * producer side holds a shared transaction-scoped advisory lock ({@code pg_advisory_xact_lock_shared(
 * hashtextextended(<lock name>, 0))}) from before its insert until its commit, and the drain takes the same lock
 * exclusively as its first statement: a drain then either runs after the producer committed (and sees its rows) or has
 * committed DONE before the producer's enqueue (which is then not suppressed).
 */
public final class LedgerJobs {

    /** Job {@code profitability.events-posted} (r2c 5): enqueued by the posting worker in the batch's transaction. */
    public static final String PROFITABILITY_EVENTS_POSTED = "profitability.events-posted";

    /** The event types that feed profitability (r2c 5, {@code ProfitabilityFeed.EVENT_TYPES}). */
    public static final java.util.Set<String> PROFITABILITY_EVENT_TYPES = java.util.Set.of(
            BusinessEventTypes.ORDER_DELIVERED, BusinessEventTypes.PARTIAL_DELIVERY,
            BusinessEventTypes.EXCHANGE_DELIVERED, BusinessEventTypes.REFUSAL_FEE_COLLECTED,
            BusinessEventTypes.RETURN_PICKUP_REFUND_PAID_BY_COURIER, BusinessEventTypes.CASH_COLLECTED,
            BusinessEventTypes.REMITTANCE_VERIFIED, BusinessEventTypes.STATEMENT_REVISED,
            BusinessEventTypes.CLAIM_RECOVERED, BusinessEventTypes.WRITE_OFF_APPROVED,
            BusinessEventTypes.PAYMENT_CAPTURED, BusinessEventTypes.GATEWAY_REFUND_ISSUED,
            BusinessEventTypes.WALLET_STATEMENT_VERIFIED, BusinessEventTypes.PAYOUT_VERIFIED,
            BusinessEventTypes.MARKETPLACE_STATEMENT_VERIFIED, BusinessEventTypes.BILL_APPROVED,
            BusinessEventTypes.CREDIT_NOTE_APPROVED, BusinessEventTypes.BILL_VOIDED);

    /**
     * Drains the tenant's PENDING business events into journals. Enqueued by {@link BusinessEvents#submit}
     * ({@code enqueueOnce}, dedupe key = the tenant id); payload {@code {}}; handled by the ledger's posting worker,
     * which evaluates the rules through the {@link JournalComposer} SPI that postingrules implements.
     */
    public static final String POST_EVENTS = "ledger.post-events";

    /**
     * Assigns gapless journal numbers of one entity after commit. Enqueued by the posting worker after it posted into
     * the entity ({@code enqueueOnce}, dedupe key = the entity id); payload {@link NumberJournals}.
     */
    public static final String NUMBER_JOURNALS = "ledger.number-journals";

    /**
     * A go-live file (statement kinds OPENING_TB and OPENING_ITEMS) was published or revised. Enqueued by intake on
     * publish; payload {@code intake.StatementPublished(statementId, entityId, kind, counterpartyId, revision,
     * supersedesStatementId)}; handled by the ledger's go-live service (moves the entity to IMPORTED).
     */
    public static final String GOLIVE_FILE_PUBLISHED = "ledger.golive-file-published";

    /** Payload of {@link #NUMBER_JOURNALS}. */
    public record NumberJournals(UUID entityId) {

        public NumberJournals {
            Objects.requireNonNull(entityId, "entityId");
        }
    }

    private LedgerJobs() {
    }

    /** Name of the advisory lock between {@link BusinessEvents#submit} (shared) and the posting drain (exclusive). */
    public static String postEventsLockName(UUID tenantId) {
        return POST_EVENTS + ":" + Objects.requireNonNull(tenantId, "tenantId");
    }

    /** Name of the advisory lock between posting into an entity (shared) and its numbering run (exclusive). */
    public static String numberJournalsLockName(UUID entityId) {
        return NUMBER_JOURNALS + ":" + Objects.requireNonNull(entityId, "entityId");
    }
}
