package app.mizan.payables.internal;

import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.security.Permission;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** BILL approvals: approved = APPROVED + BillApproved (or CreditNoteApproved), rejected = REJECTED. */
@Component
class BillApprovalHandler implements ApprovalSubjectHandler {

    private final BillService bills;

    BillApprovalHandler(BillService bills) {
        this.bills = bills;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.BILL;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.BILLS_APPROVE;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        bills.requireNotMaker(request, deciderId);
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        bills.approved(request, finalApproverId);
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        bills.rejected(request, reason);
    }
}

/** EXPENSE_CLAIM approvals (line manager first, then spend:approve). */
@Component
class ClaimApprovalHandler implements ApprovalSubjectHandler {

    private final BillService bills;

    ClaimApprovalHandler(BillService bills) {
        this.bills = bills;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.EXPENSE_CLAIM;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.SPEND_APPROVE;
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        bills.approved(request, finalApproverId);
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        bills.rejected(request, reason);
    }
}

/** ADVANCE approvals: REQUESTED -> APPROVED, rejected = CANCELLED. */
@Component
class AdvanceApprovalHandler implements ApprovalSubjectHandler {

    private final PaymentService payments;

    AdvanceApprovalHandler(PaymentService payments) {
        this.payments = payments;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.ADVANCE;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.SPEND_APPROVE;
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        payments.approved(request);
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        payments.rejected(request, reason);
    }
}

/** PAYMENT approvals (tax payments, prepayments): REQUESTED -> APPROVED, rejected = CANCELLED. */
@Component
class PaymentApprovalHandler implements ApprovalSubjectHandler {

    private final PaymentService payments;

    PaymentApprovalHandler(PaymentService payments) {
        this.payments = payments;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.PAYMENT;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.RUNS_APPROVE;
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        payments.approved(request);
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        payments.rejected(request, reason);
    }
}

/** PAYMENT_RUN approvals: PROPOSED -> APPROVED, rejected = back to DRAFT. */
@Component
class RunApprovalHandler implements ApprovalSubjectHandler {

    private final RunService runs;

    RunApprovalHandler(RunService runs) {
        this.runs = runs;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.PAYMENT_RUN;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.RUNS_APPROVE;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        runs.requireNotPreparer(request, deciderId);
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        runs.approved(request);
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        runs.rejected(request, reason);
    }
}
