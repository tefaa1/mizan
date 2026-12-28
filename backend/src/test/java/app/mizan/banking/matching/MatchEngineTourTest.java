package app.mizan.banking.matching;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.banking.MatchStrategyKind;
import app.mizan.seed.generator.GeneratedWorld;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The engine over the generator's PCB November statement (docs/spec/generator.md 7.4), the rule lines left out as the
 * categorizer takes them first: lines 1 and 6 by exact reference, 5 by a unique subset of three Nile remittances, 8 by
 * amount and date, 7 ambiguous with two solutions, 9 left over.
 */
class MatchEngineTourTest {

    static final Set<Integer> RULE_LINES = Set.of(2, 3, 4, 10);

    @Test
    void thePcbStatementMatchesAsTheGeneratorPlanned() {
        GeneratedWorld.BankStatement pcb = TourWorld.bank("PCB-EGP");
        List<LineView> lines = TourWorld.lines(pcb, false).stream()
                .filter(l -> !RULE_LINES.contains(l.lineNo())).toList();
        MatchEngine.Run run = new MatchEngine().run(lines, TourWorld.pool(), Set.of());

        Map<Integer, MatchEngine.Decision> byLine = new HashMap<>();
        for (MatchEngine.Decision d : run.decisions()) {
            for (LineView l : d.chosen().lines()) {
                byLine.put(l.lineNo(), d);
            }
        }
        System.out.println("decisions: " + byLine.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()
                .strategy() + (e.getValue().ambiguous() ? "(ambiguous)" : "") + e.getValue().chosen().allocations()
                .stream().map(a -> a.item().itemKey()).toList()).collect(Collectors.joining(", ")));

        assertThat(byLine.get(1).strategy()).isIn(MatchStrategyKind.EXACT_REFERENCE,
                MatchStrategyKind.NORMALIZED_REFERENCE);
        assertThat(keys(byLine.get(1))).containsExactly("REMIT:SWIFT:SWF-2026-09");
        assertThat(byLine.get(6).strategy()).isIn(MatchStrategyKind.EXACT_REFERENCE,
                MatchStrategyKind.NORMALIZED_REFERENCE);
        assertThat(keys(byLine.get(6))).containsExactly("REMIT:SWIFT:SWF-2026-10");

        assertThat(byLine.get(5).strategy()).isEqualTo(MatchStrategyKind.SUBSET_SUM);
        assertThat(byLine.get(5).ambiguous()).isFalse();
        assertThat(keys(byLine.get(5))).containsExactlyInAnyOrder("REMIT:NILE:NE-20261104", "REMIT:NILE:NE-20261108",
                "REMIT:NILE:NE-20261111");

        assertThat(byLine.get(8).strategy()).isEqualTo(MatchStrategyKind.AMOUNT_DATE);
        assertThat(keys(byLine.get(8))).containsExactly("REMIT:NILE:NE-20261122");

        assertThat(byLine.get(7).ambiguous()).isTrue();
        assertThat(byLine.get(7).solutions()).hasSize(2);

        assertThat(byLine).doesNotContainKey(9);
        for (int line : List.of(1, 5, 6, 8)) {
            MatchEngine.Decision d = byLine.get(line);
            assertThat(d.complete()).as("line %d complete", line).isTrue();
            assertThat(d.chosen().withinTolerance()).as("line %d within tolerance", line).isTrue();
            assertThat(d.chosen().flags()).as("line %d flags", line).isEmpty();
        }
    }

    @Test
    void theRunIsDeterministic() {
        List<LineView> lines = TourWorld.lines(TourWorld.bank("PCB-EGP"), false).stream()
                .filter(l -> !RULE_LINES.contains(l.lineNo())).toList();
        List<String> first = signatures(new MatchEngine().run(lines, TourWorld.pool(), Set.of()));
        List<String> second = signatures(new MatchEngine().run(lines, TourWorld.pool(), Set.of()));
        assertThat(second).isEqualTo(first);
    }

    @Test
    void aBlockedSignatureIsNeverProposedAgain() {
        List<LineView> lines = TourWorld.lines(TourWorld.bank("PCB-EGP"), false).stream()
                .filter(l -> l.lineNo() == 8).toList();
        MatchEngine.Run first = new MatchEngine().run(lines, TourWorld.pool(), Set.of());
        assertThat(first.decisions()).hasSize(1);
        String signature = first.decisions().getFirst().chosen().signature();
        MatchEngine.Run again = new MatchEngine().run(lines, TourWorld.pool(), Set.of(signature));
        assertThat(again.decisions().stream().map(d -> d.chosen().signature())).doesNotContain(signature);
    }

    static List<String> keys(MatchEngine.Decision d) {
        return d.chosen().allocations().stream().map(a -> a.item().itemKey()).toList();
    }

    static List<String> signatures(MatchEngine.Run run) {
        return run.decisions().stream().map(d -> d.strategy() + ":" + d.chosen().signature()).toList();
    }
}
