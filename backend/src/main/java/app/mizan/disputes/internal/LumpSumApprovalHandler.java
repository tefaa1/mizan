package app.mizan.disputes.internal;

import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.security.Permission;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** LUMP_SUM_ALLOCATION approvals (docs/spec/disputes.md 9.8). */
@Component
class LumpSumApprovalHandler implements ApprovalSubjectHandler {

    private final ClaimsService claims;

    LumpSumApprovalHandler(ClaimsService claims) {
        this.claims = claims;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.LUMP_SUM_ALLOCATION;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.CLAIMS_ACCEPT_REJECTION;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        if (decision == ApprovalDecision.APPROVE) {
            claims.lumpSumCheck(request);
        }
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        claims.lumpSumApproved(request);
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        claims.lumpSumRejected(request, reason);
    }
}
