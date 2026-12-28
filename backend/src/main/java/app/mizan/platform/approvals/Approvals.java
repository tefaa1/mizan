package app.mizan.platform.approvals;

import java.util.Optional;
import java.util.UUID;

/**
 * Opens and tracks approval requests (SPEC 3.1, {@code approval_request}). The active policy of the entity and subject
 * type decides how many levels the amount needs and which permission each level requires; decisions arrive through
 * {@code POST /api/approval-requests/{id}/decisions} and reach the subject's {@link ApprovalSubjectHandler}. At most one
 * request per subject is PENDING. Every call joins the caller's transaction and is audited.
 *
 * <p>Implemented by the platform ({@code ApprovalService}, {@code ApprovalsIT}).
 */
public interface Approvals {

    /**
     * Opens a request for the subject, or auto-approves it when the policy allows (then
     * {@link ApprovalSubjectHandler#onApproved} runs in the same transaction).
     *
     * @throws app.mizan.platform.web.DomainException 409 {@code approval_pending} when the subject already has a
     *         PENDING request, 409 {@code no_active_policy} when the entity has no active policy for the subject type
     */
    ApprovalRef open(OpenApproval request);

    /**
     * Like {@link #open}, but never auto-approves, whatever the amount: for subjects a person made that always need a
     * checker (a manual match proposed by a human, PRODUCT 4.6), while only RULE proposals may use the ceiling.
     *
     * @throws app.mizan.platform.web.DomainException as {@link #open}
     */
    default ApprovalRef openForReview(OpenApproval request) {
        throw new UnsupportedOperationException("openForReview is not supported by " + getClass().getName());
    }

    /** Cancels a PENDING request (the subject changed or was withdrawn). */
    void cancel(UUID requestId, String reason);

    /** The PENDING request of a subject, if any. */
    Optional<ApprovalRequestView> findPending(String subjectType, UUID subjectId);

    /** r2a 6.4 Q2: PENDING requests whose next level is the LINE_MANAGER level of {@code managerUserId}. */
    default java.util.List<ApprovalRequestView> awaitingLineManager(UUID managerUserId) {
        return java.util.List.of();
    }
}
