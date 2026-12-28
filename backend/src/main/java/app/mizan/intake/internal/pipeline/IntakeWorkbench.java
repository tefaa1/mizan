package app.mizan.intake.internal.pipeline;

import app.mizan.intake.CanonicalLine;
import app.mizan.intake.ImportFileState;
import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementState;
import app.mizan.intake.internal.parse.LineIdentity;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeStore.StatementRow;
import app.mizan.intake.internal.pipeline.IntakeStore.TemplateRow;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawFiles;
import app.mizan.intake.internal.read.RawSheet;
import app.mizan.intake.internal.read.ReadFailure;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.TemplateDslCodec;
import app.mizan.intake.internal.template.TemplateDslRules;
import app.mizan.intake.internal.template.TemplateSource;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.intake.web.ImportFileDtos.GridCellView;
import app.mizan.intake.web.ImportFileDtos.RowErrorView;
import app.mizan.intake.web.ImportFileDtos.SpotCheckRowView;
import app.mizan.intake.web.ImportFileDtos.SpotCheckView;
import app.mizan.intake.web.IngestionProgress;
import app.mizan.intake.web.StatementDtos.StatementLineView;
import app.mizan.intake.web.TemplateDtos.TemplateMappingRequest;
import app.mizan.intake.web.TemplateDtos.TemplateMappingResponse;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalState;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.party.Parties;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The mapper, activation and spot checks (docs/spec/intake.md 8.9, 8.10, 8.12). */
@Service
public class IntakeWorkbench {

    static final Set<ImportFileState> BUSY = EnumSet.of(ImportFileState.UPLOADED, ImportFileState.SCANNED,
            ImportFileState.TEMPLATE_FOUND, ImportFileState.PARSED);
    static final int SPOT_CHECK_ROWS = 5;
    private static final Set<String> STRUCTURAL_ERRORS = Set.of("header_missing", "sheet_not_found", "format_mismatch");

    /** A mapping answer and whether it created a template. */
    public record Mapped(TemplateMappingResponse response, boolean created) {
    }

    /** A spot check and whether it was opened by this call. */
    public record SpotCheck(SpotCheckView view, boolean opened) {
    }

    private final IntakePipeline pipeline;
    private final IntakeStore store;
    private final IntakeReads reads;
    private final Documents documents;
    private final AuditLog audit;
    private final JobQueue jobs;
    private final AppClock clock;
    private final Parties parties;
    private final Approvals approvals;
    private final CurrentUser currentUser;

    public IntakeWorkbench(IntakePipeline pipeline, IntakeStore store, IntakeReads reads, Documents documents,
            AuditLog audit, JobQueue jobs, AppClock clock, Parties parties, Approvals approvals,
            CurrentUser currentUser) {
        this.pipeline = pipeline;
        this.store = store;
        this.reads = reads;
        this.documents = documents;
        this.audit = audit;
        this.jobs = jobs;
        this.clock = clock;
        this.parties = parties;
        this.approvals = approvals;
        this.currentUser = currentUser;
    }

    // --- mapping (8.9) -------------------------------------------------------------------------------------------------

