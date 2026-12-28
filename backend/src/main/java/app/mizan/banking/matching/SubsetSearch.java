package app.mizan.banking.matching;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

/**
 * Bounded meet-in-the-middle subset search (docs/spec/banking.md 7.3 strategy 4): the values are split into halves A
 * and B (at most 15 each, so at most 32,768 sums per half), the sums of B are sorted, and for each subset of A a binary
 * search finds the subsets of B whose sum lands in {@code [target - tolerance - a, target + tolerance - a]}. The search
 * stops at {@code maxSolutions} distinct non-empty subsets (two prove ambiguity) and checks its budget every 1,024
 * steps; a search the budget cut is incomplete.
 */
public final class SubsetSearch {

    /** The largest pool one search accepts (two halves of 15). */
    public static final int MAX_ITEMS = 30;

    private static final int CHECK_EVERY = 1024;

    /**
     * @param solutions subsets found, each the sorted indexes of its values, in discovery order
     * @param complete  false when the budget ran out before the search space was exhausted or the cap reached
     * @param steps     work done (candidate pairs and A-subsets visited)
     */
    public record Result(List<int[]> solutions, boolean complete, long steps) {
    }

    private SubsetSearch() {
    }

    /** {@link #search(long[], long, long, int, Budget, Predicate)} accepting every subset. */
    public static Result search(long[] values, long target, long tolerance, int maxSolutions, Budget budget) {
        return search(values, target, tolerance, maxSolutions, budget, subset -> true);
    }

    /**
     * The non-empty subsets of {@code values} whose sum is within {@code tolerance} of {@code target}, up to
     * {@code maxSolutions} of them; subsets {@code accept} refuses are skipped and do not count.
     */
    public static Result search(long[] values, long target, long tolerance, int maxSolutions, Budget budget,
            Predicate<int[]> accept) {
        int n = values.length;
        if (n > MAX_ITEMS) {
            throw new IllegalArgumentException("At most " + MAX_ITEMS + " values per search, got " + n);
        }
        if (tolerance < 0 || maxSolutions < 1) {
            throw new IllegalArgumentException("tolerance >= 0 and maxSolutions >= 1");
        }
        List<int[]> solutions = new ArrayList<>();
        if (n == 0) {
            return new Result(solutions, true, 0);
        }
        int half = n / 2;
        int sizeA = 1 << half;
        int sizeB = 1 << (n - half);
        long[] sumA = subsetSums(values, 0, half);
        long[] sumB = subsetSums(values, half, n - half);

        // B sorted by (sum, mask): stable and deterministic
        Integer[] order = new Integer[sizeB];
        for (int i = 0; i < sizeB; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (x, y) -> {
            int bySum = Long.compare(sumB[x], sumB[y]);
            return bySum != 0 ? bySum : Integer.compare(x, y);
        });
        long[] sortedSums = new long[sizeB];
        int[] sortedMasks = new int[sizeB];
        for (int i = 0; i < sizeB; i++) {
            sortedSums[i] = sumB[order[i]];
            sortedMasks[i] = order[i];
        }

        long steps = 0;
        for (int a = 0; a < sizeA; a++) {
            long low = target - tolerance - sumA[a];
            long high = target + tolerance - sumA[a];
            int index = lowerBound(sortedSums, low);
            while (index < sizeB && sortedSums[index] <= high) {
                int b = sortedMasks[index];
                if (a != 0 || b != 0) {
                    int[] subset = indexes(a, b, half);
                    if (accept.test(subset)) {
                        solutions.add(subset);
                        if (solutions.size() >= maxSolutions) {
                            return new Result(solutions, true, steps);
                        }
                    }
                }
                index++;
                if (++steps % CHECK_EVERY == 0 && budget.expired()) {
                    return new Result(solutions, false, steps);
                }
            }
            if (++steps % CHECK_EVERY == 0 && budget.expired()) {
                return new Result(solutions, false, steps);
            }
        }
        return new Result(solutions, true, steps);
    }

    /** Every subset sum of {@code values[from, from + count)}, indexed by mask. */
    private static long[] subsetSums(long[] values, int from, int count) {
        long[] sums = new long[1 << count];
        for (int mask = 1; mask < sums.length; mask++) {
            int low = Integer.numberOfTrailingZeros(mask);
            sums[mask] = Math.addExact(sums[mask & (mask - 1)], values[from + low]);
        }
        return sums;
    }

    private static int lowerBound(long[] sorted, long key) {
        int lo = 0;
        int hi = sorted.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (sorted[mid] < key) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private static int[] indexes(int a, int b, int half) {
        int[] subset = new int[Integer.bitCount(a) + Integer.bitCount(b)];
        int k = 0;
        for (int m = a; m != 0; m &= m - 1) {
            subset[k++] = Integer.numberOfTrailingZeros(m);
        }
        for (int m = b; m != 0; m &= m - 1) {
            subset[k++] = half + Integer.numberOfTrailingZeros(m);
        }
        return subset;
    }

    /** Brute force over every subset (tests and the spike): the same contract as {@link #search} without a budget. */
    public static List<int[]> bruteForce(long[] values, long target, long tolerance, int maxSolutions) {
        int n = values.length;
        if (n > 24) {
            throw new IllegalArgumentException("Brute force is for small pools");
        }
        List<int[]> solutions = new ArrayList<>();
        for (int mask = 1; mask < (1 << n); mask++) {
            long sum = 0;
            for (int m = mask; m != 0; m &= m - 1) {
                sum += values[Integer.numberOfTrailingZeros(m)];
            }
            if (Math.abs(sum - target) <= tolerance) {
                int[] subset = new int[Integer.bitCount(mask)];
                int k = 0;
                for (int m = mask; m != 0; m &= m - 1) {
                    subset[k++] = Integer.numberOfTrailingZeros(m);
                }
                solutions.add(subset);
                if (solutions.size() >= maxSolutions) {
                    break;
                }
            }
        }
        return solutions;
    }
}
