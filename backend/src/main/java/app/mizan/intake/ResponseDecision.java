package app.mizan.intake;

/** A courier's decision on one claimed AWB (kind COURIER_RESPONSE). */
public enum ResponseDecision {
    /** Accepted in full: accepted amount = claimed amount. */
    ACCEPTED,
    /** Rejected: accepted amount = 0, with a reason code. */
    REJECTED,
    /** Accepted in part: 0 < accepted amount < claimed amount. */
    PARTIAL
}
