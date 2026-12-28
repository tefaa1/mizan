package app.mizan.platform.time;

import java.time.LocalDate;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * r2a 11: a per-thread business-date override for the seed builder ({@code SeedClock.at(date, work)}), so dated seed
 * history (e.g. a bill approved on 2026-11-12) goes through the owners' APIs with that business date. Only the seed
 * builder uses it, on the SEED tenant being built; the running application never does.
 */
public final class SeedClock {

    private static final ThreadLocal<LocalDate> OVERRIDE = new ThreadLocal<>();

    private SeedClock() {
    }

    public static <T> T at(LocalDate date, Supplier<T> work) {
        LocalDate previous = OVERRIDE.get();
        OVERRIDE.set(date);
        try {
            return work.get();
        } finally {
            if (previous == null) {
                OVERRIDE.remove();
            } else {
                OVERRIDE.set(previous);
            }
        }
    }

    public static void at(LocalDate date, Runnable work) {
        at(date, () -> {
            work.run();
            return null;
        });
    }

    static Optional<LocalDate> current() {
        return Optional.ofNullable(OVERRIDE.get());
    }
}
