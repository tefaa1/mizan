package app.mizan.platform.money;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Objects;

/**
 * Splits an amount by weights without losing or inventing a minor unit (SPEC 2.1).
 */
public final class Allocation {

    private Allocation() {
    }

    /**
     * Largest-remainder (Hamilton) allocation of {@code total} minor units in proportion to {@code weights}.
     *
     * <p>Every share first gets the floor of its exact quota {@code total * w / sum(w)}; the units left over go one each
     * to the shares with the largest remainders, ties broken by the lower index. The result always sums to
     * {@code total}, is deterministic, and gives a zero weight nothing. A negative total is allocated as the negation
     * of the allocation of its absolute value, so splitting a refund mirrors splitting the charge.
     *
     * @param total   amount to split, in minor units (any sign)
     * @param weights non-negative weights with a positive sum (for example line amounts or quantities)
     * @return one share per weight, in the order of {@code weights}
     * @throws IllegalArgumentException when weights are empty, negative or all zero
     */
    public static long[] largestRemainder(long total, long[] weights) {
        Objects.requireNonNull(weights, "weights");
        if (weights.length == 0) {
            throw new IllegalArgumentException("At least one weight is required");
        }
        BigInteger sum = BigInteger.ZERO;
        for (long weight : weights) {
            if (weight < 0) {
                throw new IllegalArgumentException("Weights must not be negative: " + Arrays.toString(weights));
            }
            sum = sum.add(BigInteger.valueOf(weight));
        }
        if (sum.signum() == 0) {
            throw new IllegalArgumentException("Weights must not all be zero");
        }
        if (total < 0) {
            long[] positive = allocate(BigInteger.valueOf(total).negate(), weights, sum);
            for (int i = 0; i < positive.length; i++) {
                positive[i] = Math.negateExact(positive[i]);
            }
            return positive;
        }
        return allocate(BigInteger.valueOf(total), weights, sum);
    }

    private static long[] allocate(BigInteger total, long[] weights, BigInteger sum) {
        int n = weights.length;
        long[] shares = new long[n];
        BigInteger[] remainders = new BigInteger[n];
        BigInteger allocated = BigInteger.ZERO;
        for (int i = 0; i < n; i++) {
            BigInteger[] quotient = total.multiply(BigInteger.valueOf(weights[i])).divideAndRemainder(sum);
            shares[i] = quotient[0].longValueExact();
            remainders[i] = quotient[1];
            allocated = allocated.add(quotient[0]);
        }
        int leftover = total.subtract(allocated).intValueExact(); // < n: the remainders sum to leftover * sum
        if (leftover > 0) {
            Integer[] order = new Integer[n];
            for (int i = 0; i < n; i++) {
                order[i] = i;
            }
            Arrays.sort(order, Comparator.<Integer, BigInteger>comparing(i -> remainders[i]).reversed()
                    .thenComparing(Comparator.naturalOrder()));
            for (int k = 0; k < leftover; k++) {
                shares[order[k]]++;
            }
        }
        return shares;
    }
}
