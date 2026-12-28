package app.mizan.platform.approvals;

/** State of an approval request ({@code approval_request.state}). */
public enum ApprovalState {
    PENDING,
    APPROVED,
    REJECTED,
    CANCELLED,
    /** r2a 7.6: a decider returned it for information (final; a resubmission opens a new request). */
    RETURNED
}
