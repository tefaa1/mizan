package app.mizan.commerce;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Payload of {@code PaymentCaptured} (r2c 4.1): key {@code PaymentCaptured:{providerCode}:{transactionRef}}.
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record PaymentCaptured(
        UUID orderId,
        String orderNumber,
        UUID providerPartyId,
        String providerCode,
        String transactionRef,
        String paymentMethod,
        LocalDate capturedOn,
        long amountMinor) {
}
