package app.mizan.commerce;

import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code RefundApproved} (r2a 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record RefundApproved(
        UUID refundId,
        String number,
        UUID orderId,
        String orderNumber,
        UUID shipmentId,
        String method,
        String creditAccountKey,
        String openItemKey,
        long totalMinor,
        List<Line> lines,
        long shippingNetMinor,
        long shippingVatMinor) {

    /** One refunded line. */
    public record Line(
            String sku,
            int qty,
            long netMinor,
            long vatMinor,
            String taxCode,
            boolean restock,
            long costMinor) {
    }
}
