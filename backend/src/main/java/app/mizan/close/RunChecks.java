package app.mizan.close;

import java.util.UUID;

/**
 * Job payload of {@code close.run-checks} (r2b 5).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record RunChecks(
        UUID entityId,
        UUID periodId) {
}
