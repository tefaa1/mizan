package app.mizan.banking;

/**
 * Job types banking handles (SPEC 4.2). Payloads: {@link #PROCESS_STATEMENT} takes intake's
 * {@code intake.StatementPublished(statementId, entityId, kind, counterpartyId, revision, supersedesStatementId)},
 * {@link #AUTO_MATCH} takes {@link AutoMatchJob}.
 *
 * <p>Banking itself enqueues {@code intake.transition-statement} ({@code intake.TransitionStatement}) and
 * {@code disputes.raise-exceptions} ({@code disputes.RaiseExceptions}); those payload records belong to intake and
 * disputes.
 */
public final class BankingJobs {

    /** Enqueued by intake when a statement of kind BANK is published: copy its lines, categorize, then auto-match. */
    public static final String PROCESS_STATEMENT = "banking.process-statement";

    /**
     * Enqueued by banking (after a statement, after a rule activation, from its clock listener) with
     * {@code enqueueOnce(AUTO_MATCH, AutoMatchJob.dedupeKey(), job)}: runs the matching engine over the account's
     * UNMATCHED lines in chunks, re-enqueuing itself while lines remain.
     */
    public static final String AUTO_MATCH = "banking.auto-match";

    /** Enqueued by {@code POST /api/bank-lines/suggest-matches} (R3): one suggestion batch; no handler when AI is off. */
    public static final String SUGGEST_MATCHES = "banking.suggest-matches";

    private BankingJobs() {
    }
}
