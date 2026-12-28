package app.mizan.intake;

/**
 * A parcel's status as a remittance statement reports it, mapped from the provider's own words by the template's value
 * map (e.g. {@code تم التسليم} or {@code Delivered} -> DELIVERED). Why a RETURNED parcel came back is
 * {@link RemittanceLine#returnReason()}.
 */
public enum RemittanceStatus {
    DELIVERED,
    PARTIALLY_DELIVERED,
    /** Returned to the merchant; the reason, when known, is {@link ReturnReason}. */
    RETURNED,
    /** Exchange: a replacement delivered and the original picked up. */
    EXCHANGE,
    /** Return pickup from the customer. */
    RETURN_PICKUP,
    /** Cash collection without goods. */
    CASH_COLLECTION,
    /** Lost by the courier. */
    LOST
}
