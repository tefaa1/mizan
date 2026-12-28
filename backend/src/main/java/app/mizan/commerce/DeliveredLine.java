package app.mizan.commerce;

import java.util.UUID;

/**
 * One line of a commerce business event (SPEC 4.3 {@code lines[...]}, {@code returnedLines[...]},
 * {@code newLines[...]}). The amounts are for the delivered quantity (for returned lines: the quantity collected back),
 * after any COD concession: {@code grossMinor = netMinor + vatMinor}, {@code costMinor} = standard unit cost x
 * {@code deliveredQty}. A refused line of a partial delivery has {@code deliveredQty 0} and zero amounts.
 *
 * @param orderLineId the order line; {@code null} for an exchange replacement whose SKU is not on the order
 * @param taxCode     the line's tax code, e.g. {@code EG-VAT-14}
 */
public record DeliveredLine(UUID orderLineId, String sku, int qty, int deliveredQty, long grossMinor, long netMinor,
        long vatMinor, String taxCode, long costMinor) {

    public DeliveredLine {
        if (sku == null || sku.isBlank()) {
            throw new IllegalArgumentException("sku is required");
        }
        if (qty <= 0 || deliveredQty < 0 || deliveredQty > qty) {
            throw new IllegalArgumentException(sku + ": deliveredQty " + deliveredQty + " outside 0.." + qty);
        }
        EventChecks.nonNegative(grossMinor, sku + " gross");
        EventChecks.split(grossMinor, netMinor, vatMinor, sku);
        EventChecks.nonNegative(costMinor, sku + " cost");
        if (taxCode == null || taxCode.isBlank()) {
            throw new IllegalArgumentException(sku + ": taxCode is required");
        }
        if (deliveredQty == 0 && (grossMinor != 0 || costMinor != 0)) {
            throw new IllegalArgumentException(sku + ": a refused line carries no amounts");
        }
    }

    /** True when every unit of the line was delivered. */
    public boolean fullyDelivered() {
        return deliveredQty == qty;
    }
}
