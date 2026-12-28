package app.mizan.tax.internal;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Paces ETA requests: one request per {@code app.tax.eta.min-interval} (default 2 s, the documented rate) per
 * taxpayer id, in process (r2a 5.1, D29). Callers block until their slot.
 */
@Component
public class EtaRateLimiter {

    private final ConcurrentMap<String, Long> nextSlotNanos = new ConcurrentHashMap<>();
    private volatile long intervalNanos;

    EtaRateLimiter(@Value("${app.tax.eta.min-interval:2s}") Duration minInterval) {
        this.intervalNanos = minInterval.toNanos();
    }

    /** Changes the interval (tests and the seed builder use 0). */
    public void setMinInterval(Duration minInterval) {
        this.intervalNanos = minInterval.toNanos();
    }

    /** Waits for the taxpayer's next slot. */
    public void acquire(String taxpayerId) {
        long interval = intervalNanos;
        if (interval <= 0) {
            return;
        }
        long now = System.nanoTime();
        long slot = nextSlotNanos.merge(taxpayerId, now + interval,
                (previous, ignored) -> Math.max(previous, now) + interval) - interval;
        long wait = slot - now;
        if (wait > 0) {
            try {
                Thread.sleep(Duration.ofNanos(wait));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for the ETA rate limit", e);
            }
        }
    }
}
