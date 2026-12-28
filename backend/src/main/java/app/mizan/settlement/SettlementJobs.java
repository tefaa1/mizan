package app.mizan.settlement;

/**
 * Job types of the settlement module (SPEC 4.2).
 *
 * <p>Settlement also enqueues jobs it does not own: {@code intake.transition-statement} with intake's
 * {@code TransitionStatement(statementId, from, to, actorKind, reason)} and {@code disputes.raise-exceptions} with
 * disputes' {@code RaiseExceptions(List<ExceptionDraft>)}; those types and payloads belong to their handlers' modules.
 */
public final class SettlementJobs {

    /**
     * Settles a published REMITTANCE or WALLET statement: match, fee audit, COD check, exceptions, posting and the
     * statement's move to MATCHED and POSTED (or DOES_NOT_FOOT). Enqueued by intake on publish; handled here.
     * Payload: intake's {@code StatementPublished(statementId, entityId, kind, counterpartyId, revision,
     * supersedesStatementId)}. Idempotent per statement: a second run finds the statement's lines and does nothing.
     */
    public static final String PROCESS_STATEMENT = "settlement.process-statement";

    private SettlementJobs() {
    }
}
