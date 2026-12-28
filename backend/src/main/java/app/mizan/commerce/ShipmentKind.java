package app.mizan.commerce;

/** What a courier shipment does ({@code commerce.v_shipment.kind}); the courier feed is authoritative. */
public enum ShipmentKind {

    /** Goods of the order to the customer, collecting the COD. */
    FORWARD,

    /** A replacement to the customer and the original back, collecting the price difference (never negative). */
    EXCHANGE,

    /** The courier collects goods from the customer and pays the refund out of its COD (negative COD). */
    RETURN_PICKUP,

    /** The courier collects cash only (a deposit) without goods; it has no lines. */
    CASH_COLLECTION
}
