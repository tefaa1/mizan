package app.mizan.banking;

import java.util.Map;
import java.util.Set;

/**
 * Life cycle of a match group ({@code banking.match_group.state}, PRODUCT 4.2): PROPOSED -> APPROVED -> REVERSED,
 * PROPOSED -> REJECTED (with a reason). Enforced by {@code banking.match_group_guard}.
 */
public enum MatchGroupState {
    PROPOSED,
    APPROVED,
    REJECTED,
    REVERSED;

    private static final Map<MatchGroupState, Set<MatchGroupState>> NEXT = Map.of(
            PROPOSED, Set.of(APPROVED, REJECTED),
            APPROVED, Set.of(REVERSED),
            REJECTED, Set.of(),
            REVERSED, Set.of());

    /** True when the group may move from this state to {@code next}. */
    public boolean canMoveTo(MatchGroupState next) {
        return NEXT.get(this).contains(next);
    }

    /** PROPOSED and APPROVED groups hold their bank lines and reserve their allocations. */
    public boolean isLive() {
        return this == PROPOSED || this == APPROVED;
    }
}
