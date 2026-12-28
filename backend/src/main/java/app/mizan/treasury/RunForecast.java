package app.mizan.treasury;

import java.util.UUID;

/**
 * Job payload of {@code treasury.run-forecast} (r2c 5).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record RunForecast(
        UUID forecastRunId) {
}
