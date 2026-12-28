package app.mizan.platform.approvals;

import app.mizan.platform.security.Permission;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * The module that owns a subject type reacts to its approval decisions. One Spring bean per subject type; the platform
 * injects them as a list and calls them inside the decision's transaction (a failure rolls the decision back).
 */
public interface ApprovalSubjectHandler {

    /** One of {@link ApprovalSubjectTypes}. */
    String subjectType();

    /** The permission a decider needs when the policy's level names none. */
    Permission defaultPermission();

    /**
     * Last check before a decision is stored, e.g. that the match group's review lease belongs to the decider or that
     * the decider is not the template author. Throw a {@code DomainException} to refuse.
     */
    default void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
    }

    /** The last required level approved (or the policy auto-approved): apply the subject's change. */
    void onApproved(ApprovalRequestView request, UUID finalApproverId);

    /** A decider rejected the request: return the subject to its previous state. */
    void onRejected(ApprovalRequestView request, UUID deciderId, String reason);

    /**
     * r2a 7.6: a decider returned the request for information (state RETURNED, final); the subject moves back so its
     * maker can resubmit (a new request). Same transaction as the decision. Default: nothing.
     */
    /**
     * r2a 7.4: a level other than the last was approved (e.g. the VERIFY level of a BANK_ACCOUNT request, with its
     * evidence). Same transaction. Default: nothing.
     */
    default void onLevelApproved(ApprovalRequestView request, UUID deciderId, int level, JsonNode evidence) {
    }

    default void onReturned(ApprovalRequestView request, UUID deciderId, String reason) {
    }
}
