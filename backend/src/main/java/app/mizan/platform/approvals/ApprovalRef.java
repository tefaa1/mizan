package app.mizan.platform.approvals;

import java.util.UUID;

/**
 * The approval request that {@link Approvals#open} created.
 *
 * @param requestId      {@code approval_request.id}
 * @param state          PENDING, or APPROVED when the policy auto-approved it (amount at or below its ceiling)
 * @param requiredLevels decision levels the amount needs (0 when auto-approved)
 */
public record ApprovalRef(UUID requestId, ApprovalState state, int requiredLevels) {

    public boolean isAutoApproved() {
        return state == ApprovalState.APPROVED && requiredLevels == 0;
    }
}
