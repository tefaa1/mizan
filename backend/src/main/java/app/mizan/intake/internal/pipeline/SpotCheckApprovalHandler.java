package app.mizan.intake.internal.pipeline;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.StatementState;
import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeStore.StatementRow;
import app.mizan.intake.internal.pipeline.IntakeStore.TemplateRow;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.intake.web.IngestionProgress;
import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.security.Permission;
import app.mizan.platform.web.DomainException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * SPOT_CHECK decisions (docs/spec/intake.md 8.12). Case A (scope FILE): an UNVERIFIED file with a PENDING statement;
 * approval publishes it (or opens the revision approval first), rejection rejects file and statement and suspends the
 * template. Case B (scope TEMPLATE): a DRAFT or SUSPENDED template previewed UNVERIFIED; approval unlocks activation.
 */
@Component
public class SpotCheckApprovalHandler implements ApprovalSubjectHandler {

    public static final String SCOPE_FILE = "FILE";
    public static final String SCOPE_TEMPLATE = "TEMPLATE";

    private final IntakePipeline pipeline;
    private final IntakeStore store;
    private final AuditLog audit;

    public SpotCheckApprovalHandler(IntakePipeline pipeline, IntakeStore store, AuditLog audit) {
        this.pipeline = pipeline;
        this.store = store;
        this.audit = audit;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.SPOT_CHECK;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.INTAKE_SPOTCHECK;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        JsonNode payload = request.payload();
        UUID fileId = uuid(payload, "importFileId");
        UUID templateId = uuid(payload, "templateId");
        int templateVersion = payload.path("templateVersion").asInt();
        if (SCOPE_FILE.equals(payload.path("scope").asString())) {
            FileRow file = store.findFile(fileId).orElse(null);
            StatementRow statement = file == null ? null : store.statementOfFile(fileId).orElse(null);
            if (file == null || file.state() != ImportFileState.UNVERIFIED || statement == null
                    || statement.state() != StatementState.PENDING || !templateId.equals(file.templateId())
                    || file.templateVersion() == null || file.templateVersion() != templateVersion) {
                throw stale();
            }
        } else {
            TemplateRow template = store.findTemplate(templateId).orElse(null);
            if (template == null || template.templateVersion() != templateVersion
                    || (template.state() != TemplateState.DRAFT && template.state() != TemplateState.SUSPENDED)
                    || !fileId.equals(template.previewImportFileId())
                    || template.previewOutcome() != ImportFileState.UNVERIFIED
                    || !request.id().equals(template.spotCheckRequestId())) {
                throw stale();
            }
        }
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        JsonNode payload = request.payload();
        Actor actor = Actor.human(finalApproverId);
        UUID fileId = uuid(payload, "importFileId");
        if (SCOPE_FILE.equals(payload.path("scope").asString())) {
            FileRow file = store.lockFile(fileId).orElseThrow();
            StatementRow statement = store.lockStatement(file.statementId()).orElseThrow();
            audit.recordForEntity(file.entityId(), actor, "import_file.spot_check_approved", IntakePipeline.FILE,
                    fileId.toString(), "Spot check of " + file.fileName() + " approved",
                    IntakePipeline.data("approvalRequestId", request.id(), "rows", payload.get("rows")));
            StatementRow previous = statement.supersedesStatementId() == null ? null
                    : store.findStatement(statement.supersedesStatementId()).orElse(null);
            if (previous != null && previous.state().revisionNeedsApproval()) {
                pipeline.openRevisionApproval(statement, previous, file.uploadedBy());
            } else {
                pipeline.publishPending(statement, actor);
            }
        } else {
            UUID templateId = uuid(payload, "templateId");
            store.templateSpotCheckPassed(templateId, pipeline.clock().instant());
            audit.record(actor, "template.spot_check_passed", IntakePipeline.TEMPLATE, templateId.toString(),
                    "Spot check passed", IntakePipeline.data("approvalRequestId", request.id()));
        }
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        JsonNode payload = request.payload();
        Actor actor = Actor.human(deciderId);
        Instant now = pipeline.clock().instant();
        UUID fileId = uuid(payload, "importFileId");
        UUID templateId = uuid(payload, "templateId");
        if (SCOPE_FILE.equals(payload.path("scope").asString())) {
            FileRow file = store.lockFile(fileId).orElseThrow();
            StatementRow statement = store.lockStatement(file.statementId()).orElseThrow();
            if (store.moveStatement(statement.id(), StatementState.PENDING, StatementState.REJECTED, now) == 1) {
                audit.recordForEntity(statement.entityId(), actor, "statement.rejected", IntakePipeline.STATEMENT,
                        statement.id().toString(), statement.statementKey() + " rejected by the spot check",
                        IntakePipeline.statementData(statement));
            }
            pipeline.reject(file, RejectReason.SPOT_CHECK_REJECTED, reason, IngestionProgress.Step.ORACLE, actor);
            store.findTemplate(templateId).filter(t -> t.state() == TemplateState.ACTIVE).ifPresent(template ->
                    pipeline.suspend(template, "Spot check rejected: " + (reason == null ? "" : reason), fileId, actor,
                            now));
        } else {
            store.templateSpotCheck(templateId, null);
        }
    }

    private static DomainException stale() {
        return DomainException.conflict("spot_check_stale",
                "The file or template changed since the spot check was opened; open a new one");
    }

    static UUID uuid(JsonNode payload, String field) {
        JsonNode node = payload.get(field);
        return node == null || node.isNull() ? null : UUID.fromString(node.asString());
    }
}
