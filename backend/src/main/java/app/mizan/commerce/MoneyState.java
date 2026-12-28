package app.mizan.commerce;

/**
 * Where the money of a shipment stands ({@code commerce.v_shipment.money_state}). A projection from the physical status,
 * the shipment's Cash-at-courier open item ({@code ledger.v_open_item}) and its exceptions ({@code disputes.v_exception});
 * nobody edits it. Precedence and guards: {@code docs/spec/commerce.md} section 6.3.
 */
public enum MoneyState {

    /** Fulfillment created, not picked up yet. */
    AWAITING_PICKUP,

    /** With the courier (in transit or out for delivery). */
    IN_TRANSIT,

    /** Delivered; the Cash-at-courier item is open and not yet overdue. */
    DELIVERED,

    /** Partially delivered; the item for the delivered part is open. */
    PARTIALLY_DELIVERED,

    /** An open COD exception (delivered but not remitted beyond the provider's P90 lag plus grace, or short). */
    OVERDUE,

    /** The item was cleared by a verified remittance statement. */
    REMITTED,

    /** The remittance that cleared the item was matched to a bank credit (its in-transit item cleared). */
    BANKED,

    /** Back at the merchant with fees or a refusal fee still to settle. */
    RETURNED,

    /** Nothing is open in the books and no money movement is expected (returned and settled, or settled before go-live). */
    CLOSED,

    /** Lost by the courier, not yet claimed. */
    LOST,

    /** An exception of the shipment is in a claim. */
    CLAIMED,

    /** The claim was recovered. */
    RECOVERED,

    /** The exposure was written off. */
    WRITTEN_OFF,

    /** The claim window passed without recovery. */
    EXPIRED,

    /** The order was cancelled before pickup. */
    CANCELLED
}
