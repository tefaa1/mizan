package app.mizan.banking;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Job payload of {@code banking.reconcile-period} (r2b 5).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record ReconcilePeriod(
        UUID entityId,
        UUID periodId,
        LocalDate periodEnd) {
}
