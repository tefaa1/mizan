package app.mizan.payables;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Payload of {@code AdvanceReturned} (r2a 4.2): key {@code AdvanceReturned:{paymentId}:{voucherNumber}}.
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record AdvanceReturned(
        UUID paymentId,
        UUID partyId,
        long amountMinor,
        UUID moneyAccountId,
        UUID ledgerAccountId,
        String voucherNumber,
        LocalDate returnedOn) {
}
