package app.mizan.disputes;

/** State of a recovery ({@code disputes.recovery.state}). */
public enum RecoveryState {

    /** A lump sum awaiting its LUMP_SUM_ALLOCATION approval; nothing allocated yet. */
    PENDING_APPROVAL,

    /** Allocated to the claim's lines and the ClaimRecovered event submitted (any remainder stays unallocated). */
    ALLOCATED,

    /** A lump sum whose approval was rejected; nothing allocated. */
    REJECTED
}
