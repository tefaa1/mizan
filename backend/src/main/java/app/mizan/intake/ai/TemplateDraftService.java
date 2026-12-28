package app.mizan.intake.ai;

import app.mizan.ai.AiAvailability;
import app.mizan.ai.AiCallContext;
import app.mizan.ai.AiCalls;
import app.mizan.ai.AiEffort;
import app.mizan.ai.AiGateway;
import app.mizan.ai.AiGuard;
import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiProvenance;
import app.mizan.ai.AiRequest;
import app.mizan.ai.AiResult;
import app.mizan.ai.AiTraceKind;
import app.mizan.ai.AiUseCase;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.ai.TraceSink;
import app.mizan.intake.ImportFileState;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.StatementKind;
import app.mizan.intake.ai.TemplateDraftController.TemplateDraftAccepted;
import app.mizan.intake.ai.TemplateDraftEngine.OracleVerdict;
import app.mizan.intake.internal.parse.Oracle;
import app.mizan.intake.internal.pipeline.IntakePipeline;
import app.mizan.intake.internal.pipeline.IntakePipeline.Evaluation;
import app.mizan.intake.internal.pipeline.IntakeReads;
import app.mizan.intake.internal.pipeline.IntakeStore;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeWorkbench;
import app.mizan.intake.internal.read.RawFiles;
import app.mizan.intake.web.ImportFileDtos.RowErrorView;
import app.mizan.intake.web.ImportFileDtos.TotalCheckView;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.party.PartyKind;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Feature A (r3.md 4.1): accepts the request, runs the draft job and stores an accepted draft as a DRAFT template with
 * source AI_DRAFT. It never activates anything.
 */
@Service
@ConditionalOnAiEnabled
public class TemplateDraftService {

    static final String SUBJECT_TYPE = "IMPORT_FILE";
    private static final Set<StatementKind> KINDS = Set.of(StatementKind.REMITTANCE, StatementKind.BANK);

    private final AiGateway gateway;
    private final AiGuard guard;
    private final AiCalls calls;
    private final TraceSink trace;
    private final IntakeReads reads;
    private final IntakeStore store;
    private final IntakePipeline pipeline;
    private final IntakeWorkbench workbench;
    private final Documents documents;
    private final Parties parties;
    private final AuditLog audit;
    private final JobQueue jobs;
    private final CurrentUser currentUser;
    private final TransactionTemplate separately;
    private final AiEffort effort;
    private final int maxTokens;
    private final int maxAttempts;

    public TemplateDraftService(AiGateway gateway, AiGuard guard, AiCalls calls, TraceSink trace, IntakeReads reads,
            IntakeStore store, IntakePipeline pipeline, IntakeWorkbench workbench, Documents documents, Parties parties,
            AuditLog audit, JobQueue jobs, CurrentUser currentUser, PlatformTransactionManager transactions,
            @Value("${app.ai.features.template-draft.effort:high}") String effort,
            @Value("${app.ai.features.template-draft.max-tokens:16000}") int maxTokens,
            @Value("${app.ai.features.template-draft.max-attempts-per-file:3}") int maxAttempts) {
        this.gateway = gateway;
        this.guard = guard;
        this.calls = calls;
        this.trace = trace;
        this.reads = reads;
        this.store = store;
        this.pipeline = pipeline;
        this.workbench = workbench;
        this.documents = documents;
        this.parties = parties;
        this.audit = audit;
        this.jobs = jobs;
        this.currentUser = currentUser;
        this.separately = new TransactionTemplate(transactions);
        this.separately.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.effort = AiEffort.valueOf(effort.toUpperCase(Locale.ROOT));
        this.maxTokens = maxTokens;
        this.maxAttempts = Math.min(maxAttempts, 3);
    }

    // --- the request ---------------------------------------------------------------------------------------------------

    @Transactional
    public TemplateDraftAccepted request(UUID fileId) {
        guard.requireAvailable(AiUseCase.TEMPLATE_DRAFT);
        reads.visibleFile(fileId);
        FileRow file = store.lockFile(fileId).orElseThrow();
        if (file.state() != ImportFileState.NEEDS_MAPPING) {
            throw DomainException.conflict("not_awaiting_mapping", "The file is " + file.state()
                    + "; only a NEEDS_MAPPING file can be drafted");
        }
        if (file.kind() != null && !KINDS.contains(file.kind())) {
            throw new DomainException("kind_not_supported", "AI drafts cover remittance and bank statements, not "
                    + file.kind(), HttpStatus.UNPROCESSABLE_ENTITY);
        }
        int attempts = file.aiDraft() == null ? 0 : file.aiDraft().attempts();
        if (file.aiDraft() != null && Set.of("QUEUED", "RUNNING").contains(file.aiDraft().state())) {
            throw DomainException.conflict("draft_in_progress", "A draft of this file is already running");
        }
        if (attempts >= maxAttempts) {
            throw DomainException.conflict("draft_limit_reached", "This file already had " + attempts
                    + " AI drafts; map it by hand");
        }
        UUID correlationId = Ids.newId();
        store.aiDraftQueued(fileId, correlationId);
        UUID user = currentUser.userId();
        jobs.enqueueOnce(DraftTemplate.TYPE, fileId.toString(), new DraftTemplate(fileId, correlationId, user));
        audit.recordForEntity(file.entityId(), "template.ai_draft_requested", IntakePipeline.FILE, fileId.toString(),
                "Asked for an AI draft of " + file.fileName(), IntakePipeline.data("correlationId", correlationId,
                        "attempt", attempts + 1));
        return new TemplateDraftAccepted(correlationId, fileId, "QUEUED", attempts + 1, maxAttempts);
    }

