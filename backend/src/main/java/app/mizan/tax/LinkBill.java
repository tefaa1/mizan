package app.mizan.tax;

import java.util.UUID;

/**
 * Job payload of {@code tax.link-bill} (r2a 5.1).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record LinkBill(
        UUID entityId,
        UUID documentId,
        UUID billId) {
}
