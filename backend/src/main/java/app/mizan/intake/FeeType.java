package app.mizan.intake;

/** Fee types a remittance line can charge (R1, SPEC 5.5); settlement audits each against the rate card. */
public enum FeeType {
    DELIVERY,
    COD_COLLECTION,
    RETURN,
    REFUSAL,
    WEIGHT_SURCHARGE,
    /** Anything else, e.g. an aggregator's own fee. */
    OTHER
}
