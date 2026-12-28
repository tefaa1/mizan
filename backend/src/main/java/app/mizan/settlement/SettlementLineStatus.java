package app.mizan.settlement;

/**
 * Lifecycle of a settlement line ({@code settlement.v_settlement_line.status}). Allowed moves, enforced by a trigger
 * (MZ008 otherwise): HELD -> POSTED, HELD -> SUPERSEDED, POSTED -> SUPERSEDED.
 */
public enum SettlementLineStatus {

    /** The statement does not foot: audited, nothing posted, waiting for the finance manager's footing decision. */
    HELD,

    /** Included in a submitted RemittanceVerified or StatementRevised event. */
    POSTED,

    /** Replaced by a revision of the same statement (business key). */
    SUPERSEDED
}
