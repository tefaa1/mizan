package app.mizan.platform.demo;

import app.mizan.platform.web.DomainException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;

/**
 * Limits how many new sandboxes one client (IP address, IPv6 /64 network: {@link ClientAddresses}) may create: at
 * most {@code capacity} at once, refilled
 * continuously at {@code capacity} per {@code period}. A persona switch inside an existing sandbox is free; a login
 * without a session and a reset each cost one.
 *
 * <p>This is a token bucket computed as GCRA (generic cell rate algorithm): per client only the "theoretical arrival
 * time" is stored, the moment at which the bucket would be full again. That keeps the arithmetic exact (whole
 * nanoseconds, no fractional tokens) and the state a single immutable value, replaced atomically per client.
 *
 * <p>In memory, which fits a single-instance demo; behind several instances the limit would apply per instance.
 * Clients whose bucket is full again are evicted by the purge, so memory is bounded by the clients of the last period.
 */
public class SandboxRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(SandboxRateLimiter.class);

    /** Outcome of {@link #tryAcquire}: {@code retryAfter} is zero when allowed. */
    public record Decision(boolean allowed, Duration retryAfter) {
    }

    /** @param fullAt the theoretical arrival time: when the client's bucket will be full again */
    private record Client(Instant fullAt, boolean lastAllowed) {
    }

    private final Duration interval;
    private final Duration burstTolerance;
    private final InstantSource clock;
    private final ConcurrentHashMap<String, Client> clients = new ConcurrentHashMap<>();

    SandboxRateLimiter(int capacity, Duration period, InstantSource clock) {
        if (capacity < 1 || period.isNegative() || period.isZero()) {
            throw new IllegalArgumentException("capacity must be >= 1 and period > 0");
        }
        this.interval = period.dividedBy(capacity);
        this.burstTolerance = interval.multipliedBy(capacity - 1L);
        this.clock = Objects.requireNonNull(clock);
    }

    /** Spends one unit of {@code client}'s allowance if it has one left. */
    public Decision tryAcquire(String client) {
        Instant now = clock.instant();
        Client state = clients.compute(client, (key, previous) -> {
            Instant fullAt = previous == null || previous.fullAt().isBefore(now) ? now : previous.fullAt();
            boolean allowed = !Duration.between(now, fullAt).minus(burstTolerance).isPositive();
            return allowed ? new Client(fullAt.plus(interval), true) : new Client(fullAt, false);
        });
        if (state.lastAllowed()) {
            return new Decision(true, Duration.ZERO);
        }
        return new Decision(false, Duration.between(now, state.fullAt().minus(burstTolerance)));
    }

    /**
     * Spends one unit or rejects the request with 429 {@code rate_limited}; the problem carries
     * {@code retryAfterSeconds}.
     */
    public void acquire(String client) {
        Decision decision = tryAcquire(client);
        if (!decision.allowed()) {
            long seconds = Math.max(1, (decision.retryAfter().toMillis() + 999) / 1000);
            long minutes = (seconds + 59) / 60;
            // Many clients rejected under one key usually means a proxy in front is not forwarding client addresses.
            log.info("New sandbox refused for client {}: limit reached, next one in {} s", client, seconds);
            throw new DomainException("rate_limited",
                    "Too many new demo sandboxes from your network. Try again in " + minutes
                            + (minutes == 1 ? " minute." : " minutes."),
                    HttpStatus.TOO_MANY_REQUESTS, Map.of("retryAfterSeconds", seconds));
        }
    }

    /**
     * Gives back one unit spent by {@link #tryAcquire} for a request that then created nothing (the pool had no
     * sandbox ready), so a visitor told to retry is not charged twice.
     */
    public void release(String client) {
        clients.computeIfPresent(client, (key, previous) -> new Client(previous.fullAt().minus(interval), true));
    }

    /** Forgets clients whose bucket is full again; they would start over with an identical new one. */
    public void evictRefilled() {
        Instant now = clock.instant();
        // removeIf on a ConcurrentHashMap view removes an entry only while it still holds the tested value, so a state
        // replaced by a concurrent tryAcquire survives
        clients.entrySet().removeIf(entry -> !entry.getValue().fullAt().isAfter(now));
    }

    int trackedClients() {
        return clients.size();
    }
}
