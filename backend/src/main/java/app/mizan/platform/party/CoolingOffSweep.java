package app.mizan.platform.party;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Job payload of {@code platform.bank-account-cooling-off} (r2a 5.1).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record CoolingOffSweep(
        UUID tenantId,
        LocalDate businessDate) {
}
