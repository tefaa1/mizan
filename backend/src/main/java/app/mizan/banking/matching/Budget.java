package app.mizan.banking.matching;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;

/** A time budget on a monotonic nanosecond clock; searches check it and stop (incomplete) when it ran out. */
public final class Budget {

    private final LongSupplier nanoClock;
    private final long deadline;
    private final boolean unlimited;

    private Budget(LongSupplier nanoClock, long deadline, boolean unlimited) {
        this.nanoClock = nanoClock;
        this.deadline = deadline;
        this.unlimited = unlimited;
    }

    /** A budget of {@code duration} from now on {@code nanoClock} (e.g. {@code System::nanoTime}). */
    public static Budget of(Duration duration, LongSupplier nanoClock) {
        Objects.requireNonNull(nanoClock, "nanoClock");
        return new Budget(nanoClock, nanoClock.getAsLong() + duration.toNanos(), false);
    }

    /** Never runs out (brute-force comparisons in tests). */
    public static Budget unlimited() {
        return new Budget(System::nanoTime, Long.MAX_VALUE, true);
    }

    public boolean expired() {
        return !unlimited && nanoClock.getAsLong() - deadline >= 0;
    }

    /** A budget of {@code duration} from now that never outlives this one. */
    public Budget child(Duration duration) {
        if (unlimited) {
            return of(duration, nanoClock);
        }
        long now = nanoClock.getAsLong();
        long childDeadline = now + duration.toNanos();
        return new Budget(nanoClock, childDeadline - deadline < 0 ? childDeadline : deadline, false);
    }

    LongSupplier clock() {
        return nanoClock;
    }
}
