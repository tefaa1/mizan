package app.mizan.profitability.internal;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Inputs and outputs of the order margin computation (docs/spec/r2c.md 5.1). Plain data, no database. */
final class MarginModel {

    private MarginModel() {
    }

    /** One commerce order with everything 5.1 step 3 reads. */
    record OrderInput(UUID orderId, String orderNumber, String channel, String paymentMethod,
            String paymentInstrument, String region, LocalDate orderedOn, String status, String currency,
            long shippingNetMinor, boolean referenceOnly, List<Line> lines, List<Shipment> shipments,
            List<Payment> payments, List<Event> events, List<Charge> charges, AdShare adShare) {
    }

    /** {@code unitCostMinor} = {@code commerce.fn_unit_cost} on the order date (null when none). */
    record Line(UUID id, int lineNo, String sku, int qty, long grossMinor, long netMinor, Long unitCostMinor) {
    }

    /** A shipment of the order; {@code estimates} = {@code settlement.fn_estimate_fees} for its outcome. */
    record Shipment(UUID id, String awb, String kind, String status, UUID providerPartyId, UUID carrierPartyId,
            LocalDate pickedUpOn, LocalDate deliveredOn, LocalDate returnedOn, LocalDate lostOn, List<Fee> estimates) {
    }

    /** A payment transaction; {@code estimates} = the gateway fee estimate (CAPTURE only). */
    record Payment(String kind, String transactionRef, UUID providerPartyId, long amountMinor, LocalDate occurredOn,
            List<Fee> estimates) {
    }

    record Fee(String feeType, long netMinor) {
    }

    /** A posted business event of the order ({@code ledger.v_business_event}, status POSTED). */
    record Event(String eventType, String eventKey, JsonNode payload) {
    }

    /** A row of {@code settlement.v_order_charge}. */
    record Charge(UUID statementLineId, String statementKey, String providerKind, String lineKind, String awb,
            String transactionRef, String orderRef, String sku, Integer qty, String feeType, Long netMinor,
            Long costMinor, Long amountMinor) {
    }

    /** The order's share of its day's ad spend (5.2); zero when none. */
    record AdShare(long amountMinor, List<Source> sources) {

        static final AdShare NONE = new AdShare(0, List.of());
    }

    record Source(String type, String ref, long amountMinor) {
    }

    /** One {@code profit.order_margin} row (without id and computed_at). */
    record Row(String orderKey, UUID orderId, String orderNumber, String lineKey, String sku, String component,
            String provenance, long amountMinor, String currency, String channel, UUID providerPartyId,
            UUID carrierPartyId, String paymentMethod, String paymentClass, String region, String outcome,
            LocalDate orderDate, LocalDate outcomeDate, int qty, int deliveredQty, List<Source> sources) {
    }
}
