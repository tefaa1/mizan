package app.mizan.banking.matching;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The meet-in-the-middle subset search against brute force, its ambiguity stop and its time budget. */
class SubsetSearchTest {

    /** Seeds are printed so a failing case can be replayed. */
    static final long[] SEEDS = {20261116L, 20261124L, 7L, 42L, 1_000_003L};

    @Test
    void randomSmallPoolsFindExactlyTheSubsetsBruteForceFinds() {
        for (long seed : SEEDS) {
            System.out.println("SubsetSearchTest seed " + seed);
            SplittableRandom random = new SplittableRandom(seed);
            for (int run = 0; run < 150; run++) {
                int n = 1 + random.nextInt(16);
                long[] values = randomValues(random, n);
                long target = random.nextBoolean() ? randomSubsetSum(random, values) : random.nextLong(1, 60_000);
                long tolerance = random.nextInt(3) == 0 ? random.nextLong(0, 150) : 0;
                List<int[]> brute = SubsetSearch.bruteForce(values, target, tolerance, Integer.MAX_VALUE);
                SubsetSearch.Result mitm = SubsetSearch.search(values, target, tolerance, Integer.MAX_VALUE,
                        Budget.unlimited());
                assertThat(mitm.complete()).isTrue();
                assertThat(keys(mitm.solutions()))
                        .as("seed %d run %d values %s target %d tol %d", seed, run, Arrays.toString(values), target,
                                tolerance)
                        .isEqualTo(keys(brute));
            }
        }
    }

    @Test
    void theSecondSolutionStopsTheSearchWithTheSameCountAsBruteForce() {
        for (long seed : SEEDS) {
            System.out.println("SubsetSearchTest seed " + seed);
            SplittableRandom random = new SplittableRandom(seed ^ 0x5DEECE66DL);
            for (int run = 0; run < 150; run++) {
                int n = 1 + random.nextInt(20);
                long[] values = randomValues(random, n);
                long target = randomSubsetSum(random, values);
                int brute = SubsetSearch.bruteForce(values, target, 0, 2).size();
                SubsetSearch.Result mitm = SubsetSearch.search(values, target, 0, 2, Budget.unlimited());
                assertThat(mitm.solutions()).as("seed %d run %d", seed, run).hasSize(brute);
            }
        }
    }

    @Test
    void twoEqualNetsAreAmbiguous() {
        // the generator's Nile nets: NE-20261115 and NE-20261118 both net 28,309.38 (line 7)
        long[] nile = {532_524, 1_010_069, 1_852_698, 748_209, 2_830_938, 2_830_938, 3_946_550, 3_038_335};
        SubsetSearch.Result line7 = SubsetSearch.search(nile, 2_830_938, 0, 2, Budget.unlimited());
        assertThat(line7.solutions()).hasSize(2);
        SubsetSearch.Result line5 = SubsetSearch.search(nile, 3_610_976, 100, 2, Budget.unlimited());
        assertThat(line5.solutions()).hasSize(1);
        assertThat(line5.solutions().getFirst()).containsExactly(1, 2, 3);
    }

    @Test
    void theBudgetCutsASearchAtTheCapAndSaysSo() {
        SplittableRandom random = new SplittableRandom(99);
        long[] values = new long[SubsetSum.MAX_CAP];
        for (int i = 0; i < values.length; i++) {
            values[i] = 2 * random.nextLong(1_000_000, 9_000_000);
        }
        AtomicLong fakeNanos = new AtomicLong();
        Budget budget = Budget.of(Duration.ofMillis(5), () -> fakeNanos.addAndGet(1_000_000));
        SubsetSearch.Result result = SubsetSearch.search(values, 1, 0, 2, budget); // odd target: no solution exists
        assertThat(result.complete()).isFalse();
        assertThat(result.solutions()).isEmpty();
    }

    @Test
    void aSearchAtTheDefaultCapFinishesWithinTheLineBudgetOnTheRealClock() {
        SplittableRandom random = new SplittableRandom(26);
        long[] values = randomValues(random, SubsetSum.DEFAULT_CAP);
        long started = System.nanoTime();
        SubsetSearch.Result result = SubsetSearch.search(values, randomSubsetSum(random, values), 0, 2,
                Budget.of(Duration.ofMillis(150), System::nanoTime));
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        assertThat(result.solutions()).isNotEmpty();
        assertThat(elapsedMs).isLessThan(2_000);
    }

    static long[] randomValues(SplittableRandom random, int n) {
        long[] values = new long[n];
        for (int i = 0; i < n; i++) {
            values[i] = random.nextLong(100, 5_000_000);
        }
        return values;
    }

    static long randomSubsetSum(SplittableRandom random, long[] values) {
        long sum = 0;
        boolean any = false;
        for (long value : values) {
            if (random.nextBoolean()) {
                sum += value;
                any = true;
            }
        }
        return any ? sum : values[0];
    }

    static TreeSet<String> keys(List<int[]> subsets) {
        TreeSet<String> keys = new TreeSet<>();
        for (int[] subset : subsets) {
            int[] sorted = subset.clone();
            Arrays.sort(sorted);
            keys.add(Arrays.toString(sorted));
        }
        return keys;
    }

    static List<Integer> sizes(List<int[]> subsets) {
        List<Integer> sizes = new ArrayList<>();
        subsets.forEach(s -> sizes.add(s.length));
        return sizes;
    }
}
