package app.mizan.platform.approvals;

/** A decider's verdict on one level of an approval request ({@code approval_decision.decision}). */
public enum ApprovalDecision {
    APPROVE,
    REJECT,
    /** r2a 7.6: return for information; the request ends RETURNED and the subject moves back. */
    RETURN
}
