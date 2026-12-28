package app.mizan.banking;

/**
 * How a match group was found ({@code banking.match_group.strategy}). The engine strategies run in this order; the
 * first one that finds a solution decides (one solution: unique, two or more: ambiguous).
 */
public enum MatchStrategyKind {
    /** A reference token of the line equals the reference part of an open-item key. */
    EXACT_REFERENCE,
    /** The same after ArabicText.normalizeForMatch (digits, separators, case). */
    NORMALIZED_REFERENCE,
    /** One open item of the same amount (within tolerance) inside the business-day window. */
    AMOUNT_DATE,
    /** Several open items of one party summing to the line (meet-in-the-middle, capped and time-boxed). */
    SUBSET_SUM,
    /** Many-to-many: payouts netted with payables, split transfers, fee-netted receipts. */
    FEE_NETTED,
    /** A maker's own proposal. */
    MANUAL,
    /** An AI suggestion accepted by a maker (R3). */
    AI_SUGGESTION;

    /** True for the strategies of the matching engine (actor RULE). */
    public boolean isEngine() {
        return this != MANUAL && this != AI_SUGGESTION;
    }
}
