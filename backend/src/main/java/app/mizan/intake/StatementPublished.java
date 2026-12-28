package app.mizan.intake;

import java.util.Objects;
import java.util.UUID;

/**
 * Payload of the job intake enqueues when it publishes a statement (SPEC 4.2): {@code settlement.process-statement}
 * (REMITTANCE, WALLET), {@code banking.process-statement} (BANK), {@code disputes.process-response}
 * (COURIER_RESPONSE), {@code ledger.golive-file-published} (OPENING_TB, OPENING_ITEMS). The consumer reads the statement
 * and its lines from {@code intake.v_statement} and {@code intake.v_statement_line}.
 *
 * <p>For a revision ({@code revision > 1}) the consumer applies only the difference to
 * {@code supersedesStatementId} (compare lines by {@code line_key} and {@code line_hash}) and then moves the previous
 * revision to SUPERSEDED with {@link TransitionStatement}.
 *
 * @param statementId           the published statement revision
 * @param entityId              its legal entity
 * @param kind                  its kind (decides the job type)
 * @param counterpartyId        its counterparty party, null for go-live files without one
 * @param revision              1 for a first issue, n+1 for a re-issue
 * @param supersedesStatementId the previous revision, null for revision 1
 */
public record StatementPublished(
        UUID statementId,
        UUID entityId,
        StatementKind kind,
        UUID counterpartyId,
        int revision,
        UUID supersedesStatementId) {

    public StatementPublished {
        Objects.requireNonNull(statementId, "statementId");
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(kind, "kind");
        if (revision < 1) {
            throw new IllegalArgumentException("revision must be 1 or more, was " + revision);
        }
        if ((revision == 1) != (supersedesStatementId == null)) {
            throw new IllegalArgumentException("Revision 1 supersedes nothing; every later revision supersedes one");
        }
    }

    /** The job type of the consumer of {@link #kind()}. */
    public String consumerJobType() {
        return kind.publishJobType().orElseThrow(
                () -> new IllegalStateException("No consumer job for statement kind " + kind));
    }
}
