package app.mizan.intake;

import app.mizan.platform.audit.Actor;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Payload of {@code intake.transition-statement} (SPEC 4.2): a consumer (settlement, banking, disputes, ledger) asks
 * intake to move a published statement, e.g. PUBLISHED -> MATCHED, POSTED -> BANKED, or POSTED -> SUPERSEDED after it
 * applied a revision's difference. Enqueue it in the same transaction as the work that justifies it:
 * {@code jobQueue.enqueue(IntakeJobs.TRANSITION_STATEMENT, jsonMapper.valueToTree(transition))}.
 *
 * <p>The handler is order-tolerant (docs/spec/intake.md section 8.11). In {@code from} it moves the statement
 * (compare-and-set) and audits {@code statement.state_changed}. Already in {@code to} it does nothing (jobs may run
 * twice). In a state from which {@code from} can still be reached it fails, so the job is retried (an earlier
 * transition may still be queued) and ends DEAD if the move never becomes possible. In any other state (SUPERSEDED,
 * or moved past {@code from}) it does nothing and audits {@code statement.transition_ignored}.
 *
 * @param statementId the statement revision
 * @param from        the state the consumer saw
 * @param to          the requested state; must be one of {@code from.next()} and never PENDING, PUBLISHED or REJECTED
 * @param actorKind   who decided: {@code HUMAN}, {@code RULE}, {@code AI} or {@code SYSTEM} (audit actor kinds)
 * @param reason      one line for the audit trail, e.g. "152 of 152 lines matched" (at most 500 characters)
 */
public record TransitionStatement(
        UUID statementId,
        StatementState from,
        StatementState to,
        String actorKind,
        String reason) {

    private static final Set<String> ACTOR_KINDS = Set.of(Actor.HUMAN, Actor.RULE, Actor.AI, Actor.SYSTEM);

    public TransitionStatement {
        Objects.requireNonNull(statementId, "statementId");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!from.canBeMovedByConsumerTo(to)) {
            throw new IllegalArgumentException("A consumer cannot move a statement from " + from + " to " + to);
        }
        if (actorKind == null || !ACTOR_KINDS.contains(actorKind)) {
            throw new IllegalArgumentException("actorKind must be one of " + ACTOR_KINDS + ", was " + actorKind);
        }
        if (reason != null && reason.length() > 500) {
            throw new IllegalArgumentException("reason is longer than 500 characters");
        }
    }
}
