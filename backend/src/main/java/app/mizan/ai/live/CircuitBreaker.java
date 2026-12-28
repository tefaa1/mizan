package app.mizan.ai.live;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;

/** Opens after consecutive errors and stays open for a while (r3.md 3.3). */
final class CircuitBreaker {

    private final int limit;
    private final Duration openFor;
    private final InstantSource clock;
    private int failures;
    private Instant openUntil = Instant.MIN;

    CircuitBreaker(int limit, Duration openFor, InstantSource clock) {
        this.limit = limit;
        this.openFor = openFor;
        this.clock = clock;
    }

    synchronized boolean isOpen() {
        return clock.instant().isBefore(openUntil);
    }

    synchronized void record(boolean error) {
        if (!error) {
            failures = 0;
        } else if (++failures >= limit) {
            failures = 0;
            openUntil = clock.instant().plus(openFor);
        }
    }
}
