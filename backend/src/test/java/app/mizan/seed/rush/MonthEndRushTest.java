package app.mizan.seed.rush;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class MonthEndRushTest {

    @Test
    void theLagStatisticsAreTheMaximumAndTheNearestRank95thPercentile() {
        List<Long> values = LongStream.rangeClosed(1, 100).boxed().toList();
        assertThat(MonthEndRush.max(values)).isEqualTo(100);
        assertThat(MonthEndRush.p95(values)).isEqualTo(95);
        assertThat(MonthEndRush.p95(List.of(7L))).isEqualTo(7);
        assertThat(MonthEndRush.p95(List.of())).isZero();
    }

    @Test
    void aRunPassesOnlyWhenNothingFailedAndEveryTargetHeld() {
        Map<String, Object> good = Map.of("bankFilePublished", true, "failedWebhooks", 0L, "deadJobs", 0L,
                "failedEvents", 0L, "invariantViolationsMax", 0L, "maxSampleGapMs", 1_100L, "numberingLagMaxSeconds", 5L,
                "chainerLagMaxSeconds", 10L);
        assertThat(MonthEndRush.pass(good)).isTrue();
        Map.of("bankFilePublished", (Object) false, "failedWebhooks", 1L, "deadJobs", 1L, "failedEvents", 1L,
                "invariantViolationsMax", 1L, "maxSampleGapMs", 5_001L, "numberingLagMaxSeconds", 6L,
                "chainerLagMaxSeconds", 11L).forEach((key, value) -> {
                    Map<String, Object> bad = new HashMap<>(good);
                    bad.put(key, value);
                    assertThat(MonthEndRush.pass(bad)).as(key).isFalse();
                });
        assertThat(MonthEndRush.LEASE).isGreaterThan(MonthEndRush.RUN_TIMEOUT);
    }
}
