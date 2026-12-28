package app.mizan.payables;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Payload of {@code PaymentFailed} (r2a 4.2): reverses PaymentReleased.
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record PaymentFailed(
        UUID paymentId,
        String number,
        String reason,
        LocalDate failedOn) {
}
