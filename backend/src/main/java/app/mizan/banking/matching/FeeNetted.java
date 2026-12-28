package app.mizan.banking.matching;

import app.mizan.banking.MatchStrategyKind;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Strategy 5, many-to-many inside one party: (a) a payout netted with payables or refunds, a signed meet-in-the-middle
 * over items of both signs (each allocation keeps its item's sign, at least one of each sign); (b) a split transfer,
 * subsets of the chunk's remaining lines of the same party hint (at most 12 lines) whose sum equals one item within
 * tolerance, giving one group with several bank lines. Same ambiguity rule as subset-sum.
 */
public final class FeeNetted implements MatchStrategy {

    /** The most bank lines one split-transfer search combines (the line itself included). */
    public static final int MAX_SPLIT_LINES = 12;

    private final int cap;

    public FeeNetted() {
        this(SubsetSum.DEFAULT_CAP);
    }

    public FeeNetted(int cap) {
        if (cap < 1 || cap > SubsetSearch.MAX_ITEMS) {
            throw new IllegalArgumentException("The cap is 1-" + SubsetSearch.MAX_ITEMS + ", was " + cap);
        }
        this.cap = cap;
    }

    @Override
    public MatchStrategyKind kind() {
        return MatchStrategyKind.FEE_NETTED;
    }

    @Override
    public Outcome solve(LineView line, CandidatePool pool, Budget budget) {
        long started = System.nanoTime();
        List<Solution> solutions = new ArrayList<>();
        boolean complete = netted(line, pool, budget, solutions);
        int splitLines = 0;
        if (solutions.size() < 2 && complete) {
            int[] counted = new int[1];
            complete = split(line, pool, budget, solutions, counted);
            splitLines = counted[0];
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("cap", cap);
        evidence.put("splitLines", splitLines);
        evidence.put("elapsedMs", (System.nanoTime() - started) / 1_000_000);
        return new Outcome(kind(), solutions, complete, evidence);
    }

    /** (a): signed subsets of one party's items that net to the bank amount. Returns false when the search was cut. */
    private boolean netted(LineView line, CandidatePool pool, Budget budget, List<Solution> solutions) {
        long amount = line.amountMinor();
        boolean complete = true;
        for (Map.Entry<UUID, List<CandidateItem>> party : SubsetSum.byParty(pool.amountItems()).entrySet()) {
            UUID partyId = party.getKey();
            List<CandidateItem> candidates = new ArrayList<>();
            boolean opposite = false;
            for (CandidateItem item : party.getValue()) {
                long available = pool.available(item);
                if (available != 0 && item.inWindow(line.valueDate())) {
                    candidates.add(item);
                    opposite |= Long.signum(available) != line.sign();
                }
            }
            if (!opposite || candidates.size() < 2) {
                continue;
            }
            if (candidates.size() > cap) {
                candidates = SubsetSum.nearestInDate(candidates, line, cap);
                complete = false;
            }
            long tolerance = pool.tolerances().tolerance(partyId, line.valueDate(), amount);
            long[] values = new long[candidates.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = pool.available(candidates.get(i));
            }
            SubsetSearch.Result result = SubsetSearch.search(values, amount, tolerance, 2 - solutions.size(), budget,
                    subset -> mixedSigns(values, subset));
            if (!result.complete()) {
                complete = false;
            }
            for (int[] subset : result.solutions()) {
                List<Solution.Allocation> allocations = new ArrayList<>();
                for (int index : subset) {
                    allocations.add(new Solution.Allocation(candidates.get(index), values[index]));
                }
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("kind", "NETTED");
                evidence.put("toleranceSource", pool.tolerances().source(partyId, line.valueDate()));
                solutions.add(new Solution(List.of(line), allocations, tolerance, null, evidence));
            }
            if (solutions.size() >= 2 || !result.complete()) {
                break;
            }
        }
        return complete;
    }

    private static boolean mixedSigns(long[] values, int[] subset) {
        boolean positive = false;
        boolean negative = false;
        for (int index : subset) {
            positive |= values[index] > 0;
            negative |= values[index] < 0;
        }
        return positive && negative;
    }

    /** (b): the line and other lines of its party hint that together clear one item. False when the budget cut it. */
    private boolean split(LineView line, CandidatePool pool, Budget budget, List<Solution> solutions,
            int[] counted) {
        UUID hint = pool.partyHint(line);
        if (hint == null) {
            return true;
        }
        List<LineView> peers = new ArrayList<>();
        for (LineView peer : pool.peers()) {
            if (!peer.id().equals(line.id()) && peer.sign() == line.sign() && hint.equals(pool.partyHint(peer))) {
                peers.add(peer);
            }
        }
        if (peers.isEmpty()) {
            return true;
        }
        peers.sort(Comparator.comparingLong((LineView p) -> Math.abs(ChronoUnit.DAYS.between(p.valueDate(),
                        line.valueDate())))
                .thenComparing(LineView::valueDate).thenComparingInt(LineView::lineNo)
                .thenComparing(LineView::id));
        if (peers.size() > MAX_SPLIT_LINES - 1) {
            peers = new ArrayList<>(peers.subList(0, MAX_SPLIT_LINES - 1));
        }
        counted[0] = peers.size() + 1;
        List<CandidateItem> items = new ArrayList<>();
        for (CandidateItem item : pool.amountItems()) {
            if (hint.equals(item.partyId()) && Singles.sameSign(line, pool.available(item))) {
                items.add(item);
            }
        }
        if (items.isEmpty()) {
            return true;
        }
        int subsets = 1 << peers.size();
        for (int mask = 1; mask < subsets; mask++) {
            if ((mask & 255) == 0 && budget.expired()) {
                return false;
            }
            List<LineView> lines = new ArrayList<>();
            lines.add(line);
            long sum = line.amountMinor();
            LocalDate latest = line.valueDate();
            for (int m = mask; m != 0; m &= m - 1) {
                LineView peer = peers.get(Integer.numberOfTrailingZeros(m));
                lines.add(peer);
                sum += peer.amountMinor();
                latest = peer.valueDate().isAfter(latest) ? peer.valueDate() : latest;
            }
            for (CandidateItem item : items) {
                long available = pool.available(item);
                long tolerance = pool.tolerances().tolerance(hint, latest, sum);
                if (Math.abs(sum - available) > tolerance || !lines.stream().allMatch(l -> item.inWindow(l.valueDate()))) {
                    continue;
                }
                lines.sort(Comparator.comparing(LineView::valueDate).thenComparingInt(LineView::lineNo));
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("kind", "SPLIT_TRANSFER");
                evidence.put("lineCount", lines.size());
                evidence.put("toleranceSource", pool.tolerances().source(hint, latest));
                solutions.add(new Solution(lines, List.of(new Solution.Allocation(item, available)), tolerance, null,
                        evidence));
                if (solutions.size() >= 2) {
                    return true;
                }
            }
        }
        return true;
    }
}
