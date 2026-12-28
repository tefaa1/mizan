package app.mizan.disputes;

/**
 * The provider's decision on a claim line ({@code disputes.claim_line.decision}), from the courier response file
 * (column Decision), a manual entry or an approved lump sum.
 */
public enum ClaimLineDecision {

    /** The whole amount claimed is accepted. */
    ACCEPTED,

    /** Nothing is accepted (a reason code says why, e.g. {@code RTS-CONFIRMED}). */
    REJECTED,

    /** Part of the amount claimed is accepted. */
    PARTIAL
}
