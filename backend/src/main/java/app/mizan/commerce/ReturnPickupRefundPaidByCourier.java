package app.mizan.commerce;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code ReturnPickupRefundPaidByCourier} (key {@code ReturnPickupRefund:{shipmentId}}): the courier collected goods from
 * the customer and paid the refund out of its COD. Posts Dr SALES_RETURNS, OUTPUT_VAT, INVENTORY / Cr CASH_AT_COURIER
 * {@code refundGrossMinor} [{@code SHIPMENT:{awb}}] (a credit-side item), Cr COGS.
 *
 * <p>{@code pickedUpOn} is the date the courier completed the pickup (the RETURN_PICKUP shipment's final DELIVERED
 * event). Balance identity, checked here: {@code refundGrossMinor = sum(lines.grossMinor) > 0}. Members beyond SPEC 4.3:
 * {@code currency}, {@code orderId}, {@code relatedShipmentId}.
 */
public record ReturnPickupRefundPaidByCourier(UUID shipmentId, String awb, UUID providerPartyId, LocalDate pickedUpOn,
        long refundGrossMinor, List<DeliveredLine> lines, String currency, UUID orderId, UUID relatedShipmentId)
        implements CommerceEvent {

    public ReturnPickupRefundPaidByCourier {
        EventChecks.required(shipmentId, "shipmentId");
        EventChecks.awb(awb);
        EventChecks.required(providerPartyId, "providerPartyId");
        EventChecks.required(pickedUpOn, "pickedUpOn");
        EventChecks.currency(currency);
        EventChecks.required(orderId, "orderId");
        lines = List.copyOf(lines);
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("ReturnPickupRefundPaidByCourier needs the returned lines");
        }
        if (refundGrossMinor <= 0 || refundGrossMinor != EventChecks.gross(lines)) {
            throw new IllegalArgumentException("refundGrossMinor " + refundGrossMinor + " must be positive and equal "
                    + "the returned lines' gross " + EventChecks.gross(lines));
        }
    }

    @Override
    public String eventType() {
        return CommerceEvents.RETURN_PICKUP_REFUND_PAID_BY_COURIER;
    }

    @Override
    public LocalDate documentDate() {
        return pickedUpOn;
    }
}
