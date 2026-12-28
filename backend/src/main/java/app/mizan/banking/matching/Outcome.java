package app.mizan.banking.matching;

import app.mizan.banking.MatchStrategyKind;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What one strategy found for one line: no solution, one (unique) or two and more (ambiguous).
 *
 * @param complete false when the candidate cap or the time budget cut the search: uniqueness is unproven
 * @param evidence strategy-level facts (candidate count, cap, elapsed time)
 */
public record Outcome(MatchStrategyKind strategy, List<Solution> solutions, boolean complete,
        Map<String, Object> evidence) {

    public Outcome {
        Objects.requireNonNull(strategy, "strategy");
        solutions = List.copyOf(solutions);
        evidence = evidence == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(evidence));
    }

    public static Outcome none(MatchStrategyKind strategy, boolean complete, Map<String, Object> evidence) {
        return new Outcome(strategy, List.of(), complete, evidence);
    }

    public boolean found() {
        return !solutions.isEmpty();
    }

    public boolean unique() {
        return solutions.size() == 1;
    }

    public boolean ambiguous() {
        return solutions.size() > 1;
    }
}
