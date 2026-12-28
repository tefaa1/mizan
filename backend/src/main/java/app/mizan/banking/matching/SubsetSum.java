package app.mizan.banking.matching;

import app.mizan.banking.MatchStrategyKind;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Strategy 4: several items of one party whose available amounts add up to the bank amount within the party's
 * tolerance. Per party, the items inside the window with the line's sign and {@code |available| <= |amount| + tol}; more
 * than the cap keeps the cap items nearest in date and marks the search incomplete. Solutions of all parties count
 * together: one in total is unique, two are ambiguous (the search stops at the second).
 */
public final class SubsetSum implements MatchStrategy {

    public static final int DEFAULT_CAP = 26;
    public static final int MIN_CAP = 24;
    public static final int MAX_CAP = SubsetSearch.MAX_ITEMS;

    private final int cap;

    public SubsetSum() {
        this(DEFAULT_CAP);
    }

    /** @param cap the most items one party contributes to a search (configured 24-30; tests use smaller caps) */
    public SubsetSum(int cap) {
        if (cap < 1 || cap > MAX_CAP) {
            throw new IllegalArgumentException("The subset-sum cap is 1-" + MAX_CAP + ", was " + cap);
        }
        this.cap = cap;
    }

    public int cap() {
        return cap;
    }

    @Override
    public MatchStrategyKind kind() {
        return MatchStrategyKind.SUBSET_SUM;
    }

    @Override
    public Outcome solve(LineView line, CandidatePool pool, Budget budget) {
        long started = System.nanoTime();
        long amount = line.amountMinor();
        List<Solution> solutions = new ArrayList<>();
        boolean complete = true;
        List<Map<String, Object>> parties = new ArrayList<>();
        for (Map.Entry<UUID, List<CandidateItem>> party : byParty(pool.amountItems()).entrySet()) {
            UUID partyId = party.getKey();
            long tolerance = pool.tolerances().tolerance(partyId, line.valueDate(), amount);
            List<CandidateItem> candidates = new ArrayList<>();
            for (CandidateItem item : party.getValue()) {
                long available = pool.available(item);
                if (Singles.sameSign(line, available) && item.inWindow(line.valueDate())
                        && Math.abs(available) <= Math.abs(amount) + tolerance) {
                    candidates.add(item);
                }
            }
            if (candidates.isEmpty()) {
                continue;
            }
            int found = candidates.size();
            boolean truncated = found > cap;
            if (truncated) {
                candidates = nearestInDate(candidates, line, cap);
                complete = false;
            }
            long[] values = new long[candidates.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = pool.available(candidates.get(i));
            }
            SubsetSearch.Result result = SubsetSearch.search(values, amount, tolerance, 2 - solutions.size(), budget);
            if (!result.complete()) {
                complete = false;
            }
            for (int[] subset : result.solutions()) {
                List<Solution.Allocation> allocations = new ArrayList<>();
                Map<String, Object> distances = new LinkedHashMap<>();
                for (int index : subset) {
                    CandidateItem item = candidates.get(index);
                    allocations.add(new Solution.Allocation(item, values[index]));
                    distances.put(item.itemKey(), pool.businessDays(item.openedOn(), line.valueDate()));
                }
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("dateDistancesBd", distances);
                evidence.put("toleranceSource", pool.tolerances().source(partyId, line.valueDate()));
                solutions.add(new Solution(List.of(line), allocations, tolerance, null, evidence));
            }
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("partyId", String.valueOf(partyId));
            facts.put("candidates", found);
            facts.put("searched", candidates.size());
            facts.put("truncated", truncated);
            facts.put("steps", result.steps());
            parties.add(facts);
            if (solutions.size() >= 2 || !result.complete()) {
                break;
            }
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("cap", cap);
        evidence.put("parties", parties);
        evidence.put("elapsedMs", (System.nanoTime() - started) / 1_000_000);
        return new Outcome(kind(), solutions, complete, evidence);
    }

    /** Items by party (null party last), each list in pool order. */
    static Map<UUID, List<CandidateItem>> byParty(List<CandidateItem> items) {
        Map<UUID, List<CandidateItem>> byParty = new LinkedHashMap<>();
        List<CandidateItem> noParty = new ArrayList<>();
        List<CandidateItem> sorted = new ArrayList<>(items);
        sorted.sort(Comparator.comparing((CandidateItem i) -> Objects.toString(i.partyCode(), "~"))
                .thenComparing(i -> Objects.toString(i.partyId(), "")));
        for (CandidateItem item : sorted) {
            if (item.partyId() == null) {
                noParty.add(item);
            } else {
                byParty.computeIfAbsent(item.partyId(), k -> new ArrayList<>()).add(item);
            }
        }
        if (!noParty.isEmpty()) {
            byParty.put(null, noParty);
        }
        byParty.values().forEach(list -> list.sort(Comparator.comparing(CandidateItem::openedOn)
                .thenComparing(CandidateItem::itemKey)));
        return byParty;
    }

    /** The {@code cap} items nearest in date to the line (then by opened_on and key), back in pool order. */
    static List<CandidateItem> nearestInDate(List<CandidateItem> items, LineView line, int cap) {
        List<CandidateItem> byDistance = new ArrayList<>(items);
        byDistance.sort(Comparator.comparingLong((CandidateItem i) ->
                        Math.abs(ChronoUnit.DAYS.between(i.openedOn(), line.valueDate())))
                .thenComparing(CandidateItem::openedOn).thenComparing(CandidateItem::itemKey));
        List<CandidateItem> kept = new ArrayList<>(byDistance.subList(0, cap));
        kept.sort(Comparator.comparing(CandidateItem::openedOn).thenComparing(CandidateItem::itemKey));
        return kept;
    }
}
