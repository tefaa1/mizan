package app.mizan.platform.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.web.DomainException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class SandboxRateLimiterTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-14T10:00:00Z"));
    private final SandboxRateLimiter limiter = new SandboxRateLimiter(10, Duration.ofHours(1), clock);

    @Test
    void allowsTheCapacityThenRefuses() {
        for (int i = 0; i < 10; i++) {
            assertThat(limiter.tryAcquire("10.0.0.1").allowed()).as("sandbox %d", i + 1).isTrue();
        }

        SandboxRateLimiter.Decision refused = limiter.tryAcquire("10.0.0.1");

        assertThat(refused.allowed()).isFalse();
        assertThat(refused.retryAfter()).isEqualTo(Duration.ofMinutes(6)); // one token per 6 minutes
    }

    @Test
    void refillsContinuously() {
        drain("10.0.0.1");

        clock.advance(Duration.ofMinutes(5));
        assertThat(limiter.tryAcquire("10.0.0.1").allowed()).isFalse();

        clock.advance(Duration.ofMinutes(1));
        assertThat(limiter.tryAcquire("10.0.0.1").allowed()).isTrue();
        assertThat(limiter.tryAcquire("10.0.0.1").allowed()).isFalse();
    }

    @Test
    void neverStoresMoreThanTheCapacity() {
        clock.advance(Duration.ofDays(3));

        assertThat(drain("10.0.0.1")).isEqualTo(10);
    }

    @Test
    void clientsHaveIndependentBuckets() {
        drain("10.0.0.1");

        assertThat(limiter.tryAcquire("10.0.0.2").allowed()).isTrue();
    }

    @Test
    void acquireRejectsWith429AndTheWait() {
        drain("10.0.0.1");

        assertThatThrownBy(() -> limiter.acquire("10.0.0.1"))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(e.code()).isEqualTo("rate_limited");
                    assertThat(e.properties()).containsEntry("retryAfterSeconds", 360L);
                    assertThat(e.getMessage()).contains("6 minutes");
                });
    }

    @Test
    void evictsOnlyBucketsThatRefilledCompletely() {
        limiter.tryAcquire("10.0.0.1");
        clock.advance(Duration.ofMinutes(30));
        drain("10.0.0.2");

        clock.advance(Duration.ofMinutes(31));
        limiter.evictRefilled();

        assertThat(limiter.trackedClients()).isEqualTo(1);
        assertThat(limiter.tryAcquire("10.0.0.2").allowed()).isTrue();
    }

    @Test
    void aReleasedUnitCanBeSpentAgain() {
        drain("10.0.0.1");

        limiter.release("10.0.0.1");

        assertThat(limiter.tryAcquire("10.0.0.1").allowed()).isTrue();
        assertThat(limiter.tryAcquire("10.0.0.1").allowed()).isFalse();
    }

    @Test
    void releasingAnUnknownClientChangesNothing() {
        limiter.release("10.0.0.9");

        assertThat(limiter.trackedClients()).isZero();
        assertThat(drain("10.0.0.9")).isEqualTo(10);
    }

    private int drain(String client) {
        int granted = 0;
        while (limiter.tryAcquire(client).allowed()) {
            granted++;
        }
        return granted;
    }

    private static final class MutableClock implements InstantSource {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
