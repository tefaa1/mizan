package app.mizan.platform.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

class AllocationTest {

    @Test
    void leftoverUnitsGoToTheLargestRemaindersThenTheLowerIndex() {
        assertThat(Allocation.largestRemainder(100, new long[] {1, 1, 1})).containsExactly(34, 33, 33);
        assertThat(Allocation.largestRemainder(1, new long[] {1, 1})).containsExactly(1, 0);
        assertThat(Allocation.largestRemainder(5, new long[] {3, 1})).containsExactly(4, 1);
        assertThat(Allocation.largestRemainder(10, new long[] {1, 2, 7})).containsExactly(1, 2, 7);
        // 1000 by 1:1:1:4 -> quotas 142.86, 142.86, 142.86, 571.43: 142 x3 + 571 = 997, the three .86 get one each
        assertThat(Allocation.largestRemainder(1000, new long[] {1, 1, 1, 4})).containsExactly(143, 143, 143, 571);
        assertThat(Allocation.largestRemainder(0, new long[] {5, 7})).containsExactly(0, 0);
    }

    @Test
    void aZeroWeightGetsNothing() {
        assertThat(Allocation.largestRemainder(10, new long[] {0, 1, 1})).containsExactly(0, 5, 5);
        assertThat(Allocation.largestRemainder(7, new long[] {0, 0, 3})).containsExactly(0, 0, 7);
    }

    @Test
    void aNegativeTotalMirrorsThePositiveSplit() {
        assertThat(Allocation.largestRemainder(-100, new long[] {1, 1, 1})).containsExactly(-34, -33, -33);
        assertThat(Allocation.largestRemainder(-5, new long[] {3, 1})).containsExactly(-4, -1);
    }

    @Test
    void hugeAmountsAndWeightsDoNotOverflow() {
        long[] shares = Allocation.largestRemainder(Long.MAX_VALUE, new long[] {Long.MAX_VALUE, 1, Long.MAX_VALUE});
        assertThat(sum(shares)).isEqualTo(BigInteger.valueOf(Long.MAX_VALUE));

        long[] negative = Allocation.largestRemainder(Long.MIN_VALUE + 1, new long[] {1, 1});
        assertThat(sum(negative)).isEqualTo(BigInteger.valueOf(Long.MIN_VALUE + 1));
    }

    @Test
    void sharesAlwaysSumToTheTotalAndStayWithinOneUnitOfTheirQuota() {
        Random random = new Random(20261202L);
        for (int run = 0; run < 2_000; run++) {
            long total = random.nextLong(-10_000_000L, 10_000_000L);
            long[] weights = new long[1 + random.nextInt(12)];
            for (int i = 0; i < weights.length; i++) {
                weights[i] = random.nextInt(4) == 0 ? 0 : random.nextLong(1, 1_000_000L);
            }
            if (Arrays.stream(weights).allMatch(w -> w == 0)) {
                weights[0] = 1;
            }
            long weightSum = Arrays.stream(weights).sum();

            long[] shares = Allocation.largestRemainder(total, weights);

            assertThat(shares).hasSameSizeAs(weights);
            assertThat(Arrays.stream(shares).sum()).as("sum of %s by %s", total, Arrays.toString(weights))
                    .isEqualTo(total);
            for (int i = 0; i < weights.length; i++) {
                double quota = (double) total * weights[i] / weightSum;
                assertThat(Math.abs(shares[i] - quota)).isLessThan(1.0 + 1e-6);
                if (weights[i] == 0) {
                    assertThat(shares[i]).isZero();
                }
            }
            assertThat(Allocation.largestRemainder(total, weights)).as("deterministic").containsExactly(shares);
        }
    }

    @Test
    void weightsMustBeNonNegativeAndNotAllZero() {
        assertThatThrownBy(() -> Allocation.largestRemainder(10, new long[0]))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Allocation.largestRemainder(10, new long[] {1, -1}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Allocation.largestRemainder(10, new long[] {0, 0}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Allocation.largestRemainder(10, null)).isInstanceOf(NullPointerException.class);
    }

    private static BigInteger sum(long[] shares) {
        BigInteger sum = BigInteger.ZERO;
        for (long share : shares) {
            sum = sum.add(BigInteger.valueOf(share));
        }
        return sum;
    }
}
