package app.mizan.banking;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Every match-group transition of the R1 tour (docs/spec/banking.md 4.2) replayed on {@link MatchGroupState}, and the
 * forbidden ones (PRODUCT 4: a reversed or rejected match never comes back; approval only from PROPOSED).
 */
class MatchGroupTourTransitionsTest {

    record Step(MatchGroupState from, MatchGroupState to, String why) {
    }

    static final List<Step> TOUR = List.of(
            new Step(MatchGroupState.PROPOSED, MatchGroupState.APPROVED, "engine group auto-approved"),
            new Step(MatchGroupState.PROPOSED, MatchGroupState.REJECTED, "ambiguous group resolved by the maker"),
            new Step(MatchGroupState.PROPOSED, MatchGroupState.APPROVED, "manual match approved by the checker"),
            new Step(MatchGroupState.APPROVED, MatchGroupState.REVERSED, "amount-and-date match reversed"),
            new Step(MatchGroupState.PROPOSED, MatchGroupState.REJECTED, "a checker rejects a proposal"));

    @Test
    void everyTourTransitionIsAllowed() {
        for (Step step : TOUR) {
            assertThat(step.from().canMoveTo(step.to())).as(step.why()).isTrue();
        }
    }

    @Test
    void finishedGroupsNeverMoveAgain() {
        for (MatchGroupState to : MatchGroupState.values()) {
            assertThat(MatchGroupState.REJECTED.canMoveTo(to)).isFalse();
            assertThat(MatchGroupState.REVERSED.canMoveTo(to)).isFalse();
        }
        assertThat(MatchGroupState.APPROVED.canMoveTo(MatchGroupState.REJECTED)).isFalse();
        assertThat(MatchGroupState.APPROVED.canMoveTo(MatchGroupState.PROPOSED)).isFalse();
        assertThat(MatchGroupState.PROPOSED.isLive()).isTrue();
        assertThat(MatchGroupState.APPROVED.isLive()).isTrue();
    }
}
