package app.mizan.intake;

import java.util.EnumSet;
import java.util.Set;

/**
 * State of a statement revision ({@code v_statement.state}, SPEC 5.4, docs/spec/intake.md section 4.2):
 * {@code PUBLISHED -> MATCHED -> POSTED -> BANKED -> CLOSED}, the side state {@code DOES_NOT_FOOT}, and
 * {@code SUPERSEDED} once a later revision has been applied. {@code PENDING} and {@code REJECTED} are intake's own
 * states before publication; {@code v_statement} never shows them.
 *
 * <p>Intake moves PENDING to PUBLISHED or REJECTED itself. Every move after PUBLISHED comes from the consumer of the
 * statement's kind through the {@code intake.transition-statement} job ({@link TransitionStatement}).
 */
public enum StatementState {

    /** Verified, waiting for a spot check or a STATEMENT_REVISION approval before publication (intake only). */
    PENDING,
    /** Published; the consumer's job is queued. */
    PUBLISHED,
    /** The consumer matched its lines (partially is allowed). */
    MATCHED,
    /** The consumer posted it (journal or opening entry). */
    POSTED,
    /** The bank credit for its net is matched. */
    BANKED,
    /** Nothing left to do. */
    CLOSED,
    /** Settlement found that the declared totals disagree with the verified lines; a finance manager decides. */
    DOES_NOT_FOOT,
    /** A later revision of the same business key has been applied by the consumer. */
    SUPERSEDED,
    /** Never published (spot check or revision approval refused). */
    REJECTED;

    /** The states this one may move to. */
    public Set<StatementState> next() {
        return switch (this) {
            case PENDING -> EnumSet.of(PUBLISHED, REJECTED);
            case PUBLISHED -> EnumSet.of(MATCHED, POSTED, DOES_NOT_FOOT, SUPERSEDED);
            case MATCHED -> EnumSet.of(POSTED, DOES_NOT_FOOT, CLOSED, SUPERSEDED);
            case POSTED -> EnumSet.of(BANKED, CLOSED, SUPERSEDED);
            // BANKED -> POSTED: banking reverses the bank match (BankMatchReversed); the only backward move
            case BANKED -> EnumSet.of(POSTED, CLOSED, SUPERSEDED);
            case DOES_NOT_FOOT -> EnumSet.of(MATCHED, POSTED, SUPERSEDED);
            case CLOSED -> EnumSet.of(SUPERSEDED);
            case SUPERSEDED, REJECTED -> EnumSet.noneOf(StatementState.class);
        };
    }

    public boolean canMoveTo(StatementState target) {
        return next().contains(target);
    }

    /** Whether a consumer may request the move to {@code target} through {@code intake.transition-statement}. */
    public boolean canBeMovedByConsumerTo(StatementState target) {
        return isPublished() && canMoveTo(target);
    }

    /** Visible in {@code v_statement}: everything except PENDING and REJECTED. */
    public boolean isPublished() {
        return this != PENDING && this != REJECTED;
    }

    public boolean isFinal() {
        return this == SUPERSEDED || this == REJECTED;
    }

    /**
     * The states that follow this one in the forward order of the lifecycle: {@link #next()} transitively, without the
     * one backward move BANKED -> POSTED (a bank reversal). The transition job uses it to tell a request that is still
     * ahead of the statement (retry) from one the statement has moved past (ignore).
     */
    public Set<StatementState> forwardReachable() {
        Set<StatementState> reached = EnumSet.noneOf(StatementState.class);
        java.util.ArrayDeque<StatementState> todo = new java.util.ArrayDeque<>();
        todo.add(this);
        while (!todo.isEmpty()) {
            StatementState state = todo.poll();
            for (StatementState following : state.next()) {
                if (state == BANKED && following == POSTED) {
                    continue;
                }
                if (reached.add(following)) {
                    todo.add(following);
                }
            }
        }
        return reached;
    }

    /** Publishing a new revision of a statement in this state needs a STATEMENT_REVISION approval (PRODUCT 4.1). */
    public boolean revisionNeedsApproval() {
        return this == BANKED || this == CLOSED;
    }
}
