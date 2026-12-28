package app.mizan.platform.webhooks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.web.DomainException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** A token bucket per connector: a burst of {@code capacity}, then one per {@code period / capacity}. */
class WebhookRateLimiterTest {

    @Test
    void allowsABurstThenRefillsContinuously() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-02T10:00:00Z"));
        InstantSource clock = now::get;
        WebhookRateLimiter limiter = new WebhookRateLimiter(3, Duration.ofSeconds(30), clock);
        UUID connector = UUID.randomUUID();

        limiter.acquire(connector);
        limiter.acquire(connector);
        limiter.acquire(connector);
        assertThatThrownBy(() -> limiter.acquire(connector))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("rate_limited");
                    assertThat(e.status().value()).isEqualTo(429);
                    assertThat(((Number) e.properties().get("retryAfterSeconds")).longValue()).isPositive();
                });
        limiter.acquire(UUID.randomUUID()); // other connectors have their own bucket

        now.set(now.get().plusSeconds(10));
        limiter.acquire(connector);
        assertThatThrownBy(() -> limiter.acquire(connector)).isInstanceOf(DomainException.class);
    }
}
