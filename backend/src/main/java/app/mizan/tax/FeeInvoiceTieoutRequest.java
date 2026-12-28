package app.mizan.tax;

import java.util.UUID;

/**
 * Job payload of {@code tax.fee-invoice-tieout} (r2b 5).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record FeeInvoiceTieoutRequest(
        UUID entityId,
        String keyMonth) {
}
