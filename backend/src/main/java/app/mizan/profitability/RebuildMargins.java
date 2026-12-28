package app.mizan.profitability;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Job payload of {@code profitability.rebuild} (r2c 5).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record RebuildMargins(
        UUID entityId,
        LocalDate from,
        LocalDate to) {
}
