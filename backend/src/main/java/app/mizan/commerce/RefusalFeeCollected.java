package app.mizan.commerce;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code RefusalFeeCollected} (key {@code RefusalFeeCollected:{shipmentId}}): a returned parcel whose courier collected a
 * refusal fee from the customer at the door. Posts Dr CASH_AT_COURIER {@code feeGrossMinor} [{@code SHIPMENT:{awb}}] /
 * Cr REFUSAL_FEE_INCOME {@code feeNetMinor}, Cr OUTPUT_VAT {@code feeVatMinor}. Members beyond SPEC 4.3:
 * {@code currency}, {@code taxCode}, {@code orderId}.
 */
public record RefusalFeeCollected(UUID shipmentId, String awb, UUID providerPartyId, LocalDate collectedOn,
        long feeGrossMinor, long feeNetMinor, long feeVatMinor, String currency, String taxCode, UUID orderId)
        implements CommerceEvent {

    public RefusalFeeCollected {
        EventChecks.required(shipmentId, "shipmentId");
        EventChecks.awb(awb);
        EventChecks.required(providerPartyId, "providerPartyId");
        EventChecks.required(collectedOn, "collectedOn");
        EventChecks.currency(currency);
        EventChecks.required(taxCode, "taxCode");
        EventChecks.required(orderId, "orderId");
        if (feeGrossMinor <= 0) {
            throw new IllegalArgumentException("feeGrossMinor must be positive: " + feeGrossMinor);
        }
        EventChecks.split(feeGrossMinor, feeNetMinor, feeVatMinor, "refusal fee");
    }

    @Override
    public String eventType() {
        return CommerceEvents.REFUSAL_FEE_COLLECTED;
    }

    @Override
    public LocalDate documentDate() {
        return collectedOn;
    }
}
