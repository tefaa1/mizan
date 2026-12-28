package app.mizan.commerce;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Job payload of {@code commerce.refund-payment-changed} (r2a 5.1).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record RefundPaymentChanged(
        UUID entityId,
        UUID refundId,
        UUID paymentId,
        String paymentNumber,
        String paymentState,
        LocalDate changedOn) {
}
