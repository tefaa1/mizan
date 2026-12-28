package app.mizan.banking.ai;

import app.mizan.ai.eval.Wilson;
import app.mizan.banking.BankLineAiSuggestion.State;
import app.mizan.banking.internal.SuggestionPort.Item;
import app.mizan.banking.internal.SuggestionPort.Line;
import app.mizan.banking.matching.CandidateItem;
import app.mizan.banking.matching.CandidatePool;
import app.mizan.banking.matching.LineView;
import app.mizan.banking.matching.MatchEngine;
import app.mizan.banking.matching.Tolerances;
import app.mizan.banking.matching.PartyTerms;
import app.mizan.banking.matching.TourWorld;
import app.mizan.platform.text.ArabicText;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.time.LocalDate;
import tools.jackson.databind.JsonNode;

/** Scoring of feature B (r3.md 6.2): coverage, precision and false suggestions on unsolvable items, with their bounds. */
final class MatchEval {

    private int solvable;
    private int unsolvable;
    private int correct;
    private int suggested;
    private int falseOnUnsolvable;

    static Set<String> truth(JsonNode item) {
        Set<String> keys = new HashSet<>();
        item.get("truth").get("settlesStatementKeys").forEach(k -> keys.add("REMIT:" + k.asString()));
        return keys;
    }

    /** @param chosen the open-item keys of the accepted suggestion; empty for none */
    boolean add(JsonNode item, Set<String> chosen) {
        Set<String> truth = truth(item);
        boolean right = !chosen.isEmpty() && chosen.equals(truth);
        solvable += truth.isEmpty() ? 0 : 1;
        unsolvable += truth.isEmpty() ? 1 : 0;
        suggested += chosen.isEmpty() ? 0 : 1;
        correct += right ? 1 : 0;
        falseOnUnsolvable += truth.isEmpty() && !chosen.isEmpty() ? 1 : 0;
        return right;
    }

    int correct() {
        return correct;
    }

    double coverageRate() {
        return solvable == 0 ? 0 : (double) correct / solvable;
    }

    double precisionRate() {
        return suggested == 0 ? 0 : (double) correct / suggested;
    }

    double precisionLower() {
        return suggested == 0 ? 0 : Wilson.of(correct, suggested).lower();
    }

    int falseOnUnsolvable() {
        return falseOnUnsolvable;
    }

    Map<String, Object> metrics() {
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("coverage", Wilson.of(correct, solvable).toJson());
        metrics.put("precision", suggested == 0 ? null : Wilson.of(correct, suggested).toJson());
        metrics.put("falseSuggestionsOnUnsolvable", Wilson.of(falseOnUnsolvable, unsolvable).toJson());
        return metrics;
    }

    static Set<String> valid(SuggestionValidators.Verdict verdict) {
        Set<String> keys = new HashSet<>();
        if (verdict.state() == State.VALID) {
            verdict.items().forEach(i -> keys.add(i.itemKey()));
        }
        return keys;
    }

    /** The deterministic pipeline: every R1 strategy, else the finder's best item when it alone balances. */
    static Set<String> pipeline(Leftovers batch, List<Item> universe) {
        Leftovers.Leftover l = batch.lines().getFirst();
        Line line = l.line();
        List<PartyTerms> terms = new ArrayList<>();
        Map<UUID, List<String>> names = new LinkedHashMap<>();
        for (Item i : universe) {
            if (names.putIfAbsent(i.partyId(), Leftovers.providerNames(i)) == null) {
                terms.add(new PartyTerms(i.partyId(), i.partyId(), 1, LocalDate.of(2026, 1, 1), null,
                        batch.tolerance(line, i), 0, 4, 2));
            }
        }
        Tolerances tolerances = Tolerances.of(terms);
        List<CandidateItem> items = universe.stream().map(i -> new CandidateItem(UUID.nameUUIDFromBytes(
                i.itemKey().getBytes(java.nio.charset.StandardCharsets.UTF_8)), i.accountKey(), "1210", i.itemKey(),
                i.partyId(), i.providerCode(), i.statementDate(), i.balanceMinor(), i.availableMinor(),
                TourWorld.calendar().addBusinessDays(i.statementDate(), -Tolerances.EARLY_BD),
                TourWorld.calendar().addBusinessDays(i.statementDate(), tolerances.windowDays(i.partyId(),
                        i.statementDate())))).toList();
        MatchEngine.Run run = new MatchEngine(MatchEngine.Settings.DEFAULT, System::nanoTime).run(
                List.of(new LineView(line.id(), null, 1, line.bookingDate(), line.valueDate(), line.amountMinor(),
                        line.currency(), line.narration(), ArabicText.normalizeForMatch(line.narration()), null, null)),
                CandidatePool.of(items, TourWorld.calendar(), tolerances, names), Set.of());
        Set<String> keys = new HashSet<>();
        for (MatchEngine.Decision d : run.decisions()) {
            if (!d.ambiguous()) {
                d.chosen().allocations().forEach(a -> keys.add(a.item().itemKey()));
                return keys;
            }
        }
        if (!l.ranked().isEmpty() && Math.abs(line.amountMinor() - l.ranked().getFirst().availableMinor())
                <= batch.tolerance(line, l.ranked().getFirst())) {
            keys.add(l.ranked().getFirst().itemKey());
        }
        return keys;
    }
}
