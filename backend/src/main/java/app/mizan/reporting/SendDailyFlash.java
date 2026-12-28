package app.mizan.reporting;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Job payload of {@code reporting.send-daily-flash} (r2b 5).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record SendDailyFlash(
        UUID entityId,
        LocalDate businessDate) {
}
