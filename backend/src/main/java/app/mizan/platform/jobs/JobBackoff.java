package app.mizan.platform.jobs;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * Retry delay after a failed attempt: {@code min(base * 2^attempts, max)}, minus up to 25 % random jitter so jobs
 * that failed together do not retry in lockstep. With the defaults (base 1 s, max 5 min) the delays after attempts
 * 1..8 are about 2 s, 4 s, 8 s, 16 s, 32 s, 64 s, 128 s and 256 s.
 */
final class JobBackoff {

    private static final int MAX_EXPONENT = 30;

    private final Duration base;
    private final Duration max;
    private final DoubleSupplier random;

    JobBackoff(Duration base, Duration max) {
        this(base, max, () -> ThreadLocalRandom.current().nextDouble());
    }

    JobBackoff(Duration base, Duration max, DoubleSupplier random) {
        this.base = base;
        this.max = max;
        this.random = random;
    }

    /** Delay before the next try, given the number of attempts made so far (>= 1). */
    Duration delayAfter(int attempts) {
        int exponent = Math.clamp(attempts, 0, MAX_EXPONENT);
        long baseMillis = Math.max(1, base.toMillis());
        long uncappedMillis = baseMillis > (Long.MAX_VALUE >> exponent) ? Long.MAX_VALUE : baseMillis << exponent;
        long cappedMillis = Math.min(max.toMillis(), uncappedMillis);
        long jitterMillis = (long) (cappedMillis * 0.25 * random.getAsDouble());
        return Duration.ofMillis(cappedMillis - jitterMillis);
    }
}
