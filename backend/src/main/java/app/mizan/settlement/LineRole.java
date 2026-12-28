package app.mizan.settlement;

/** What a statement line is ({@code settlement.v_settlement_line.line_role}). */
public enum LineRole {

    /** A parcel line with an AWB: matched, fee-audited and COD-checked. */
    PARCEL,

    /** A statement adjustment: a claim credit, or the offset of an earlier negative net. */
    ADJUSTMENT,

    /** Any other line (account fees and the like); posted as an adjustment of kind OTHER. */
    OTHER
}
