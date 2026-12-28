package app.mizan.disputes;

/**
 * State of an exception ({@code disputes.exception_item.state}, PRODUCT 4.3):
 * {@code OPEN -> IN_CLAIM -> ACCEPTED | REJECTED | PARTIAL -> RECOVERED | WRITE_OFF_REQUESTED -> WRITTEN_OFF};
 * {@code OPEN | IN_CLAIM -> EXPIRED -> WRITE_OFF_REQUESTED}; {@code OPEN -> DISMISSED}. The full transition table with
 * guards is docs/spec/disputes.md section 6.
 */
public enum ExceptionState {

    /** Raised, not in a claim. */
    OPEN,

    /** Held by a claim and awaiting the provider's decision. */
    IN_CLAIM,

    /** The provider accepted the whole amount claimed. */
    ACCEPTED,

    /** The provider rejected the line. */
    REJECTED,

    /** The provider accepted part of the amount claimed. */
    PARTIAL,

    /** The accepted amount is recovered and nothing is left to pursue on the line. */
    RECOVERED,

    /** A write-off approval is pending. */
    WRITE_OFF_REQUESTED,

    /** The write-off was approved and posted (terminal). */
    WRITTEN_OFF,

    /** The claim window passed before the exception was sent in a claim (OPEN, or held by a DRAFT claim). */
    EXPIRED,

    /** An analyst dismissed it with a reason (terminal). */
    DISMISSED;

    /** True when a claim holding the line may close (PRODUCT 4.3; REJECTED also needs the rejection accepted). */
    public boolean closable() {
        return this == RECOVERED || this == WRITTEN_OFF || this == EXPIRED;
    }
}
