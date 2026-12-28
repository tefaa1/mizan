package app.mizan.disputes;

/**
 * State of a claim ({@code disputes.claim.state}, PRODUCT 4.3): {@code DRAFT -> SUBMITTED -> ACKNOWLEDGED -> RESPONDED
 * -> SETTLED -> CLOSED}, {@code RESPONDED <-> NEGOTIATING}, {@code SUBMITTED | ACKNOWLEDGED -> ESCALATED -> ACKNOWLEDGED
 * | RESPONDED}, and any state before SETTLED {@code -> WITHDRAWN}. Guards: docs/spec/disputes.md section 7.
 */
public enum ClaimState {

    /** Being prepared; lines can still leave it. */
    DRAFT,

    /** The evidence pack is frozen and the e-mail queued in the outbox. */
    SUBMITTED,

    /** The provider confirmed receipt (date and reference recorded). */
    ACKNOWLEDGED,

    /** At least one line has the provider's decision. */
    RESPONDED,

    /** The merchant contested a decision and awaits a revised response. */
    NEGOTIATING,

    /** The contract's response time passed without a response. */
    ESCALATED,

    /** Every line is decided and every accepted amount is recovered. */
    SETTLED,

    /** Every line is closable (terminal). */
    CLOSED,

    /** Withdrawn before settlement; its exceptions are free again (terminal). */
    WITHDRAWN;

    /** True while the claim can still move to WITHDRAWN ("any state before SETTLED"). */
    public boolean withdrawable() {
        return this != SETTLED && this != CLOSED && this != WITHDRAWN;
    }
}
