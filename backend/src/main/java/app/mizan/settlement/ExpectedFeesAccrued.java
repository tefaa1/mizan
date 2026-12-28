package app.mizan.settlement;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code ExpectedFeesAccrued} (r2b 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record ExpectedFeesAccrued(
        UUID providerPartyId,
        String providerCode,
        String periodCode,
        LocalDate asOf,
        int parcels,
        List<Line> lines,
        long totalMinor) {

    /** One fee type. */
    public record Line(
            String feeType,
            long amountMinor) {
    }
}
