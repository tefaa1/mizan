package app.mizan.banking.internal;

import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.security.Permission;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The MATCH approval subject (docs/spec/banking.md 8): checkers decide through the platform's approval endpoints; the
 * lease, the version and segregation of duties are checked here before the decision is stored.
 */
@Component
class MatchApprovalHandler implements ApprovalSubjectHandler {

    private final MatchingService matching;

    MatchApprovalHandler(MatchingService matching) {
        this.matching = matching;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.MATCH;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.MATCHES_APPROVE;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        matching.beforeDecision(request, deciderId, decision);
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        matching.approved(request, finalApproverId);
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        matching.rejected(request, deciderId, reason);
    }
}
