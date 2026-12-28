package app.mizan.close;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code InventoryTrueUpApproved} (r2b 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record InventoryTrueUpApproved(
        String periodCode,
        LocalDate asOf,
        UUID snapshotStatementId,
        UUID approvalRequestId,
        long bookValueMinor,
        long countedValueMinor,
        long inTransitValueMinor,
        long varianceMinor,
        List<Line> lines) {

    /** One SKU. */
    public record Line(
            String sku,
            long countedQty,
            long inTransitQty,
            long unitCostMinor,
            long valueMinor,
            boolean bookQtyUnknown) {
    }
}
