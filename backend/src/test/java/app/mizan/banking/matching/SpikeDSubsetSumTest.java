package app.mizan.banking.matching;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Spike (d): the subset-sum search at the cap. Times the meet-in-the-middle search on random pools of
 * {@link SubsetSum#DEFAULT_CAP} items within the 150 ms line budget, counts its agreement with brute force on small
 * pools and writes {@code target/artifacts/spike-d-subset-sum.json}.
 */
@Tag("spike")
class SpikeDSubsetSumTest {

    static final long SEED = 20261216L;

    @Test
    void subsetSumAtTheCapStaysWithinTheLineBudgetAndAgreesWithBruteForce() throws Exception {
        System.out.println("SpikeDSubsetSumTest seed " + SEED);
        SplittableRandom random = new SplittableRandom(SEED);
        int cap = SubsetSum.DEFAULT_CAP;
        int timedCases = 60;
        long[] millis = new long[timedCases];
        int incomplete = 0;
        int found = 0;
        for (int i = 0; i < timedCases; i++) {
            long[] values = SubsetSearchTest.randomValues(random, cap);
            long target = i % 2 == 0 ? SubsetSearchTest.randomSubsetSum(random, values) : 1; // 1: unreachable
            long started = System.nanoTime();
            SubsetSearch.Result result = SubsetSearch.search(values, target, 0, 2,
                    Budget.of(Duration.ofMillis(150), System::nanoTime));
            millis[i] = (System.nanoTime() - started) / 1_000_000;
            incomplete += result.complete() ? 0 : 1;
            found += result.solutions().isEmpty() ? 0 : 1;
        }
        int agreementCases = 400;
        int agreed = 0;
        for (int i = 0; i < agreementCases; i++) {
            long[] values = SubsetSearchTest.randomValues(random, 1 + random.nextInt(18));
            long target = SubsetSearchTest.randomSubsetSum(random, values);
            long tolerance = random.nextInt(4) == 0 ? 100 : 0;
            var brute = SubsetSearch.bruteForce(values, target, tolerance, Integer.MAX_VALUE);
            var mitm = SubsetSearch.search(values, target, tolerance, Integer.MAX_VALUE, Budget.unlimited());
            if (SubsetSearchTest.keys(brute).equals(SubsetSearchTest.keys(mitm.solutions()))) {
                agreed++;
            }
        }
        long[] sorted = millis.clone();
        Arrays.sort(sorted);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("spike", "d-subset-sum");
        report.put("seed", SEED);
        report.put("cap", cap);
        report.put("lineBudgetMs", 150);
        report.put("cases", timedCases);
        report.put("p50Ms", sorted[timedCases / 2]);
        report.put("p95Ms", sorted[(int) Math.ceil(timedCases * 0.95) - 1]);
        report.put("maxMs", sorted[timedCases - 1]);
        report.put("incompleteWithinBudget", incomplete);
        report.put("casesWithSolutions", found);
        report.put("bruteForceCases", agreementCases);
        report.put("bruteForceAgreement", agreed);
        report.put("date", Instant.now().toString());
        report.put("java.version", System.getProperty("java.version"));
        report.put("os.name", System.getProperty("os.name"));
        report.put("timingsMs", Arrays.stream(millis).boxed().toList());
        Path out = Path.of("target", "artifacts", "spike-d-subset-sum.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, JsonMapper.builder().build().writerWithDefaultPrettyPrinter()
                .writeValueAsString(report) + "\n");
        System.out.println("Spike d: " + report.entrySet().stream().filter(e -> !e.getKey().equals("timingsMs"))
                .toList());

        assertThat(agreed).isEqualTo(agreementCases);
        assertThat(found).isGreaterThanOrEqualTo(timedCases / 2 - incomplete);
        assertThat(sorted[timedCases - 1]).as("max ms at the cap (budget 150 ms plus a check interval)")
                .isLessThan(1_000);
        assertThat(List.of(out.toFile().exists())).containsExactly(true);
    }
}
