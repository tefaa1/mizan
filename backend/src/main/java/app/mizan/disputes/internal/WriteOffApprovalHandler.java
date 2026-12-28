package app.mizan.disputes.internal;

import app.mizan.disputes.ExceptionState;
import app.mizan.disputes.internal.Rows.ExceptionRow;
import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.security.Permission;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** WRITE_OFF approvals (docs/spec/disputes.md 9.10): approved = WRITTEN_OFF + WriteOffApproved, rejected = prior state. */
@Component
class WriteOffApprovalHandler implements ApprovalSubjectHandler {

    private final DisputesStore store;
    private final ExceptionsService exceptions;

    WriteOffApprovalHandler(DisputesStore store, ExceptionsService exceptions) {
        this.store = store;
        this.exceptions = exceptions;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.WRITE_OFF;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.WRITEOFFS_APPROVE;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        ExceptionRow e = store.exception(request.subjectId(), false).orElse(null);
        if (e == null || e.state() != ExceptionState.WRITE_OFF_REQUESTED
                || !ExceptionsService.sameApproval(e, request)) {
            throw Support.conflict("stale_subject", "The exception changed since the write-off was requested.",
                    Map.of("subjectId", request.subjectId().toString()));
        }
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        exceptions.writeOffApproved(request);
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        exceptions.writeOffRejected(request, reason);
    }
}
