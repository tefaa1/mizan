package app.mizan.commerce;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code CashCollected} (key {@code CashCollected:{shipmentId}}): a CASH_COLLECTION shipment, the courier collected a
 * deposit without goods. Posts Dr CASH_AT_COURIER {@code amountMinor} [{@code SHIPMENT:{awb}}] / Cr CUSTOMER_DEPOSITS; the
 * later delivery of the order applies the deposit ({@link OrderDelivered#depositAppliedMinor()}). Members beyond SPEC
 * 4.3: {@code currency}, {@code providerPartyId} (the party of the open item).
 */
public record CashCollected(UUID shipmentId, String awb, UUID orderId, LocalDate collectedOn, long amountMinor,
        String currency, UUID providerPartyId) implements CommerceEvent {

    public CashCollected {
        EventChecks.required(shipmentId, "shipmentId");
        EventChecks.awb(awb);
        EventChecks.required(orderId, "orderId");
        EventChecks.required(collectedOn, "collectedOn");
        EventChecks.currency(currency);
        EventChecks.required(providerPartyId, "providerPartyId");
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("amountMinor must be positive: " + amountMinor);
        }
    }

    @Override
    public String eventType() {
        return CommerceEvents.CASH_COLLECTED;
    }

    @Override
    public LocalDate documentDate() {
        return collectedOn;
    }
}