    @Transactional
    public Mapped map(UUID fileId, TemplateMappingRequest request) {
        FileRow file = reads.visibleFile(fileId);
        if (BUSY.contains(file.state())) {
            throw DomainException.conflict("file_busy", "The pipeline is still processing the file");
        }
        if (file.format() == null || file.fingerprint() == null) {
            throw DomainException.conflict("file_unreadable", "The file could not be read: " + file.rejectReason());
        }
        if (request.draftTemplateId() != null && request.baseTemplateId() != null) {
            throw validation("baseTemplateId", "Send draftTemplateId or baseTemplateId, not both");
        }
        StatementKind kind = request.kind();
        if (!kind.supportedInR1()) {
            throw new DomainException("kind_not_supported", kind + " statements are not supported in this release",
                    HttpStatus.UNPROCESSABLE_ENTITY);
        }
        if (request.counterpartyPartyId() != null && parties.find(request.counterpartyPartyId()).isEmpty()) {
            throw new DomainException("counterparty_unknown", "No party " + request.counterpartyPartyId(),
                    HttpStatus.UNPROCESSABLE_ENTITY);
        }
        TemplateDsl dsl = request.dsl();
        List<TemplateDslRules.Problem> problems = new ArrayList<>(TemplateDslRules.check(kind, dsl));
        if (!problems.isEmpty()) {
            throw invalidTemplate(problems);
        }
        if (dsl.format() != file.format()) {
            throw invalidTemplate(List.of(new TemplateDslRules.Problem("format",
                    "The file is " + file.format() + ", the template reads " + dsl.format())));
        }
        byte[] bytes = documents.read(file.documentId());
        IntakePipeline.Evaluation evaluation = pipeline.evaluate(file, bytes, dsl, kind, request.counterpartyPartyId());
        List<TemplateDslRules.Problem> structural = new ArrayList<>();
        for (RowErrorView error : evaluation.parse().errors()) {
            if (STRUCTURAL_ERRORS.contains(error.code())) {
                structural.add(new TemplateDslRules.Problem(error.field() == null ? "sheet" : "columns."
                        + error.field(), error.message()));
            }
        }
        if (!structural.isEmpty()) {
            throw invalidTemplate(structural);
        }

        Instant now = clock.instant();
        UUID editor = currentUser.userId();
        String dslJson = TemplateDslCodec.write(dsl).toString();
        UUID templateId;
        boolean created;
        if (request.draftTemplateId() != null) {
            TemplateRow draft = store.lockTemplate(request.draftTemplateId()).orElseThrow(() -> notFound(
                    request.draftTemplateId()));
            if (draft.state() != TemplateState.DRAFT) {
                throw DomainException.conflict("template_not_draft", "Template " + draft.name() + " v"
                        + draft.templateVersion() + " is " + draft.state());
            }
            store.updateDraft(draft.id(), request.name(), kind, request.counterpartyPartyId(), file.fingerprint(),
                    dslJson, editor, now);
            audit.record("template.updated", IntakePipeline.TEMPLATE, draft.id().toString(), "Updated " + request.name(),
                    IntakePipeline.data("familyId", draft.familyId(), "templateVersion", draft.templateVersion(),
                            "source", draft.source() == TemplateSource.AI_DRAFT
                                    ? TemplateSource.MAPPER : draft.source(), "fingerprint", file.fingerprint()));
            templateId = draft.id();
            created = false;
        } else {
            UUID familyId;
            int version;
            templateId = Ids.newId();
            if (request.baseTemplateId() != null) {
                TemplateRow base = store.findTemplate(request.baseTemplateId()).orElseThrow(() -> notFound(
                        request.baseTemplateId()));
                familyId = base.familyId();
                store.lockFamily(familyId);
                version = store.maxVersion(familyId) + 1;
            } else {
                familyId = templateId;
                version = 1;
            }
            store.insertTemplate(templateId, familyId, version, request.name(), kind, request.counterpartyPartyId(),
                    dsl.format(), file.fingerprint(), dslJson, TemplateState.DRAFT, TemplateSource.MAPPER, editor, null,
                    now);
            audit.record("template.drafted", IntakePipeline.TEMPLATE, templateId.toString(), "Drafted "
                    + request.name(), IntakePipeline.data("familyId", familyId, "templateVersion", version, "source",
                    TemplateSource.MAPPER, "fingerprint", file.fingerprint()));
            created = true;
        }
        // the preview runs after the update, so previewed_at >= updated_at
        pipeline.storePreview(templateId, file, evaluation, clock.instant());
        TemplateRow template = store.findTemplate(templateId).orElseThrow();
        return new Mapped(new TemplateMappingResponse(Views.template(template),
                Views.preview(template, pipeline.json())), created);
    }

