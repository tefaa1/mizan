package app.mizan.intake.internal.pipeline;

import app.mizan.intake.StatementState;
import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeStore.StatementRow;
import app.mizan.intake.web.IngestionProgress;
import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.security.Permission;
import app.mizan.platform.web.DomainException;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** STATEMENT_REVISION decisions: a revision of a BANKED or CLOSED statement (docs/spec/intake.md 8.12). */
@Component
public class StatementRevisionApprovalHandler implements ApprovalSubjectHandler {

    private final IntakePipeline pipeline;
    private final IntakeStore store;
    private final AuditLog audit;

    public StatementRevisionApprovalHandler(IntakePipeline pipeline, IntakeStore store, AuditLog audit) {
        this.pipeline = pipeline;
        this.store = store;
        this.audit = audit;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.STATEMENT_REVISION;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.STATEMENTS_APPROVE_REVISION;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        StatementRow statement = store.findStatement(request.subjectId()).orElse(null);
        if (statement == null || statement.state() != StatementState.PENDING) {
            throw stale();
        }
        List<StatementRow> chain = store.chainOf(statement).stream()
                .filter(s -> s.state() != StatementState.REJECTED).toList();
        StatementRow previous = chain.stream().filter(s -> s.id().equals(statement.supersedesStatementId()))
                .findFirst().orElse(null);
        if (previous == null || previous.state() == StatementState.SUPERSEDED || !chain.getLast().id().equals(
                statement.id())) {
            throw stale();
        }
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        StatementRow statement = store.lockStatement(request.subjectId()).orElseThrow();
        pipeline.publishPending(statement, Actor.human(finalApproverId));
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        Actor actor = Actor.human(deciderId);
        StatementRow statement = store.lockStatement(request.subjectId()).orElseThrow();
        if (store.moveStatement(statement.id(), StatementState.PENDING, StatementState.REJECTED,
                pipeline.clock().instant()) == 1) {
            audit.recordForEntity(statement.entityId(), actor, "statement.rejected", IntakePipeline.STATEMENT,
                    statement.id().toString(), statement.statementKey() + " revision " + statement.revision()
                            + " rejected", IntakePipeline.statementData(statement));
        }
        FileRow file = store.lockFile(statement.importFileId()).orElseThrow();
        pipeline.reject(file, RejectReason.REVISION_REJECTED, reason, IngestionProgress.Step.PUBLISH, actor);
    }

    private static DomainException stale() {
        return DomainException.conflict("revision_stale",
                "The revision is no longer pending or its predecessor is no longer the latest revision");
    }
}
