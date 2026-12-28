package app.mizan.platform.webhooks;

import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;

/**
 * A token bucket per key for the public webhook endpoint (GCRA, like the sandbox limiter): at most {@code capacity}
 * units at once, refilled at {@code capacity} per {@code period}. In memory, per instance. Two are used: one per
 * connector, spent only by deliveries whose signature verified (an unsigned flood cannot use up a connector's
 * allowance, fix SEC-2), and one per client address, spent by every rejected delivery and checked before any work.
 */
class WebhookRateLimiter {

    private final Duration interval;
    private final Duration burstTolerance;
    private final InstantSource clock;
    private final String message;
    private final ConcurrentHashMap<Object, Instant> fullAt = new ConcurrentHashMap<>();

    WebhookRateLimiter(int capacity, Duration period, InstantSource clock) {
        this(capacity, period, clock, "Too many deliveries for this connector. Retry later.");
    }

    WebhookRateLimiter(int capacity, Duration period, InstantSource clock, String message) {
        if (capacity < 1 || period.isNegative() || period.isZero()) {
            throw new IllegalArgumentException("capacity must be >= 1 and period > 0");
        }
        this.interval = period.dividedBy(capacity);
        this.burstTolerance = interval.multipliedBy(capacity - 1L);
        this.clock = clock;
        this.message = message;
    }

    /** Spends one unit of the key's allowance, or answers 429 {@code rate_limited}. */
    void acquire(Object key) {
        Instant now = clock.instant();
        boolean[] allowed = new boolean[1];
        Instant state = fullAt.compute(key, (k, previous) -> {
            Instant start = previous == null || previous.isBefore(now) ? now : previous;
            allowed[0] = !Duration.between(now, start).minus(burstTolerance).isPositive();
            return allowed[0] ? start.plus(interval) : start;
        });
        if (!allowed[0]) {
            throw limited(now, state);
        }
        evictRefilled(now);
    }

    /** Spends one unit when one is left; never throws (an exhausted key simply stays exhausted). */
    void record(Object key) {
        Instant now = clock.instant();
        fullAt.compute(key, (k, previous) -> {
            Instant start = previous == null || previous.isBefore(now) ? now : previous;
            return Duration.between(now, start).minus(burstTolerance).isPositive() ? start : start.plus(interval);
        });
        evictRefilled(now);
    }

    /** Answers 429 {@code rate_limited} when the key has nothing left, without spending anything. */
    void requireAvailable(Object key) {
        Instant now = clock.instant();
        Instant state = fullAt.get(key);
        if (state != null && Duration.between(now, state).minus(burstTolerance).isPositive()) {
            throw limited(now, state);
        }
    }

    private DomainException limited(Instant now, Instant state) {
        long seconds = Math.max(1, Duration.between(now, state.minus(burstTolerance)).toSeconds() + 1);
        return new DomainException("rate_limited", message, HttpStatus.TOO_MANY_REQUESTS,
                Map.of(Problems.RETRY_AFTER_SECONDS, seconds));
    }

    private void evictRefilled(Instant now) {
        if (fullAt.size() > 10_000) {
            fullAt.entrySet().removeIf(entry -> !entry.getValue().isAfter(now));
        }
    }
}
