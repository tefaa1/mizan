package app.mizan.settlement;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Job payload of {@code settlement.accrue-expected-fees} (r2b 5).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record AccrueExpectedFees(
        UUID entityId,
        UUID periodId,
        String periodCode,
        LocalDate periodEnd,
        LocalDate nextPeriodStart,
        UUID providerPartyId) {
}
