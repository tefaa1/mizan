package app.mizan.payables;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code PaymentReleased} (r2a 4.2): key {@code PaymentReleased:{paymentId}}, document date = releasedOn.
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record PaymentReleased(
        UUID paymentId,
        String number,
        String kind,
        String method,
        UUID partyId,
        UUID runId,
        String runNumber,
        String currency,
        long grossMinor,
        long discountMinor,
        long whtMinor,
        long amountMinor,
        UUID moneyAccountId,
        UUID ledgerAccountId,
        String inTransitKey,
        LocalDate releasedOn,
        List<Allocation> allocations,
        String advanceKey) {

    /** One element of payment.allocations. */
    public record Allocation(
            String openItemKey,
            String accountKey,
            String currency,
            long amountMinor,
            long discountMinor,
            long whtMinor,
            Long whtBaseMinor,
            String whtTaxCode,
            UUID billId) {
    }
}
