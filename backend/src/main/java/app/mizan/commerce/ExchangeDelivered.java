package app.mizan.commerce;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code ExchangeDelivered} (key {@code ExchangeDelivered:{shipmentId}}): the courier delivered a replacement and took
 * the original back, collecting the price difference. Posts Dr CASH_AT_COURIER {@code codNetMinor} [{@code SHIPMENT:{awb}}],
 * Dr SALES_RETURNS + OUTPUT_VAT (returned), Dr INVENTORY (returned cost) / Cr SALES + OUTPUT_VAT (new), Cr COGS (returned
 * cost); Dr COGS / Cr INVENTORY (new cost).
 *
 * <p>Balance identity, checked here: {@code codNetMinor + sum(returnedLines.grossMinor) = sum(newLines.grossMinor)},
 * {@code codNetMinor >= 0} (a cheaper replacement is a customer refund, R2). Members beyond SPEC 4.3: {@code currency},
 * {@code orderId}, {@code relatedShipmentId} (the forward shipment, when known).
 */
public record ExchangeDelivered(UUID shipmentId, String awb, UUID providerPartyId, LocalDate deliveredOn,
        long codNetMinor, List<DeliveredLine> returnedLines, List<DeliveredLine> newLines, String currency,
        UUID orderId, UUID relatedShipmentId) implements CommerceEvent {

    public ExchangeDelivered {
        EventChecks.required(shipmentId, "shipmentId");
        EventChecks.awb(awb);
        EventChecks.required(providerPartyId, "providerPartyId");
        EventChecks.required(deliveredOn, "deliveredOn");
        EventChecks.currency(currency);
        EventChecks.required(orderId, "orderId");
        returnedLines = List.copyOf(returnedLines);
        newLines = List.copyOf(newLines);
        if (returnedLines.isEmpty() || newLines.isEmpty()) {
            throw new IllegalArgumentException("ExchangeDelivered needs returned and new lines");
        }
        EventChecks.nonNegative(codNetMinor, "codNetMinor");
        if (codNetMinor + EventChecks.gross(returnedLines) != EventChecks.gross(newLines)) {
            throw new IllegalArgumentException("ExchangeDelivered does not balance: cod " + codNetMinor + " + returned "
                    + EventChecks.gross(returnedLines) + " != new " + EventChecks.gross(newLines));
        }
    }

    @Override
    public String eventType() {
        return CommerceEvents.EXCHANGE_DELIVERED;
    }

    @Override
    public LocalDate documentDate() {
        return deliveredOn;
    }
}