    // --- AI drafts (r3.md 4.1; called by intake.ai only) ------------------------------------------------------------

    /** Stores a DRAFT the model proposed and the oracle accepted, with its preview; a person activates it. */
    @Transactional
    public UUID saveAiDraft(FileRow file, StatementKind kind, UUID counterparty, TemplateDsl dsl,
            IntakePipeline.Evaluation evaluation, UUID requestedBy, UUID correlationId, Map<String, Object> facts) {
        Instant now = clock.instant();
        UUID id = Ids.newId();
        String name = "AI draft: " + IntakePipeline.stem(file.fileName());
        store.insertTemplate(id, id, 1, name.length() > 120 ? name.substring(0, 120) : name, kind, counterparty,
                dsl.format(), file.fingerprint(), TemplateDslCodec.write(dsl).toString(), TemplateState.DRAFT,
                TemplateSource.AI_DRAFT, requestedBy, null, now);
        store.templateAiCorrelation(id, correlationId);
        audit.record(Actor.ai(), "template.ai_drafted", IntakePipeline.TEMPLATE, id.toString(), "Drafted " + name,
                facts);
        pipeline.storePreview(id, file, evaluation, now);
        return id;
    }

    /** Tells the open mapper that the file's AI draft changed state (SSE topic ingestion). */
    public void aiDraftChanged(UUID fileId) {
        pipeline.progress(fileId, ImportFileState.NEEDS_MAPPING, IngestionProgress.Step.TEMPLATE_LOOKUP, 100);
    }

    // --- activation (8.10) ---------------------------------------------------------------------------------------------

    @Transactional
    public TemplateRow activate(UUID templateId, String ifMatch, String reason) {
        TemplateRow template = store.findTemplate(templateId).orElseThrow(() -> notFound(templateId));
        int expected = Problems.ifMatchVersion(ifMatch);
        template = store.lockTemplate(templateId).orElseThrow(() -> notFound(templateId));
        if (template.version() != expected) {
            throw Problems.staleVersion(template.version());
        }
        if (template.state() != TemplateState.DRAFT && template.state() != TemplateState.SUSPENDED) {
            throw DomainException.conflict("invalid_transition", "Template " + template.name() + " v"
                    + template.templateVersion() + " is " + template.state() + "; only DRAFT or SUSPENDED activate");
        }
        if (template.state() == TemplateState.SUSPENDED && (reason == null || reason.isBlank())) {
            throw validation("reason", "Say why the suspended template may be activated again");
        }
        if (!template.kind().supportedInR1()) {
            throw new DomainException("kind_not_supported", template.kind() + " is not supported in this release",
                    HttpStatus.UNPROCESSABLE_ENTITY);
        }
        boolean verified = template.previewOutcome() == ImportFileState.VERIFIED
                || (template.previewOutcome() == ImportFileState.UNVERIFIED && template.spotCheckPassedAt() != null);
        if (!verified) {
            throw DomainException.conflict("template_not_verified", "The last preview of the template did not verify"
                    + (template.previewOutcome() == ImportFileState.UNVERIFIED ? " (a spot check must pass first)" : ""));
        }
        if (template.previewedAt().isBefore(template.updatedAt())
                || (template.suspendedAt() != null && template.previewedAt().isBefore(template.suspendedAt()))) {
            throw DomainException.conflict("preview_stale", "The template changed after its last preview; preview it"
                    + " again");
        }
        Optional<TemplateRow> active = store.activeByFingerprint(template.fingerprint());
        if (active.isPresent() && !active.get().familyId().equals(template.familyId())) {
            throw DomainException.conflict("fingerprint_in_use", "Template " + active.get().name()
                    + " is already ACTIVE for this layout");
        }
        Instant now = clock.instant();
        UUID activator = currentUser.userId();
        List<TemplateRow> family = store.lockFamily(template.familyId());
        for (TemplateRow other : family) {
            if (other.id().equals(template.id())) {
                continue;
            }
            boolean retire = other.state() == TemplateState.ACTIVE || other.state() == TemplateState.SUSPENDED
                    || (other.state() == TemplateState.DRAFT && other.templateVersion() < template.templateVersion());
            if (retire) {
                store.retire(other.id(), now);
                audit.record("template.retired", IntakePipeline.TEMPLATE, other.id().toString(), other.name() + " v"
                        + other.templateVersion() + " retired", IntakePipeline.data("byTemplateId", template.id()));
            }
        }
        try {
            store.activate(template.id(), activator, now);
        } catch (DataIntegrityViolationException e) {
            throw DomainException.conflict("template_activation_conflict",
                    "Another template of this layout was activated at the same time");
        }
        audit.record("template.activated", IntakePipeline.TEMPLATE, template.id().toString(), template.name() + " v"
                + template.templateVersion() + " activated", IntakePipeline.data("reason", reason));
        ObjectNode payload = pipeline.json().createObjectNode().put("templateId", template.id().toString());
        jobs.enqueueOnce(IntakePipeline.RESUME_WAITING_FILES, template.id() + ":" + (template.version() + 1), payload);
        return store.findTemplate(template.id()).orElseThrow();
    }

