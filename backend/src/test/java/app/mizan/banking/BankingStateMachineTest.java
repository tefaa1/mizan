package app.mizan.banking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The Java side of the banking state machines and event payloads agrees with PRODUCT 4.2 / SPEC 5.6 (the database
 * guards of V60 are proven by {@code BankingContractIT}).
 */
class BankingStateMachineTest {

    @Test
    void bankLinesMoveOnlyAlongTheSpecTransitions() {
        assertThat(transitions(BankLineState.values())).containsExactlyInAnyOrder(
                "UNMATCHED->PROPOSED", "PROPOSED->MATCHED", "MATCHED->RECONCILED", "PROPOSED->UNMATCHED",
                "MATCHED->UNMATCHED", "UNMATCHED->CATEGORIZED");
        assertThat(BankLineState.PROPOSED.isHeldByMatchGroup()).isTrue();
        assertThat(BankLineState.CATEGORIZED.isHeldByMatchGroup()).isFalse();
    }

    @Test
    void matchGroupsMoveOnlyAlongTheSpecTransitions() {
        assertThat(transitions(MatchGroupState.values())).containsExactlyInAnyOrder(
                "PROPOSED->APPROVED", "APPROVED->REVERSED", "PROPOSED->REJECTED");
        assertThat(MatchGroupState.APPROVED.isLive()).isTrue();
        assertThat(MatchGroupState.REVERSED.isLive()).isFalse();
    }

    @Test
    void onlyEngineStrategiesBelongToTheRuleActor() {
        assertThat(MatchStrategyKind.SUBSET_SUM.isEngine()).isTrue();
        assertThat(MatchStrategyKind.MANUAL.isEngine()).isFalse();
        assertThat(MatchStrategyKind.AI_SUGGESTION.isEngine()).isFalse();
        assertThat(RuleDirection.IN.accepts(1)).isTrue();
        assertThat(RuleDirection.IN.accepts(-1)).isFalse();
        assertThat(RuleDirection.OUT.accepts(-1)).isTrue();
        assertThat(RuleDirection.ANY.accepts(0)).isFalse();
    }

    @Test
    void eventKeysAndPayloadsFollowSpec43() {
        UUID group = UUID.fromString("00000000-0000-0000-0000-00000000000a");
        assertThat(BankingEvents.bankLineMatchedKey(group)).isEqualTo("BankLineMatched:" + group);
        assertThat(BankingEvents.bankMatchReversedKey(group)).isEqualTo("BankMatchReversed:" + group);
        assertThat(BankingEvents.bankLineCategorizedKey(group)).isEqualTo("BankLineCategorized:" + group);
        assertThat(new AutoMatchJob(group, group).dedupeKey()).isEqualTo("banking.auto-match:" + group);

        BankLineMatched matched = new BankLineMatched(group, group, group, LocalDate.of(2026, 11, 16), 3_610_976, "EGP",
                List.of(new BankLineMatched.Allocation("REMIT:NILE:NE-20261104", "REMITTANCE_IN_TRANSIT", 1_010_069),
                        new BankLineMatched.Allocation("REMIT:NILE:NE-20261108", "REMITTANCE_IN_TRANSIT", 1_852_698),
                        new BankLineMatched.Allocation("REMIT:NILE:NE-20261111", "REMITTANCE_IN_TRANSIT", 748_209)),
                0, null);
        assertThat(matched.allocations()).hasSize(3);

        assertThatThrownBy(() -> new BankLineMatched(group, group, group, LocalDate.of(2026, 11, 16), 100_00, "EGP",
                List.of(new BankLineMatched.Allocation("REMIT:NILE:X", "REMITTANCE_IN_TRANSIT", 99_00)), 0, null))
                .as("lines = allocations + difference").isInstanceOf(IllegalArgumentException.class);
        assertThat(new BankLineMatched(group, group, group, LocalDate.of(2026, 11, 16), 99_00, "EGP",
                List.of(new BankLineMatched.Allocation("REMIT:NILE:X", "REMITTANCE_IN_TRANSIT", 100_00)), -1_00,
                "BANK_CHARGES").differenceAccountKey()).isEqualTo("BANK_CHARGES");
        assertThatThrownBy(() -> new BankLineCategorized(group, group, group, LocalDate.of(2026, 11, 12), -150_000_00,
                "EGP", BankLineCategory.OWN_TRANSFER, null))
                .as("an own transfer needs its reference").isInstanceOf(IllegalArgumentException.class);
    }

    private static <E extends Enum<E>> List<String> transitions(E[] states) {
        List<String> result = new ArrayList<>();
        for (E from : states) {
            for (E to : states) {
                boolean allowed = from instanceof BankLineState line
                        ? line.canMoveTo((BankLineState) to)
                        : ((MatchGroupState) from).canMoveTo((MatchGroupState) to);
                if (allowed) {
                    result.add(from.name() + "->" + to.name());
                }
            }
        }
        return result;
    }
}
