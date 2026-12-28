package app.mizan.settlement;

/**
 * Exception types settlement raises through {@code disputes.raise-exceptions} (PRODUCT 4.3, SPEC 5.5). The first six
 * appear in {@code settlement.v_settlement_line.exception_types}; {@link #STATEMENT_DOES_NOT_FOOT} belongs to the
 * statement, not to a line. Disputes owns the exception lifecycle; these names are the shared vocabulary.
 */
public enum SettlementExceptionType {

    /** A charged fee exceeds the contract fee by more than the tolerance. */
    FEE_OVERCHARGE,

    /** No shipment and no go-live item matches the line. */
    UNKNOWN_SHIPMENT,

    /** The status printed on the statement contradicts the final status of the commerce feed. */
    STATUS_CONFLICT,

    /** The collected COD is below the explained expected COD by more than the tolerance. */
    SHORT_COLLECTION,

    /** The same AWB and fee type charged twice, or the same AWB's COD credited twice, across statements. */
    DUPLICATE_CHARGE,

    /** The billed weight band is above the declared band, beyond tolerance. */
    WEIGHT_BAND_DISPUTE,

    /** A payout charged another fee than the gateway contract (r2c 4.3). */
    GATEWAY_FEE_MISMATCH,

    /** A payout line takes a disputed card payment back (r2c 4.3). */
    CHARGEBACK,

    /** A provider statement is missing between two others (r2c 4). */
    STATEMENT_GAP,

    /** The statement's footer disagrees with its verified lines. */
    STATEMENT_DOES_NOT_FOOT;

    /** True for the types recorded on a settlement line. */
    public boolean isLineLevel() {
        return this != STATEMENT_DOES_NOT_FOOT;
    }
}
