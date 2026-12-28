package app.mizan.tax;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code VatReturnLocked} (r2b 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record VatReturnLocked(
        UUID returnId,
        String periodCode,
        LocalDate periodEnd,
        UUID authorityPartyId,
        String authorityCode,
        List<Line> lines,
        long netMinor,
        String openItemKey,
        String snapshotSha256Hex) {

    /** One posting line of the settlement. */
    public record Line(
            String accountCode,
            String box,
            long amountMinor) {
    }
}
