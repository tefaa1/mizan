package app.mizan.commerce.refunds;

import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.security.Permission;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** REFUND decisions (docs/spec/r2a.md 7.5): the final approval submits {@code RefundApproved}; a rejection cancels. */
@Component
class RefundApprovalHandler implements ApprovalSubjectHandler {

    private final RefundService refunds;

    RefundApprovalHandler(RefundService refunds) {
        this.refunds = refunds;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.REFUND;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.REFUNDS_APPROVE;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        refunds.checkPendingDecision(request.subjectId());
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        refunds.approved(request.subjectId(), finalApproverId);
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        refunds.rejected(request.subjectId(), deciderId, reason);
    }
}
