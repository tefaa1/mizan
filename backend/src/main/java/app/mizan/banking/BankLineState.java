package app.mizan.banking;

import java.util.Map;
import java.util.Set;

/**
 * Working state of a bank line ({@code banking.bank_line.state}, PRODUCT 4.2). The transitions below are the only ones
 * the database accepts ({@code banking.bank_line_guard}):
 *
 * <ul>
 *   <li>UNMATCHED -> PROPOSED: a match group proposes the line (engine or maker).</li>
 *   <li>PROPOSED -> MATCHED: the group is approved (by a checker, or auto-approved under the ceiling).</li>
 *   <li>PROPOSED -> UNMATCHED: the group is rejected (by a checker, a maker resolving an ambiguity, or the system
 *       because its allocations went stale).</li>
 *   <li>MATCHED -> UNMATCHED: the group is reversed.</li>
 *   <li>MATCHED -> RECONCILED: the period of its value date closes (R2b).</li>
 *   <li>UNMATCHED -> CATEGORIZED: a bank rule (or manual coding, R2) categorizes the line; final.</li>
 * </ul>
 */
public enum BankLineState {
    UNMATCHED,
    PROPOSED,
    MATCHED,
    RECONCILED,
    CATEGORIZED;

    private static final Map<BankLineState, Set<BankLineState>> NEXT = Map.of(
            UNMATCHED, Set.of(PROPOSED, CATEGORIZED),
            PROPOSED, Set.of(MATCHED, UNMATCHED),
            MATCHED, Set.of(RECONCILED, UNMATCHED),
            RECONCILED, Set.of(),
            CATEGORIZED, Set.of());

    /** True when the line may move from this state to {@code next}. */
    public boolean canMoveTo(BankLineState next) {
        return NEXT.get(this).contains(next);
    }

    /** True for the states that a live match group holds (the line points at it). */
    public boolean isHeldByMatchGroup() {
        return this == PROPOSED || this == MATCHED || this == RECONCILED;
    }
}
