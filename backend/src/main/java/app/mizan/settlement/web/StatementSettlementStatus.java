package app.mizan.settlement.web;

/** Settlement status of a whole statement, derived from its lines. */
public enum StatementSettlementStatus {

    /** Published, not settled yet (the job has not run). */
    PENDING,

    /** Does not foot: lines audited and HELD, nothing posted. */
    HELD,

    /** Lines POSTED. */
    POSTED,

    /** Replaced by a revision. */
    SUPERSEDED
}
