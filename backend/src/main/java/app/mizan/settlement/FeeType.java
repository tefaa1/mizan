package app.mizan.settlement;

/**
 * Fee types of a remittance line (SPEC 4.3). Each maps to a COURIER_FEES_* account in the EG posting ruleset; all
 * amounts are net of VAT, the VAT on them is carried separately.
 */
public enum FeeType {

    /** Delivery fee by zone and weight band (includes the extra-kilogram charge above the largest band). */
    DELIVERY,

    /** Percentage COD collection fee on the collected COD, clamped to the contract's minimum and maximum. */
    COD_COLLECTION,

    /** Return-to-origin fee (unreachable, partial delivery, exchange, return pickup). */
    RETURN,

    /** Fee charged to the merchant when the customer refuses the parcel. */
    REFUSAL,

    /** Separate weight surcharge of layouts that print one; audited together with {@link #DELIVERY}. */
    WEIGHT_SURCHARGE,

    /** Anything else; in R1 the aggregator's per-parcel fee. */
    OTHER
}
