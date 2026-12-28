package app.mizan.tax;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Job payload of {@code payables.request-tax-payment} (r2b 5).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record TaxPaymentRequest(
        UUID entityId,
        UUID returnId,
        String returnKind,
        UUID authorityPartyId,
        String periodCode,
        String openItemKey,
        String accountSystemKey,
        long amountMinor,
        String currency,
        LocalDate dueOn) {
}