    // --- spot checks (8.12) --------------------------------------------------------------------------------------------

    @Transactional
    public SpotCheck spotCheck(UUID fileId, UUID requestedTemplateId) {
        FileRow file = reads.visibleFile(fileId);
        TemplateRow template;
        String scope;
        UUID subjectId;
        List<Integer> lineNos;
        List<StatementLineView> lines;
        if (requestedTemplateId == null) {
            StatementRow statement = file.statementId() == null ? null
                    : store.findStatement(file.statementId()).orElse(null);
            if (file.state() != ImportFileState.UNVERIFIED || statement == null
                    || statement.state() != StatementState.PENDING) {
                throw notApplicable();
            }
            template = store.findTemplate(file.templateId()).orElseThrow();
            scope = SpotCheckApprovalHandler.SCOPE_FILE;
            subjectId = file.id();
            lineNos = rows(file.sha256Hex(), statement.lineCount());
            lines = store.linesByNo(statement.id(), lineNos).stream().map(l -> Views.line(l, pipeline.json()))
                    .toList();
        } else {
            template = store.findTemplate(requestedTemplateId).orElseThrow(() -> notFound(requestedTemplateId));
            if ((template.state() != TemplateState.DRAFT && template.state() != TemplateState.SUSPENDED)
                    || !file.id().equals(template.previewImportFileId())
                    || template.previewOutcome() != ImportFileState.UNVERIFIED) {
                throw notApplicable();
            }
            scope = SpotCheckApprovalHandler.SCOPE_TEMPLATE;
            subjectId = template.id();
            IntakePipeline.Evaluation e = pipeline.evaluate(file, documents.read(file.documentId()),
                    TemplateDslCodec.read(template.dsl()), template.kind(), template.counterpartyPartyId());
            lineNos = rows(file.sha256Hex(), e.lines().size());
            List<StatementLineView> picked = new ArrayList<>();
            List<CanonicalLine> canonical = e.parse().canonicalLines();
            for (int lineNo : lineNos) {
                picked.add(Views.line(e.lines().get(lineNo - 1), canonical.get(lineNo - 1)));
            }
            lines = picked;
        }
        Optional<ApprovalRequestView> pending = approvals.findPending(ApprovalSubjectTypes.SPOT_CHECK, subjectId);
        UUID requestId;
        ApprovalState state;
        boolean opened = false;
        if (pending.isPresent()) {
            requestId = pending.get().id();
            state = pending.get().state();
        } else {
            ObjectNode payload = pipeline.json().createObjectNode();
            payload.put("scope", scope).put("importFileId", file.id().toString())
                    .put("templateId", template.id().toString()).put("templateVersion", template.templateVersion());
            ArrayNode rows = payload.putArray("rows");
            lineNos.forEach(rows::add);
            ApprovalRef ref = approvals.openForReview(new OpenApproval(file.entityId(), ApprovalSubjectTypes.SPOT_CHECK,
                    subjectId, template.authorId(), null, "Spot check " + lineNos.size() + " rows of "
                    + file.fileName() + " read by " + template.name() + " v" + template.templateVersion(), payload));
            requestId = ref.requestId();
            state = ref.state();
            opened = true;
            if (scope.equals(SpotCheckApprovalHandler.SCOPE_FILE)) {
                store.fileSpotCheck(file.id(), requestId);
            } else {
                store.templateSpotCheck(template.id(), requestId);
            }
            audit.recordForEntity(file.entityId(), "import_file.spot_check_opened", IntakePipeline.FILE,
                    file.id().toString(), "Spot check opened for " + file.fileName(),
                    IntakePipeline.data("approvalRequestId", requestId, "rows", lineNos));
        }
        return new SpotCheck(new SpotCheckView(requestId, state, file.id(), template.id(), template.templateVersion(),
                template.authorId(), rowViews(file, lines)), opened);
    }

