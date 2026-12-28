package app.mizan.disputes;

/**
 * The job types disputes handles (SPEC 4.2). Payload records: {@link RaiseExceptions}, intake's
 * {@code StatementPublished} for {@link #PROCESS_RESPONSE} (owned by intake, the producer of that job), and
 * {@link Detect}.
 */
public final class DisputesJobs {

    /** Raise exceptions, idempotent per evidence key. Enqueued by settlement and banking. Payload {@link RaiseExceptions}. */
    public static final String RAISE_EXCEPTIONS = "disputes.raise-exceptions";

    /**
     * Apply a published courier response file (statement kind COURIER_RESPONSE) to the open claims of its provider.
     * Enqueued by intake on publish. Payload {@code intake.StatementPublished(statementId, entityId, kind,
     * counterpartyId, revision, supersedesStatementId)}.
     */
    public static final String PROCESS_RESPONSE = "disputes.process-response";

    /**
     * Run the detectors (delivered not remitted, lost parcel, expiry with a write-off proposal, claim escalation) as of
     * a business date. Enqueued by disputes itself after raising exceptions and from its clock-advance listener, with
     * {@code enqueueOnce} per tenant and date. Payload {@link Detect}.
     */
    public static final String DETECT = "disputes.detect";

    private DisputesJobs() {
    }
}
