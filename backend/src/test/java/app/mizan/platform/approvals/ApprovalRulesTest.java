package app.mizan.platform.approvals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Policy rules: amount levels and the auto-approval ceiling (PRODUCT 8.2). */
class ApprovalRulesTest {

    private final JsonMapper json = JsonMapper.builder().build();

    private ApprovalRules rules(String text) {
        return ApprovalRules.parse(json.readTree(text));
    }

    @Test
    void levelsAboveTheirPredecessorsMaximumAreRequired() {
        ApprovalRules writeOff = rules("""
                {"levels": [{"level": 1, "permission": "writeoffs:approve", "maxAmountMinor": 500000},
                            {"level": 2, "permission": "approvals:final"}]}
                """);

        assertThat(writeOff.requiredLevels(100L)).hasSize(1);
        assertThat(writeOff.requiredLevels(500_000L)).hasSize(1);
        assertThat(writeOff.requiredLevels(500_001L)).extracting(ApprovalRules.Level::permission)
                .containsExactly("writeoffs:approve", "approvals:final");
        assertThat(writeOff.requiredLevels(null)).hasSize(1);
        assertThat(writeOff.level(2)).hasValueSatisfying(level ->
                assertThat(level.permission()).isEqualTo("approvals:final"));
        assertThat(writeOff.level(3)).isEmpty();
    }

    @Test
    void theCeilingAutoApprovesUpToAndIncludingItsAmount() {
        ApprovalRules match = rules("""
                {"levels": [{"level": 1, "permission": "matches:approve"}], "autoApproveCeilingMinor": 50000000}
                """);

        assertThat(match.autoApproves(50_000_000L)).isTrue();
        assertThat(match.autoApproves(50_000_001L)).isFalse();
        assertThat(match.autoApproves(null)).isFalse();
        assertThat(rules("{\"levels\": [{\"level\": 1}]}").autoApproves(1L)).isFalse();
    }

    @Test
    void levelsMustBeNumberedFromOne() {
        assertThatThrownBy(() -> rules("{\"levels\": [{\"level\": 2, \"permission\": \"x:y\"}]}"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> rules("{\"levels\": []}")).isInstanceOf(IllegalArgumentException.class);
    }
}