    private List<SpotCheckRowView> rowViews(FileRow file, List<StatementLineView> lines) {
        RawSheet sheet = null;
        try {
            RawBook book = RawFiles.read(documents.read(file.documentId()), file.format(), null);
            sheet = app.mizan.intake.internal.parse.LayoutFingerprint.dataSheet(book);
        } catch (ReadFailure e) {
            // no raw cells
        }
        List<SpotCheckRowView> rows = new ArrayList<>();
        for (StatementLineView line : lines) {
            int row = line.sourceRow() == null ? 0 : line.sourceRow();
            List<GridCellView> cells = sheet == null || row == 0 ? List.of() : IntakeReads.cells(sheet, row, 100);
            rows.add(new SpotCheckRowView(row, cells, line));
        }
        return rows;
    }

    /** The line numbers with the smallest SHA-256 of {@code {sha256Hex}:{lineNo}} (all when fewer than 5). */
    static List<Integer> rows(String sha256Hex, int lineCount) {
        Map<Integer, String> keys = new LinkedHashMap<>();
        for (int lineNo = 1; lineNo <= lineCount; lineNo++) {
            keys.put(lineNo, LineIdentity.sha256(sha256Hex + ":" + lineNo));
        }
        return keys.entrySet().stream().sorted(Map.Entry.comparingByValue()).limit(SPOT_CHECK_ROWS)
                .map(Map.Entry::getKey).sorted(Comparator.naturalOrder()).toList();
    }

    // --- problems --------------------------------------------------------------------------------------------------

    static RuntimeException invalidTemplate(List<TemplateDslRules.Problem> problems) {
        return withErrors(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_template",
                "The template does not fit the kind or the file", problems);
    }

    static RuntimeException validation(String field, String message) {
        return withErrors(HttpStatus.BAD_REQUEST, "validation_failed", "The request has invalid fields.",
                List.of(new Problems.InvalidField(field, message)));
    }

    /**
     * A problem with an {@code errors} list. The platform keeps {@code errors} out of {@link DomainException} properties,
     * so it goes as a complete problem body that the platform advice passes through.
     */
    static RuntimeException withErrors(HttpStatus status, String code, String detail, List<?> errors) {
        org.springframework.http.ProblemDetail problem = Problems.of(status, code, detail);
        problem.setProperty(Problems.ERRORS, errors);
        return new org.springframework.web.ErrorResponseException(status, problem, null);
    }

    static DomainException notFound(UUID templateId) {
        return new DomainException("template_not_found", "Template " + templateId + " was not found",
                HttpStatus.NOT_FOUND);
    }

    private static DomainException notApplicable() {
        return DomainException.conflict("spot_check_not_applicable",
                "A spot check needs an UNVERIFIED file with a pending statement, or a template previewed UNVERIFIED"
                        + " on this file");
    }
}
