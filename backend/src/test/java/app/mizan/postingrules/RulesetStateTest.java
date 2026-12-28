package app.mizan.postingrules;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The ruleset lifecycle (docs/spec/ledger.md 6.5): R2b's editor path and the dead ends. */
class RulesetStateTest {

    @Test
    void aCustomVersionGoesFromDraftToSuperseded() {
        List<RulesetState> path = List.of(RulesetState.DRAFT, RulesetState.SIMULATED, RulesetState.PROPOSED,
                RulesetState.ACTIVE, RulesetState.SUPERSEDED);
        for (int i = 1; i < path.size(); i++) {
            assertThat(path.get(i - 1).canMoveTo(path.get(i))).as(path.get(i - 1) + " -> " + path.get(i)).isTrue();
        }
    }

    @Test
    void onlyDraftsChangeAndOnlyTheOwnerActivates() {
        assertThat(RulesetState.SIMULATED.canMoveTo(RulesetState.DRAFT)).isTrue();
        assertThat(RulesetState.PROPOSED.canMoveTo(RulesetState.REJECTED)).isTrue();
        assertThat(RulesetState.DRAFT.canMoveTo(RulesetState.ACTIVE)).isFalse();
        assertThat(RulesetState.SIMULATED.canMoveTo(RulesetState.ACTIVE)).isFalse();
        assertThat(RulesetState.ACTIVE.canMoveTo(RulesetState.DRAFT)).isFalse();
        assertThat(RulesetState.REJECTED.next()).isEmpty();
        assertThat(RulesetState.SUPERSEDED.next()).isEmpty();
        assertThat(RulesetState.DRAFT.isEditable()).isTrue();
        assertThat(RulesetState.ACTIVE.isEditable()).isFalse();
        assertThat(RulesetState.SUPERSEDED.isEffective()).isTrue();
        assertThat(SystemRulesets.resource(SystemRulesets.EG_SYSTEM)).isEqualTo("postingrules/eg-system.json");
    }
}