    // --- the job -------------------------------------------------------------------------------------------------------

    /** The lease of a draft's job: the first call, the repair call, and time for the rest. */
    Duration lease() {
        return guard.longestCall().multipliedBy(2).plusMinutes(5);
    }

    /**
     * One draft. RUNNING is committed on its own, so a redelivered job (the first run died) finds it and fails the
     * draft instead of paying for the calls again.
     */
    void run(DraftTemplate job) {
        FileRow file = store.findFile(job.importFileId()).orElseThrow();
        UUID correlationId = job.correlationId();
        if (file.aiDraft() == null || !correlationId.equals(file.aiDraft().correlationId())) {
            return;
        }
        if (file.aiDraft().state().equals("RUNNING")) {
            fail(file, job, "interrupted", null);
            return;
        }
        if (!move(file.id(), correlationId, "QUEUED", "RUNNING")) {
            return;
        }
        transition(file.id(), correlationId, "QUEUED", "RUNNING");
        if (file.state() != ImportFileState.NEEDS_MAPPING) {
            fail(file, job, "not_awaiting_mapping", null);
            return;
        }
        AiAvailability available = guard.availability(AiUseCase.TEMPLATE_DRAFT);
        if (!available.available()) {
            trace.emit(correlationId, AiTraceKind.FALLBACK_PATH, Actor.SYSTEM, Map.of("reason", available.reason()));
            fail(file, job, available.reason(), null);
            return;
        }
        byte[] bytes = documents.read(file.documentId());
        MaskedFile masked = MaskedFile.of(RawFiles.read(bytes, file.format(), null), file.fileName());
        trace.emit(correlationId, AiTraceKind.INPUT_RECEIVED, Actor.HUMAN, received(file, masked));
        String scenarioKey = TemplateDraftPrompts.scenarioKey(bytes);
        Evaluation[] accepted = new Evaluation[1];
        UUID[] counterparty = new UUID[1];
        TemplateDraftEngine.Outcome outcome = TemplateDraftEngine.run(masked, bytes, file.kind(),
                (prompt, turn) -> gateway.call(new AiRequest<>(new AiCallContext(TenantContext.require(),
                        file.entityId(), AiUseCase.TEMPLATE_DRAFT, scenarioKey, TemplateDraftPrompts.PROMPT_VERSION,
                        correlationId, turn, job.requestedBy(), SUBJECT_TYPE, file.id()), prompt, TemplateDraft.class,
                        effort, maxTokens, TemplateDraft::none)),
                (kind, dsl) -> {
                    counterparty[0] = counterparty(file, kind);
                    accepted[0] = pipeline.evaluate(file, bytes, dsl, kind, counterparty[0]);
                    return verdict(accepted[0]);
                },
                new TemplateDraftEngine.Listener() {
                    @Override
                    public void trace(AiTraceKind kind, String actor, Map<String, Object> payload) {
                        trace.emit(correlationId, kind, actor, payload);
                    }

                    @Override
                    public void verdict(AiResult<TemplateDraft> call, AiOutcome verdict, String detail) {
                        calls.recordVerdict(call.meta().callId(), verdict, 1, verdict == AiOutcome.OK ? 1 : 0, detail);
                    }
                });
        if (outcome.dsl() == null) {
            fail(file, job, outcome.failure(), outcome.provenance());
            return;
        }
        workbench.saveAiDraft(file, outcome.kind(), counterparty[0], outcome.dsl(), accepted[0], job.requestedBy(),
                correlationId, IntakePipeline.data("correlationId", correlationId, "requestedBy", job.requestedBy(),
                        "importFileId", file.id(), "oracleMethod", outcome.method(), "provenance",
                        outcome.provenance()));
        store.aiDraftMoved(file.id(), correlationId, "RUNNING", "DRAFTED", null, name(outcome.provenance()));
        transition(file.id(), correlationId, "RUNNING", "DRAFTED");
        workbench.aiDraftChanged(file.id());
    }

