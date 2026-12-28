package app.mizan.tax;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/**
 * Payload of {@code WhtReturnLocked} (r2b 4.2); boxes W1, W2, W3.
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record WhtReturnLocked(
        UUID returnId,
        String periodCode,
        LocalDate periodEnd,
        UUID authorityPartyId,
        String authorityCode,
        Map<String, Long> boxes,
        long netMinor,
        String openItemKey) {
}
