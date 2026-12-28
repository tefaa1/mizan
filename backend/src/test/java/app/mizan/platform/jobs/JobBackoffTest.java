package app.mizan.platform.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class JobBackoffTest {

    private static final Duration BASE = Duration.ofSeconds(1);
    private static final Duration MAX = Duration.ofMinutes(5);

    @Test
    void withoutJitterTheDelayDoublesPerAttemptUpToTheCap() {
        JobBackoff backoff = new JobBackoff(BASE, MAX, () -> 0.0);

        assertThat(backoff.delayAfter(1)).isEqualTo(Duration.ofSeconds(2));
        assertThat(backoff.delayAfter(2)).isEqualTo(Duration.ofSeconds(4));
        assertThat(backoff.delayAfter(3)).isEqualTo(Duration.ofSeconds(8));
        assertThat(backoff.delayAfter(8)).isEqualTo(Duration.ofSeconds(256));
        assertThat(backoff.delayAfter(9)).isEqualTo(MAX);
        assertThat(backoff.delayAfter(1_000)).isEqualTo(MAX);
        assertThat(backoff.delayAfter(Integer.MAX_VALUE)).isEqualTo(MAX);
    }

    @Test
    void jitterShortensTheDelayByAtMostAQuarter() {
        JobBackoff maximalJitter = new JobBackoff(BASE, MAX, () -> 0.999_999);

        assertThat(maximalJitter.delayAfter(2)).isBetween(Duration.ofMillis(3_000), Duration.ofSeconds(4));
        assertThat(maximalJitter.delayAfter(20)).isBetween(Duration.ofSeconds(225), MAX);
    }

    @Test
    void realJitterStaysInRange() {
        JobBackoff backoff = new JobBackoff(BASE, MAX);

        for (int attempt = 0; attempt < 40; attempt++) {
            Duration cap = Duration.ofMillis(Math.min(MAX.toMillis(), 1000L << Math.min(attempt, 30)));
            assertThat(backoff.delayAfter(attempt)).isBetween(Duration.ofMillis(cap.toMillis() * 3 / 4), cap);
        }
    }

    @Test
    void zeroAndNegativeAttemptsUseTheBase() {
        JobBackoff backoff = new JobBackoff(BASE, MAX, () -> 0.0);

        assertThat(backoff.delayAfter(0)).isEqualTo(BASE);
        assertThat(backoff.delayAfter(-3)).isEqualTo(BASE);
    }
}
