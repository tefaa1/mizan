package app.mizan.banking.matching;

import app.mizan.banking.MatchStrategyKind;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * The matching engine over one chunk of bank lines (docs/spec/banking.md 7): strategy-major passes, so each strategy
 * runs over the chunk's remaining lines before the next one and cheap certain matches consume items first; the first
 * strategy that finds a solution for a line decides its outcome. Unique solutions take their money off the pool at once;
 * ambiguous ones reserve nothing. Solutions whose signature was rejected or reversed before are dropped (the next
 * solution or strategy is tried). Deterministic: the same lines and pool give the same decisions.
 */
public final class MatchEngine {

    /** Stored as {@code match_group.rule_version} of engine proposals. */
    public static final String VERSION = "match-engine/1";

    /**
     * @param cap         subset-sum and fee-netted candidate cap per party (24-30, default 26)
     * @param lineBudget  time budget of one search (subset-sum, fee-netted) for one line
     * @param chunkBudget engine time per chunk; lines not reached are left for the next run
     */
    public record Settings(int cap, Duration lineBudget, Duration chunkBudget) {

        public static final Settings DEFAULT = new Settings(SubsetSum.DEFAULT_CAP, Duration.ofMillis(150),
                Duration.ofSeconds(10));

        public Settings {
            Objects.requireNonNull(lineBudget, "lineBudget");
            Objects.requireNonNull(chunkBudget, "chunkBudget");
            if (cap < 1 || cap > SubsetSearch.MAX_ITEMS) {
                throw new IllegalArgumentException("cap is 1-" + SubsetSearch.MAX_ITEMS);
            }
        }
    }

    /**
     * The outcome for one line (or the several lines of a split transfer).
     *
     * @param solutions the solutions found, the chosen one first (earliest opened_on, then keys)
     * @param complete  false when the cap or a budget cut the search
     */
    public record Decision(MatchStrategyKind strategy, List<Solution> solutions, boolean complete,
            Map<String, Object> evidence) {

        public Decision {
            solutions = List.copyOf(solutions);
            evidence = evidence == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(evidence));
            if (solutions.isEmpty()) {
                throw new IllegalArgumentException("A decision has a solution");
            }
        }

        public boolean ambiguous() {
            return solutions.size() > 1;
        }

        public Solution chosen() {
            return solutions.getFirst();
        }

        /** The other solutions of an ambiguous decision. */
        public List<Solution> alternatives() {
            return solutions.subList(1, solutions.size());
        }
    }

    /**
     * @param decisions   the decisions, in the order they were taken
     * @param attempted   lines every strategy has seen (decided or left unmatched)
     * @param unattempted lines the chunk budget did not reach (left for the next run)
     */
    public record Run(List<Decision> decisions, List<UUID> attempted, List<UUID> unattempted, long elapsedMillis) {
    }

    private final List<MatchStrategy> strategies;
    private final Settings settings;
    private final LongSupplier nanoClock;

    public MatchEngine(Settings settings, LongSupplier nanoClock) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
        this.strategies = List.of(new PaymentRunReference(), new ExactReference(), new NormalizedReference(),
                new AmountDate(),
                new SubsetSum(settings.cap()), new FeeNetted(settings.cap()));
    }

    public MatchEngine() {
        this(Settings.DEFAULT, System::nanoTime);
    }

    public List<MatchStrategy> strategies() {
        return strategies;
    }

    /**
     * Runs every strategy over the lines (value date, booking date, line no, id order expected) against the pool.
     *
     * @param blockedSignatures signatures of REJECTED and REVERSED groups of the entity
     */
    public Run run(List<LineView> lines, CandidatePool pool, Set<String> blockedSignatures) {
        long started = nanoClock.getAsLong();
        Budget chunk = Budget.of(settings.chunkBudget(), nanoClock);
        List<Decision> decisions = new ArrayList<>();
        Set<UUID> decided = new HashSet<>();
        boolean cut = false;
        outer:
        for (MatchStrategy strategy : strategies) {
            for (LineView line : lines) {
                if (decided.contains(line.id())) {
                    continue;
                }
                if (chunk.expired()) {
                    cut = true;
                    break outer;
                }
                List<LineView> peers = new ArrayList<>();
                for (LineView other : lines) {
                    if (!decided.contains(other.id()) && !other.id().equals(line.id())) {
                        peers.add(other);
                    }
                }
                pool.setPeers(peers);
                Outcome outcome = strategy.solve(line, pool, chunk.child(settings.lineBudget()));
                List<Solution> kept = new ArrayList<>();
                for (Solution solution : outcome.solutions()) {
                    boolean free = solution.lines().stream().noneMatch(l -> decided.contains(l.id()));
                    if (free && !blockedSignatures.contains(solution.signature())) {
                        kept.add(solution);
                    }
                }
                if (kept.isEmpty()) {
                    continue;
                }
                kept.sort(Solution.ORDER);
                Map<String, Object> evidence = new LinkedHashMap<>(outcome.evidence());
                evidence.put("strategy", strategy.kind().name());
                evidence.put("engine", VERSION);
                if (kept.size() < outcome.solutions().size()) {
                    evidence.put("droppedSolutions", outcome.solutions().size() - kept.size());
                }
                Decision decision = new Decision(strategy.kind(), kept, outcome.complete(), evidence);
                decisions.add(decision);
                if (decision.ambiguous()) {
                    decided.add(line.id());
                } else {
                    for (LineView member : decision.chosen().lines()) {
                        decided.add(member.id());
                    }
                    for (Solution.Allocation allocation : decision.chosen().allocations()) {
                        pool.consume(allocation.item(), allocation.amountMinor());
                    }
                }
            }
        }
        List<UUID> attempted = new ArrayList<>();
        List<UUID> unattempted = new ArrayList<>();
        for (LineView line : lines) {
            if (!cut || decided.contains(line.id())) {
                attempted.add(line.id());
            } else {
                unattempted.add(line.id());
            }
        }
        return new Run(decisions, attempted, unattempted, (nanoClock.getAsLong() - started) / 1_000_000);
    }
}
