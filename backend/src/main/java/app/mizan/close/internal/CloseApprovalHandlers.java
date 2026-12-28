package app.mizan.close.internal;

import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.security.Permission;
import app.mizan.platform.web.DomainException;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** The three approval subjects close owns (docs/spec/r2b.md 6.7). */
final class CloseApprovalHandlers {

    private CloseApprovalHandlers() {
    }

    static DomainException stale(UUID subjectId) {
        return new DomainException("stale_subject", "The subject changed since the request was opened.",
                HttpStatus.CONFLICT, Map.of("subjectId", subjectId.toString()));
    }

    /** INVENTORY_TRUE_UP: approved submits {@code InventoryTrueUpApproved}; rejected blocks the task. */
    @Component
    static class InventoryTrueUp implements ApprovalSubjectHandler {
        private final CloseStore store;
        private final Procedures procedures;

        InventoryTrueUp(CloseStore store, Procedures procedures) {
            this.store = store;
            this.procedures = procedures;
        }

        @Override
        public String subjectType() {
            return ApprovalSubjectTypes.INVENTORY_TRUE_UP;
        }

        @Override
        public Permission defaultPermission() {
            return Permission.JOURNALS_APPROVE;
        }

        @Override
        public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
            CloseStore.TaskRow task = store.task(request.subjectId()).orElseThrow(() -> stale(request.subjectId()));
            String proposal = request.payload() == null ? null : request.payload().path("varianceMinor").asString();
            if (!task.data().path("varianceMinor").asString().equals(proposal)
                    || !task.data().path("snapshotStatementId").asString()
                    .equals(request.payload().path("snapshotStatementId").asString())) {
                throw stale(request.subjectId());
            }
        }

        @Override
        public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
            procedures.trueUpApproved(request.subjectId(), request.id(), finalApproverId);
        }

        @Override
        public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
            procedures.trueUpRejected(request.subjectId(), reason);
        }
    }

    /** CLOSE_WAIVER: approved = WAIVED; rejected leaves the task as it was. */
    @Component
    static class CloseWaiver implements ApprovalSubjectHandler {
        private final CloseService close;

        CloseWaiver(CloseService close) {
            this.close = close;
        }

        @Override
        public String subjectType() {
            return ApprovalSubjectTypes.CLOSE_WAIVER;
        }

        @Override
        public Permission defaultPermission() {
            return Permission.APPROVALS_FINAL;
        }

        @Override
        public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
            close.waive(request.subjectId(), finalApproverId);
        }

        @Override
        public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        }
    }

    /** PERIOD_REOPEN: re-checked before the decision; approved reopens through {@code ledger.Periods}. */
    @Component
    static class PeriodReopen implements ApprovalSubjectHandler {
        private final CloseService close;
        private final CloseStore store;

        PeriodReopen(CloseService close, CloseStore store) {
            this.close = close;
            this.store = store;
        }

        @Override
        public String subjectType() {
            return ApprovalSubjectTypes.PERIOD_REOPEN;
        }

        @Override
        public Permission defaultPermission() {
            return Permission.APPROVALS_FINAL;
        }

        @Override
        public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
            if (decision != ApprovalDecision.APPROVE) {
                return;
            }
            close.assertReopenable(store.period(request.subjectId()));
        }

        @Override
        public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
            String reason = request.payload() == null ? null : request.payload().path("reason").asString();
            close.reopen(request.subjectId(), finalApproverId, reason);
        }

        @Override
        public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        }
    }
}
