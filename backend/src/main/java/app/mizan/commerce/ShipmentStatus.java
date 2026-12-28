package app.mizan.commerce;

/**
 * Physical status of a shipment ({@code commerce.v_shipment.status}), driven by the courier feed. Transitions and guards:
 * {@code docs/spec/commerce.md} section 6.1.
 */
public enum ShipmentStatus {

    /** The store created a fulfillment with this AWB; the courier has not picked it up. */
    CREATED,

    IN_TRANSIT,

    OUT_FOR_DELIVERY,

    /** Delivered in full; for EXCHANGE, RETURN_PICKUP and CASH_COLLECTION: the service was completed. */
    DELIVERED,

    /** Some lines (or units) refused at the door; delivered quantities are kept per line. */
    PARTIALLY_DELIVERED,

    /** Back at the merchant: refused or unreachable; no revenue (a refusal fee may have been collected). */
    RETURNED,

    LOST,

    /** The order was cancelled before pickup. */
    CANCELLED;

    /** A final status ends the courier journey of the parcel; the business event of the shipment is decided by it. */
    public boolean isFinal() {
        return this == DELIVERED || this == PARTIALLY_DELIVERED || this == RETURNED;
    }

    /** No further courier event can change a terminal status (a later contradiction is recorded, not applied). */
    public boolean isTerminal() {
        return isFinal() || this == LOST || this == CANCELLED;
    }
}
