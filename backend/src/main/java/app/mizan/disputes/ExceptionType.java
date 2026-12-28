package app.mizan.disputes;

/**
 * What an exception is about ({@code disputes.exception_item.type}, PRODUCT 4.3). The producer of each type is named
 * below; disputes derives the claimable amount (liability rule) and the deadline (claim window) for the type from
 * {@code settlement.v_contract_terms}.
 */
public enum ExceptionType {

    /** Delivered, and its Cash-at-courier item is older than the courier's P90 lag plus grace (disputes detector). */
    DELIVERED_NOT_REMITTED,

    /** Collected COD below the last expected COD before out-for-delivery, unexplained (settlement). */
    SHORT_COLLECTION,

    /** A charged fee above the expected fee beyond the contract tolerance; exposure = net + VAT (settlement). */
    FEE_OVERCHARGE,

    /** The statement's status disagrees with the courier feed, e.g. a return charged as a delivery (settlement). */
    STATUS_CONFLICT,

    /** The same AWB and fee type charged twice, or the same AWB's COD credited twice (settlement). */
    DUPLICATE_CHARGE,

    /** The billed weight band is above the declared band, beyond tolerance (settlement). */
    WEIGHT_BAND_DISPUTE,

    /** The bank credit is below the statement net, beyond tolerance (banking). */
    SHORT_REMITTANCE,

    /** The statement's footer disagrees with its verified lines (settlement). */
    STATEMENT_DOES_NOT_FOOT,

    /** No status for N business days after pickup (disputes detector). */
    LOST_PARCEL,

    /** A statement line whose AWB matches no shipment and no go-live open item (settlement, PRODUCT 4.1). */
    UNKNOWN_SHIPMENT,

    /** A gap in bank statement balance continuity (banking, SPEC 5.6); for triage, rarely claimable. */
    STATEMENT_GAP,

    /** R2b: a provider's fee invoice differs from the sum of fees on its statements for the period. */
    FEE_INVOICE_MISMATCH,

    /** R2c: a payout fee differs from the contract rate. */
    GATEWAY_FEE_MISMATCH,

    /** R2c: a chargeback notice arrived. */
    CHARGEBACK
}
