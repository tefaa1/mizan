package app.mizan.commerce;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code PartialDelivery} (key {@code PartialDelivery:{shipmentId}}): a FORWARD shipment of which some lines or units
 * were refused at the door. Same members and posting as {@link OrderDelivered} for the delivered part; refused lines
 * carry {@code deliveredQty 0} and zero amounts, at least one line has {@code deliveredQty < qty}. The courier collected
 * the delivered lines plus the full shipping charge.
 *
 * <p>Balance identity, checked here: {@code codFinalMinor + depositAppliedMinor = sum(lines.grossMinor) +
 * shippingGrossMinor}.
 */
public record PartialDelivery(UUID shipmentId, String awb, UUID orderId, String orderNumber, UUID providerPartyId,
        LocalDate deliveredOn, long codFinalMinor, List<DeliveredLine> lines, long shippingGrossMinor,
        long shippingNetMinor, long shippingVatMinor, String currency, long depositAppliedMinor,
        String shippingTaxCode, long prepaidMinor, String paymentMethod, String channel) implements CommerceEvent {

    /** The R1 shape: a COD order of the Shopify channel (R2c defaults, r2c 4.5). */
    public PartialDelivery(UUID shipmentId, String awb, UUID orderId, String orderNumber, UUID providerPartyId,
            LocalDate deliveredOn, long codFinalMinor, List<DeliveredLine> lines, long shippingGrossMinor,
            long shippingNetMinor, long shippingVatMinor, String currency, long depositAppliedMinor,
            String shippingTaxCode) {
        this(shipmentId, awb, orderId, orderNumber, providerPartyId, deliveredOn, codFinalMinor, lines,
                shippingGrossMinor, shippingNetMinor, shippingVatMinor, currency, depositAppliedMinor, shippingTaxCode,
                0, "COD", "SHOPIFY");
    }

    public PartialDelivery {
        EventChecks.required(shipmentId, "shipmentId");
        EventChecks.awb(awb);
        EventChecks.required(orderId, "orderId");
        EventChecks.required(orderNumber, "orderNumber");
        EventChecks.required(providerPartyId, "providerPartyId");
        EventChecks.required(deliveredOn, "deliveredOn");
        EventChecks.currency(currency);
        lines = List.copyOf(lines);
        if (lines.stream().allMatch(DeliveredLine::fullyDelivered)) {
            throw new IllegalArgumentException("PartialDelivery needs a line with deliveredQty < qty");
        }
        if (lines.stream().noneMatch(line -> line.deliveredQty() > 0)) {
            throw new IllegalArgumentException("PartialDelivery needs a delivered line (a full refusal is RETURNED)");
        }
        EventChecks.nonNegative(codFinalMinor, "codFinalMinor");
        EventChecks.nonNegative(depositAppliedMinor, "depositAppliedMinor");
        EventChecks.nonNegative(prepaidMinor, "prepaidMinor");
        paymentMethod = paymentMethod == null ? "COD" : paymentMethod;
        channel = channel == null ? "SHOPIFY" : channel;
        EventChecks.nonNegative(shippingGrossMinor, "shippingGrossMinor");
        EventChecks.split(shippingGrossMinor, shippingNetMinor, shippingVatMinor, "shipping");
        if (codFinalMinor + depositAppliedMinor + prepaidMinor != EventChecks.gross(lines) + shippingGrossMinor) {
            throw new IllegalArgumentException("PartialDelivery does not balance: cod " + codFinalMinor + " + deposit "
                    + depositAppliedMinor + " != lines " + EventChecks.gross(lines) + " + shipping "
                    + shippingGrossMinor);
        }
    }

    @Override
    public String eventType() {
        return CommerceEvents.PARTIAL_DELIVERY;
    }

    @Override
    public LocalDate documentDate() {
        return deliveredOn;
    }
}
