package app.mizan.commerce;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code OrderDelivered} (key {@code OrderDelivered:{shipmentId}}): a FORWARD shipment delivered in full. Posts
 * Dr CASH_AT_COURIER {@code codFinalMinor} [{@code SHIPMENT:{awb}}] (and Dr CUSTOMER_DEPOSITS
 * {@code depositAppliedMinor}) / Cr SALES lines net, Cr SHIPPING_INCOME, Cr OUTPUT_VAT; Dr COGS / Cr INVENTORY (sum of
 * {@code costMinor}).
 *
 * <p>Balance identity, checked here: {@code codFinalMinor + depositAppliedMinor = sum(lines.grossMinor) +
 * shippingGrossMinor}. {@code codFinalMinor} is what the courier owes for the delivery: the expected COD (last value at
 * or before out-for-delivery), not the amount the courier reports as collected, so an unexplained short collection stays
 * open on the item. Members beyond SPEC 4.3: {@code currency}, {@code depositAppliedMinor} (a deposit collected earlier by
 * a CASH_COLLECTION shipment or prepaid; 0 in the R1 world), {@code shippingTaxCode}.
 */
public record OrderDelivered(UUID shipmentId, String awb, UUID orderId, String orderNumber, UUID providerPartyId,
        LocalDate deliveredOn, long codFinalMinor, List<DeliveredLine> lines, long shippingGrossMinor,
        long shippingNetMinor, long shippingVatMinor, String currency, long depositAppliedMinor,
        String shippingTaxCode, long prepaidMinor, String paymentMethod, String channel) implements CommerceEvent {

    /** The R1 shape: a COD order of the Shopify channel (R2c defaults, r2c 4.5). */
    public OrderDelivered(UUID shipmentId, String awb, UUID orderId, String orderNumber, UUID providerPartyId,
            LocalDate deliveredOn, long codFinalMinor, List<DeliveredLine> lines, long shippingGrossMinor,
            long shippingNetMinor, long shippingVatMinor, String currency, long depositAppliedMinor,
            String shippingTaxCode) {
        this(shipmentId, awb, orderId, orderNumber, providerPartyId, deliveredOn, codFinalMinor, lines,
                shippingGrossMinor, shippingNetMinor, shippingVatMinor, currency, depositAppliedMinor, shippingTaxCode,
                0, "COD", "SHOPIFY");
    }

    public OrderDelivered {
        EventChecks.required(shipmentId, "shipmentId");
        EventChecks.awb(awb);
        EventChecks.required(orderId, "orderId");
        EventChecks.required(orderNumber, "orderNumber");
        EventChecks.required(providerPartyId, "providerPartyId");
        EventChecks.required(deliveredOn, "deliveredOn");
        EventChecks.currency(currency);
        lines = List.copyOf(lines);
        if (lines.isEmpty() || !lines.stream().allMatch(DeliveredLine::fullyDelivered)) {
            throw new IllegalArgumentException("OrderDelivered needs lines, all delivered in full");
        }
        EventChecks.nonNegative(codFinalMinor, "codFinalMinor");
        EventChecks.nonNegative(depositAppliedMinor, "depositAppliedMinor");
        EventChecks.nonNegative(prepaidMinor, "prepaidMinor");
        paymentMethod = paymentMethod == null ? "COD" : paymentMethod;
        channel = channel == null ? "SHOPIFY" : channel;
        EventChecks.nonNegative(shippingGrossMinor, "shippingGrossMinor");
        EventChecks.split(shippingGrossMinor, shippingNetMinor, shippingVatMinor, "shipping");
        if (codFinalMinor + depositAppliedMinor + prepaidMinor != EventChecks.gross(lines) + shippingGrossMinor) {
            throw new IllegalArgumentException("OrderDelivered does not balance: cod " + codFinalMinor + " + deposit "
                    + depositAppliedMinor + " != lines " + EventChecks.gross(lines) + " + shipping "
                    + shippingGrossMinor);
        }
    }

    @Override
    public String eventType() {
        return CommerceEvents.ORDER_DELIVERED;
    }

    @Override
    public LocalDate documentDate() {
        return deliveredOn;
    }
}
