package app.mizan.platform.approvals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** R2a policy rules: LINE_MANAGER and VERIFY levels, step-up, categories and reminders. */
class ApprovalRulesR2Test {

    private final JsonMapper json = JsonMapper.builder().build();

    private ApprovalRules rules(String text) {
        return ApprovalRules.parse(json.readTree(text));
    }

    @Test
    void aLineManagerLevelAlwaysPrecedesTheAmountLevels() {
        ApprovalRules claim = rules("""
                {"levels": [{"level": 1, "kind": "LINE_MANAGER", "fallbackPermission": "spend:approve", "maxAmountMinor": 0},
                            {"level": 2, "permission": "spend:approve", "maxAmountMinor": 2500000},
                            {"level": 3, "permission": "approvals:final"}],
                 "reminders": {"remindAfterBusinessDays": 2, "escalateAfterBusinessDays": 4,
                               "escalateToPermission": "approvals:final"}}
                """);

        assertThat(claim.requiredLevels(100L)).extracting(ApprovalRules.Level::level).containsExactly(1, 2);
        assertThat(claim.requiredLevels(3_000_000L)).extracting(ApprovalRules.Level::level).containsExactly(1, 2, 3);
        assertThat(claim.requiredLevels(100L).getFirst().lineManager()).isTrue();
        assertThat(claim.reminders().escalateAfterBusinessDays()).isEqualTo(4);
    }

    @Test
    void verifyLevelsCarryEvidenceAndStepUp() {
        ApprovalRules bank = rules("""
                {"levels": [{"level": 1, "kind": "VERIFY", "permission": "bankaccounts:verify",
                             "evidence": ["callBackNumber", "calledAt"]},
                            {"level": 2, "permission": "bankaccounts:approve", "stepUp": true}]}
                """);

        assertThat(bank.requiredLevels(null)).hasSize(2);
        assertThat(bank.level(1)).hasValueSatisfying(level -> {
            assertThat(level.verify()).isTrue();
            assertThat(level.evidence()).containsExactly("callBackNumber", "calledAt");
        });
        assertThat(bank.level(2)).hasValueSatisfying(level -> assertThat(level.stepUp()).isTrue());
    }

    @Test
    void categoriesOverrideTheLevels() {
        ApprovalRules bill = rules("""
                {"levels": [{"level": 1, "permission": "bills:approve", "maxAmountMinor": 10000000},
                            {"level": 2, "permission": "approvals:final"}],
                 "categories": {"PROFESSIONAL_SERVICES": [{"level": 1, "permission": "bills:approve", "maxAmountMinor": 2500000},
                                                          {"level": 2, "permission": "approvals:final"}]}}
                """);

        assertThat(bill.requiredLevels(3_000_000L)).hasSize(1);
        assertThat(bill.forCategory("PROFESSIONAL_SERVICES").requiredLevels(3_000_000L)).hasSize(2);
        assertThat(bill.forCategory("OTHER").requiredLevels(3_000_000L)).hasSize(1);
    }

    @Test
    void aLineManagerLevelCannotBeTheLast() {
        assertThatThrownBy(() -> rules("""
                {"levels": [{"level": 1, "kind": "LINE_MANAGER", "fallbackPermission": "spend:approve"}]}
                """)).isInstanceOf(IllegalArgumentException.class);
    }
}