    private void fail(FileRow file, DraftTemplate job, String reason, AiProvenance provenance) {
        store.aiDraftMoved(file.id(), job.correlationId(), "RUNNING", "FAILED", reason, name(provenance));
        audit.recordForEntity(file.entityId(), Actor.ai(), "template.ai_draft_failed", IntakePipeline.FILE,
                file.id().toString(), "No AI draft of " + file.fileName() + ": " + reason,
                IntakePipeline.data("correlationId", job.correlationId(), "requestedBy", job.requestedBy(), "reason",
                        reason, "provenance", provenance));
        transition(file.id(), job.correlationId(), "RUNNING", "FAILED");
        workbench.aiDraftChanged(file.id());
    }

    private boolean move(UUID fileId, UUID correlationId, String from, String to) {
        return Boolean.TRUE.equals(separately.execute(status ->
                store.aiDraftMoved(fileId, correlationId, from, to, null, null)));
    }

    private void transition(UUID fileId, UUID correlationId, String from, String to) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subjectType", SUBJECT_TYPE);
        payload.put("subjectId", fileId.toString());
        payload.put("from", from);
        payload.put("to", to);
        trace.emit(correlationId, AiTraceKind.STATE_TRANSITION, Actor.SYSTEM, payload);
    }

    private static Map<String, Object> received(FileRow file, MaskedFile masked) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subjectType", SUBJECT_TYPE);
        payload.put("subjectId", file.id().toString());
        payload.put("summary", masked.summary());
        return payload;
    }

    private static String name(AiProvenance provenance) {
        return provenance == null ? null : provenance.name();
    }

    // --- A8 ------------------------------------------------------------------------------------------------------------

    /** The oracle's word on the parse; a missing counterparty is for the person in the mapper, not for the model. */
    static OracleVerdict verdict(Evaluation e) {
        Map<String, Object> params = new LinkedHashMap<>();
        if (e.oracle() == null) {
            params.put("rowErrors", e.parse().errors().size());
            if (!e.parse().errors().isEmpty()) {
                RowErrorView first = e.parse().errors().getFirst();
                params.put("firstError", first.code());
                params.put("cell", (first.column() == null ? "" : first.column()) + first.row());
                params.put("field", first.field() == null ? "" : first.field().name());
            }
            return new OracleVerdict(false, null, e.parse().errors().size() + " rows do not read", params);
        }
        return oracleVerdict(e.oracle(), e.header() != null && e.header().statementRef() != null
                && e.header().periodStart() != null && e.header().periodEnd() != null
                && !e.header().periodStart().isAfter(e.header().periodEnd()));
    }

    static OracleVerdict oracleVerdict(Oracle.Result oracle, boolean headerComplete) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("tiers", oracle.report().tiers().stream().filter(tier -> tier.applicable())
                .map(tier -> tier.method().name()).toList());
        params.put("differences", oracle.report().totals().stream().filter(total -> !total.matches())
                .sorted(Comparator.comparing(TotalCheckView::total)).map(TemplateDraftService::difference).toList());
        if (!headerComplete) {
            params.put("missing", "statement ref or period");
        }
        // row identity alone would pass a file whose own declared totals contradict its lines: refuse that one
        boolean contradicted = oracle.report().tiers().stream().anyMatch(tier ->
                tier.method() == OracleMethod.SUMMARY_TOTALS && tier.applicable() && !tier.passed());
        boolean passed = oracle.passed() && headerComplete && !contradicted;
        return new OracleVerdict(passed, oracle.method(), contradicted ? "A declared total differs from the lines"
                : oracle.report().badge(), params);
    }

    /** In a fixed member order: the repair prompt must be byte-stable. */
    private static Map<String, Object> difference(TotalCheckView total) {
        Map<String, Object> difference = new LinkedHashMap<>();
        difference.put("total", total.total().name());
        difference.put("expected", total.declared());
        difference.put("computed", total.computed());
        return difference;
    }

    /** The upload's counterparty, else the one party of the kind whose code or first name word is in the file name. */
    private UUID counterparty(FileRow file, StatementKind kind) {
        if (file.counterpartyPartyId() != null) {
            return file.counterpartyPartyId();
        }
        Set<String> words = Arrays.stream(file.fileName().toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
                .filter(word -> word.length() >= 3).collect(Collectors.toSet());
        List<UUID> named = parties.list(kind == StatementKind.BANK ? PartyKind.BANK : PartyKind.PROVIDER).stream()
                .filter(party -> named(party, words)).map(Party::id).toList();
        return named.size() == 1 ? named.getFirst() : null;
    }

    private static boolean named(Party party, Set<String> words) {
        if (party.code() != null && words.contains(party.code().toLowerCase(Locale.ROOT))) {
            return true;
        }
        return party.nameEn() != null && Arrays.stream(party.nameEn().toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
                .filter(word -> word.length() >= 3).findFirst().filter(words::contains).isPresent();
    }
}
