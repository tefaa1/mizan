package app.mizan.intake.internal.pipeline;

import app.mizan.intake.CanonicalLine;
import app.mizan.intake.ImportFileState;
import app.mizan.intake.IntakeJobs;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.ProcessFile;
import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementPublished;
import app.mizan.intake.StatementState;
import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.parse.Baseline;
import app.mizan.intake.internal.parse.LayoutFingerprint;
import app.mizan.intake.internal.parse.LineIdentity;
import app.mizan.intake.internal.parse.Oracle;
import app.mizan.intake.internal.parse.ParseResult;
import app.mizan.intake.internal.parse.PreviewFacts;
import app.mizan.intake.internal.parse.TemplateParser;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeStore.NewLine;
import app.mizan.intake.internal.pipeline.IntakeStore.StatementRow;
import app.mizan.intake.internal.pipeline.IntakeStore.TemplateRow;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawFiles;
import app.mizan.intake.internal.read.ReadFailure;
import app.mizan.intake.internal.template.DeclaredTotal;
import app.mizan.intake.internal.template.FileFormat;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.TemplateDslCodec;
import app.mizan.intake.internal.template.TemplateSource;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.intake.web.ImportFileDtos.RowErrorView;
import app.mizan.intake.web.IngestionProgress;
import app.mizan.intake.web.StatementDtos.DiffSummaryView;
import app.mizan.intake.web.TemplateDtos.StatementHeaderView;
import app.mizan.intake.web.TemplateDtos.TemplateBindingView;
import app.mizan.intake.web.TemplateDtos.TemplatePreviewView;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.calendar.BusinessCalendar;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.money.Money;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.security.SystemUsers;
import app.mizan.platform.time.AppClock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The pipeline of docs/spec/intake.md section 8: scan, template lookup, parse, oracle, statement and publish, one step
 * per {@code intake.process-file} run (D24), plus the publish and revision rules the approval handlers reuse.
 */
@Component
public class IntakePipeline {

    public static final String FILE = "intake.import_file";
    public static final String STATEMENT = "intake.statement";
    public static final String TEMPLATE = "intake.import_template";
    public static final String RESUME_WAITING_FILES = "intake.resume-waiting-files";
    static final int MAX_STORED_ERRORS = 200;

    private static final Logger log = LoggerFactory.getLogger(IntakePipeline.class);

    private final IntakeStore store;
    private final Documents documents;
    private final AuditLog audit;
    private final EventHub events;
    private final JobQueue jobs;
    private final AppClock clock;
    private final Parties parties;
    private final LegalEntities entities;
    private final BusinessCalendar calendar;
    private final Approvals approvals;
    private final SystemUsers systemUsers;
    private final JsonMapper json;

    public IntakePipeline(IntakeStore store, Documents documents, AuditLog audit, EventHub events, JobQueue jobs,
            AppClock clock, Parties parties, LegalEntities entities, BusinessCalendar calendar, Approvals approvals,
            SystemUsers systemUsers, JsonMapper json) {
        this.store = store;
        this.documents = documents;
        this.audit = audit;
        this.events = events;
        this.jobs = jobs;
        this.clock = clock;
        this.parties = parties;
        this.entities = entities;
        this.calendar = calendar;
        this.approvals = approvals;
        this.systemUsers = systemUsers;
        this.json = json;
    }

    // --- process-file ------------------------------------------------------------------------------------------------

    /** One step for the file's current state; a re-delivered run whose state moved on does nothing. */
    public void processFile(UUID fileId) {
        FileRow file = store.lockFile(fileId).orElseThrow(
                () -> new IllegalStateException("Import file " + fileId + " is not visible to the job"));
        switch (file.state()) {
            case UPLOADED -> scan(file);
            case SCANNED -> lookup(file);
            case TEMPLATE_FOUND -> parseAndDecide(file);
            default -> log.debug("Import file {} is {}: nothing to do", fileId, file.state());
        }
    }

    void next(FileRow file, ImportFileState state) {
        jobs.enqueueOnce(IntakeJobs.PROCESS_FILE, file.id() + ":" + state, new ProcessFile(file.id()));
    }

    private void scan(FileRow file) {
        Instant now = clock.instant();
        byte[] bytes = documents.read(file.documentId());
        FileFormat format;
        String fingerprint;
        try {
            format = RawFiles.sniff(bytes);
            RawBook book = RawFiles.read(bytes, format, null);
            fingerprint = LayoutFingerprint.of(book).fingerprint();
        } catch (ReadFailure failure) {
            reject(file, failure.reason(), failure.getMessage(), IngestionProgress.Step.SCAN);
            return;
        }
        store.scanned(file.id(), format, fingerprint, now);
        audit.recordForEntity(file.entityId(), Actor.system(), "import_file.scanned", FILE, file.id().toString(),
                "Scanned " + file.fileName() + " as " + format, data("format", format, "fingerprint", fingerprint));
        progress(file.id(), ImportFileState.SCANNED, IngestionProgress.Step.SCAN, 20);
        next(file, ImportFileState.SCANNED);
    }

    private void lookup(FileRow file) {
        Instant now = clock.instant();
        if (file.kind() != null && !file.kind().supportedInR1()) {
            reject(file, RejectReason.KIND_NOT_SUPPORTED, file.kind() + " statements are not supported in this release",
                    IngestionProgress.Step.TEMPLATE_LOOKUP);
            return;
        }
        Optional<TemplateRow> found = store.activeByFingerprint(file.fingerprint());
        if (found.isPresent()) {
            TemplateRow template = found.get();
            if (!template.kind().supportedInR1()) {
                reject(file, RejectReason.KIND_NOT_SUPPORTED, template.kind() + " is not supported in this release",
                        IngestionProgress.Step.TEMPLATE_LOOKUP);
                return;
            }
            if (file.kind() != null && file.kind() != template.kind()) {
                reject(file, RejectReason.HINT_MISMATCH, "The file was uploaded as " + file.kind() + " but its layout is "
                        + template.name() + " (" + template.kind() + ")", IngestionProgress.Step.TEMPLATE_LOOKUP);
                return;
            }
            if (file.counterpartyPartyId() != null && template.counterpartyPartyId() != null
                    && !file.counterpartyPartyId().equals(template.counterpartyPartyId())) {
                reject(file, RejectReason.HINT_MISMATCH, "The file's layout belongs to another counterparty ("
                        + template.name() + ")", IngestionProgress.Step.TEMPLATE_LOOKUP);
                return;
            }
            templateFound(file, template, null, now);
            return;
        }
        store.moveFile(file.id(), ImportFileState.NEEDS_MAPPING, now);
        UUID draftId = null;
        try {
            draftId = baseline(file);
        } catch (RuntimeException e) {
            log.warn("Baseline failed on import file {}", file.id(), e);
        }
        audit.recordForEntity(file.entityId(), Actor.system(), "import_file.needs_mapping", FILE, file.id().toString(),
                file.fileName() + " needs a template", data("fingerprint", file.fingerprint(), "baselineDraftId", draftId));
        progress(file.id(), ImportFileState.NEEDS_MAPPING, IngestionProgress.Step.TEMPLATE_LOOKUP, 100);
    }

    /** Moves a SCANNED or NEEDS_MAPPING file to TEMPLATE_FOUND with the template and queues the parse. */
    void templateFound(FileRow file, TemplateRow template, UUID activatedBy, Instant now) {
        store.templateFound(file.id(), template.id(), template.templateVersion(), template.kind(),
                template.counterpartyPartyId(), now);
        audit.recordForEntity(file.entityId(), Actor.system(), "import_file.template_found", FILE, file.id().toString(),
                file.fileName() + " matches template " + template.name() + " v" + template.templateVersion(),
                data("templateId", template.id(), "templateVersion", template.templateVersion(), "activatedBy",
                        activatedBy));
        progress(file.id(), ImportFileState.TEMPLATE_FOUND, IngestionProgress.Step.TEMPLATE_LOOKUP, 35);
        next(file, ImportFileState.TEMPLATE_FOUND);
    }

    /** Runs the baseline on a NEEDS_MAPPING file; returns the DRAFT it created and previewed, if any. */
    private UUID baseline(FileRow file) {
        byte[] bytes = documents.read(file.documentId());
        RawBook book = RawFiles.read(bytes, file.format(), null);
        LayoutFingerprint.Layout layout = LayoutFingerprint.of(book);
        Optional<Baseline.Draft> draft = Baseline.draft(book, layout, file.kind(), file.fileName(),
                file.format() == FileFormat.CSV ? Baseline.delimiter(bytes) : null);
        if (draft.isEmpty()) {
            return null;
        }
        Instant now = clock.instant();
        UUID id = Ids.newId();
        TemplateDsl dsl = draft.get().dsl();
        String name = "Suggested: " + stem(file.fileName());
        store.insertTemplate(id, id, 1, name.length() > 120 ? name.substring(0, 120) : name, draft.get().kind(),
                file.counterpartyPartyId(), dsl.format(), file.fingerprint(), TemplateDslCodec.write(dsl).toString(),
                TemplateState.DRAFT, TemplateSource.BASELINE, systemUsers.id(), null, now);
        audit.record(Actor.system(), "template.drafted", TEMPLATE, id.toString(), "Baseline drafted " + name,
                data("familyId", id, "templateVersion", 1, "source", TemplateSource.BASELINE, "fingerprint",
                        file.fingerprint()));
        Evaluation evaluation = evaluate(file, bytes, dsl, draft.get().kind(), file.counterpartyPartyId());
        storePreview(id, file, evaluation, now);
        return id;
    }

    private void parseAndDecide(FileRow file) {
        Instant now = clock.instant();
        TemplateRow template = store.findTemplate(file.templateId()).orElseThrow();
        TemplateDsl dsl = TemplateDslCodec.read(template.dsl());
        byte[] bytes = documents.read(file.documentId());
        Evaluation e = evaluate(file, bytes, dsl, template.kind(), template.counterpartyPartyId());
        ParseResult parse = e.parse();
        if (e.readFailure() != null) {
            reject(file, e.readFailure().reason(), e.readFailure().getMessage(), IngestionProgress.Step.PARSE);
            return;
        }
        store.parsed(file.id(), parse.lines().size(), parse.errors().size(),
                json.writeValueAsString(parse.errors().subList(0, Math.min(MAX_STORED_ERRORS, parse.errors().size()))),
                now);
        audit.recordForEntity(file.entityId(), Actor.system(), "import_file.parsed", FILE, file.id().toString(),
                "Parsed " + parse.lines().size() + " lines", data("rowCount", parse.lines().size(), "errorCount",
                        parse.errors().size()));
        progress(file.id(), ImportFileState.PARSED, IngestionProgress.Step.PARSE, 60);
        if (e.oracle() != null) {
            store.oracleReport(file.id(), json.writeValueAsString(e.oracle().report()));
        }
        if (e.reject() != null) {
            boolean drift = e.reject() == RejectReason.PARSE_ERRORS || e.reject() == RejectReason.ORACLE_FAILED;
            reject(file, e.reject(), e.rejectDetail(), IngestionProgress.Step.ORACLE);
            if (drift && template.state() == TemplateState.ACTIVE) {
                suspend(template, e.reject() + ": " + e.rejectDetail(), file.id(), Actor.system(), now);
            }
            return;
        }
        if (e.counterparty() != null && !e.counterparty().equals(file.counterpartyPartyId())) {
            store.fileCounterparty(file.id(), e.counterparty());
        }
        createStatement(file, template, e, now);
    }

    private void createStatement(FileRow file, TemplateRow template, Evaluation e, Instant now) {
        StatementHeaderView h = e.header();
        StatementKind kind = template.kind();
        List<StatementRow> chain = store.lockChain(file.entityId(), kind, e.counterparty(), h.statementRef(),
                h.periodStart(), h.periodEnd());
        StatementRow latest = chain.isEmpty() ? null : chain.getLast();
        if (latest != null && latest.state() == StatementState.PENDING) {
            reject(file, RejectReason.REVISION_PENDING, "Revision " + latest.revision() + " of " + latest.statementKey()
                    + " is waiting for approval", IngestionProgress.Step.ORACLE);
            return;
        }
        if (latest != null && latest.linesHash().equals(e.linesHash())) {
            reject(file, RejectReason.SAME_CONTENT, "The lines equal revision " + latest.revision() + " of "
                    + latest.statementKey() + " (statement " + latest.id() + ")", IngestionProgress.Step.ORACLE);
            return;
        }
        boolean unverified = e.oracle().outcome() == ImportFileState.UNVERIFIED;
        boolean needsRevisionApproval = latest != null && latest.state().revisionNeedsApproval();
        StatementState state = unverified || needsRevisionApproval ? StatementState.PENDING : StatementState.PUBLISHED;
        UUID statementId = Ids.newId();
        StatementRow statement = new StatementRow(statementId, file.entityId(), file.id(), kind, e.counterparty(),
                h.statementRef(), h.statementKey(), h.periodStart(), h.periodEnd(), h.statementDate(), h.accountRef(),
                latest == null ? 1 : latest.revision() + 1, latest == null ? null : latest.id(), null, state,
                e.oracle().method(), h.currency(), h.openingBalanceMinor(), h.closingBalanceMinor(),
                h.declaredNetMinor(), h.computedNetMinor(), h.lineCount(), totalsJson(e.parse().declared()),
                computedJson(kind, e), e.linesHash(), null,
                state == StatementState.PUBLISHED ? now : null, now, now, 0);
        store.insertStatement(statement);
        store.insertLines(statementId, file.entityId(), e.lines(), now);
        store.oracle(file.id(), e.oracle().outcome(), e.oracle().method(), json.writeValueAsString(e.oracle().report()),
                e.oracle().bankLineId(), now);
        audit.recordForEntity(file.entityId(), Actor.system(),
                unverified ? "import_file.unverified" : "import_file.verified", FILE, file.id().toString(),
                e.oracle().report().badge(), data("oracleMethod", e.oracle().method(), "statementId", statementId));
        audit.recordForEntity(file.entityId(), Actor.system(),
                state == StatementState.PENDING ? "statement.pending" : "statement.published", STATEMENT,
                statementId.toString(), h.statementKey() + " revision " + statement.revision(),
                statementData(statement));
        progress(file.id(), e.oracle().outcome(), IngestionProgress.Step.ORACLE, state == StatementState.PENDING ? 100 : 80);
        if (state == StatementState.PUBLISHED) {
            published(statement, file, Actor.system(), now);
        } else if (!unverified) {
            openRevisionApproval(statement, latest, file.uploadedBy());
        }
    }

    /** The statement just became PUBLISHED: file, consumer job, predecessor, audit, SSE (8.8). */
    void published(StatementRow statement, FileRow file, Actor actor, Instant now) {
        store.moveFile(file.id(), ImportFileState.PUBLISHED, now);
        StatementPublished event = new StatementPublished(statement.id(), statement.entityId(), statement.kind(),
                statement.counterpartyPartyId(), statement.revision(), statement.supersedesStatementId());
        statement.kind().publishJobType().ifPresent(type ->
                jobs.enqueueOnce(type, type + ":" + statement.id(), event));
        if (statement.supersedesStatementId() != null && statement.kind() != StatementKind.REMITTANCE) {
            store.lockStatement(statement.supersedesStatementId()).ifPresent(previous -> {
                if (previous.state().canMoveTo(StatementState.SUPERSEDED)
                        && store.moveStatement(previous.id(), previous.state(), StatementState.SUPERSEDED, now) == 1) {
                    audit.recordForEntity(previous.entityId(), Actor.system(), "statement.state_changed", STATEMENT,
                            previous.id().toString(), previous.statementKey() + " superseded by revision "
                                    + statement.revision(),
                            data("from", previous.state(), "to", StatementState.SUPERSEDED, "actorKind", Actor.SYSTEM,
                                    "reason", "revision " + statement.revision() + " published"));
                }
            });
        }
        audit.recordForEntity(file.entityId(), actor, "import_file.published", FILE, file.id().toString(),
                file.fileName() + " published", data("statementId", statement.id()));
        progress(file.id(), ImportFileState.PUBLISHED, IngestionProgress.Step.PUBLISH, 100);
    }

    /** PENDING -> PUBLISHED at the last approval. */
    void publishPending(StatementRow statement, Actor actor) {
        Instant now = clock.instant();
        if (store.moveStatement(statement.id(), StatementState.PENDING, StatementState.PUBLISHED, now) != 1) {
            throw new IllegalStateException("Statement " + statement.id() + " is no longer PENDING");
        }
        audit.recordForEntity(statement.entityId(), actor, "statement.published", STATEMENT, statement.id().toString(),
                statement.statementKey() + " revision " + statement.revision() + " published", statementData(statement));
        FileRow file = store.lockFile(statement.importFileId()).orElseThrow();
        published(statement, file, actor, now);
    }

    /** Opens the STATEMENT_REVISION approval of a PENDING revision whose predecessor is BANKED or CLOSED. */
    UUID openRevisionApproval(StatementRow statement, StatementRow previous, UUID makerId) {
        Optional<UUID> open = approvals.findPending(ApprovalSubjectTypes.STATEMENT_REVISION, statement.id())
                .map(view -> view.id());
        if (open.isPresent()) {
            return open.get();
        }
        DiffSummaryView diff = StatementDiffs.summary(store, statement, previous);
        Money amount = Money.of(Math.abs(statement.computedNetMinor() - previous.computedNetMinor()),
                statement.currency());
        JsonNode payload = json.valueToTree(diff);
        ApprovalRef ref = approvals.openForReview(new OpenApproval(statement.entityId(),
                ApprovalSubjectTypes.STATEMENT_REVISION, statement.id(), makerId, amount,
                "Revision " + statement.revision() + " of " + statement.statementKey() + " (previous revision is "
                        + previous.state() + ")", payload));
        store.statementRevisionRequest(statement.id(), ref.requestId());
        return ref.requestId();
    }

    /** REJECTED with a reason (file only; the caller handles the statement). */
    void reject(FileRow file, RejectReason reason, String detail, IngestionProgress.Step step) {
        reject(file, reason, detail, step, Actor.system());
    }

    void reject(FileRow file, RejectReason reason, String detail, IngestionProgress.Step step, Actor actor) {
        store.rejectFile(file.id(), reason, clock.instant());
        audit.recordForEntity(file.entityId(), actor, "import_file.rejected", FILE, file.id().toString(),
                file.fileName() + " rejected: " + reason, data("reason", reason, "detail", detail));
        progress(file.id(), ImportFileState.REJECTED, step, 100);
    }

    void suspend(TemplateRow template, String reason, UUID fileId, Actor actor, Instant now) {
        store.suspend(template.id(), reason, fileId, now);
        audit.record(actor, "template.suspended", TEMPLATE, template.id().toString(),
                template.name() + " v" + template.templateVersion() + " suspended", data("fileId", fileId, "reason",
                        reason));
    }

    void progress(UUID fileId, ImportFileState state, IngestionProgress.Step step, int progress) {
        events.publish(IngestionProgress.TOPIC, IngestionProgress.EVENT_NAME,
                new IngestionProgress(fileId, state, step, progress));
    }

    // --- evaluation (process-file and mapper preview) ----------------------------------------------------------------

    /**
     * Everything a template makes of a file, nothing stored.
     *
     * @param counterpartyFromFile the counterparty resolved from the template or the file (empty: the hint was used)
     */
    public record Evaluation(ParseResult parse, Oracle.Result oracle, ReadFailure readFailure, RejectReason reject,
            String rejectDetail, UUID counterparty, Optional<UUID> counterpartyFromFile, StatementHeaderView header,
            List<NewLine> lines, String linesHash, String canonicalLinesSha256,
            List<TemplateBindingView> bindings) {
    }

    public Evaluation evaluate(FileRow file, byte[] bytes, TemplateDsl dsl, StatementKind kind,
            UUID templateCounterparty) {
        RawBook book;
        try {
            book = RawFiles.read(bytes, file.format(), dsl.csv());
        } catch (ReadFailure failure) {
            ParseResult empty = new ParseResult(List.of(), new ParseResult.StatementValues(null, null, null, null, null,
                    null, null, null, null), Map.of(), List.of(new RowErrorView(0, null, null, "unreadable",
                    failure.getMessage())), List.of());
            return new Evaluation(empty, null, failure, failure.reason(), failure.getMessage(), null, Optional.empty(),
                    null, List.of(), null, null, List.of());
        }
        List<TemplateBindingView> bindings = PreviewFacts.bindings(book, dsl);
        LegalEntity entity = entities.find(file.entityId()).orElseThrow();
        ParseResult parse = TemplateParser.parse(dsl, kind, book,
                new ParseResult.Context(file.fileName(), entity.functionalCurrency(), entity.openingPeriodEnd()));
        if (parse.hasErrors()) {
            RowErrorView first = parse.errors().getFirst();
            return new Evaluation(parse, null, null, RejectReason.PARSE_ERRORS, parse.errors().size()
                    + " row errors; first: row " + first.row() + " " + first.code() + " " + first.message(), null,
                    Optional.empty(), null, List.of(), null, null, bindings);
        }
        if (parse.lines().isEmpty()) {
            return new Evaluation(parse, null, null, RejectReason.NO_LINES, "The template read no lines", null,
                    Optional.empty(), null, List.of(), null, null, bindings);
        }
        Oracle.Result oracle = Oracle.evaluate(kind, dsl, parse,
                (currency, amount, from, to) -> store.bankCredits(file.entityId(), currency, amount, from, to,
                        file.id()),
                (date, days) -> calendar.addBusinessDays(file.entityId(), date, days));

        // counterparty: template, then the file's COUNTERPARTY_CODE, then the upload hint
        UUID counterparty = templateCounterparty;
        RejectReason reject = null;
        String detail = null;
        if (!oracle.passed()) {
            reject = RejectReason.ORACLE_FAILED;
            detail = oracle.report().badge();
        }
        String code = parse.values().counterpartyCode();
        if (reject == null && code != null) {
            Optional<Party> party = parties.findByCode(code.toUpperCase(java.util.Locale.ROOT));
            if (party.isEmpty()) {
                reject = RejectReason.COUNTERPARTY_UNKNOWN;
                detail = "The file names counterparty " + code + ", which is not a party of the tenant";
            } else if (counterparty != null && !counterparty.equals(party.get().id())) {
                reject = RejectReason.HINT_MISMATCH;
                detail = "The file names counterparty " + code + " but the template belongs to another";
            } else {
                counterparty = party.get().id();
            }
        }
        Optional<UUID> fromFile = Optional.ofNullable(counterparty);
        if (reject == null && file.counterpartyPartyId() != null) {
            if (counterparty == null) {
                counterparty = file.counterpartyPartyId();
            } else if (!counterparty.equals(file.counterpartyPartyId())) {
                reject = RejectReason.HINT_MISMATCH;
                detail = "The upload names another counterparty than the file or its template";
            }
        }
        if (reject == null && counterparty == null && kind.requiresCounterparty()) {
            reject = RejectReason.COUNTERPARTY_UNKNOWN;
            detail = kind + " statements need a counterparty: none was given or read";
        }

        // lines, keys and hashes
        List<CanonicalLine> canonical = parse.canonicalLines();
        List<String> keys = LineIdentity.lineKeys(canonical);
        List<NewLine> lines = new ArrayList<>(canonical.size());
        List<String> hashes = new ArrayList<>(canonical.size());
        long net = 0;
        for (int i = 0; i < canonical.size(); i++) {
            CanonicalLine line = canonical.get(i);
            JsonNode payload = LineIdentity.payload(line);
            String hash = LineIdentity.lineHash(payload);
            hashes.add(hash);
            net += line.amountMinor();
            String reference = TemplateParserText.clean(line.reference());
            String awb = TemplateParserText.clean(line.awb());
            String awbNormalized = LineIdentity.normalizeAwb(awb);
            String referenceNormalized = LineIdentity.normalizeAwb(reference);
            String description = TemplateParserText.clean(line.description());
            lines.add(new NewLine(Ids.newId(), line.lineNo(), line.lineType(), keys.get(i), hash,
                    parse.lines().get(i).sourceRow() > 0 ? parse.lines().get(i).sourceRow() : null, line.txnDate(),
                    line.valueDate(), referenceNormalized == null ? null : reference, referenceNormalized,
                    awbNormalized == null ? null : awb, awbNormalized, line.carrierCode(), line.amountMinor(),
                    line.currency(), LineIdentity.normalizeText(description) == null ? null : description,
                    LineIdentity.normalizeText(description), json.writeValueAsString(payload)));
        }
        String linesHash = LineIdentity.linesHash(hashes);
        ParseResult.StatementValues v = parse.values();
        LocalDate periodEnd = v.periodEnd() != null ? v.periodEnd() : v.statementDate();
        LocalDate periodStart = v.periodStart() != null ? v.periodStart() : periodEnd;
        LocalDate statementDate = v.statementDate() != null ? v.statementDate() : periodEnd;
        String ref = v.statementRef();
        if (ref == null && kind == StatementKind.CASH_COUNT && statementDate != null) {
            ref = store.nextCountRef(file.entityId(), statementDate.getYear());
        }
        String key = (counterparty != null ? parties.find(counterparty).map(Party::code).orElse(kind.name())
                : kind.name()) + ":" + ref;
        Long declaredNet = Oracle.declaredNet(kind, parse.declared(), v.openingBalanceMinor(), v.closingBalanceMinor());
        StatementHeaderView header = new StatementHeaderView(ref, key, periodStart, periodEnd, statementDate,
                v.accountRef(), counterparty, v.currency(), v.openingBalanceMinor(), v.closingBalanceMinor(),
                declaredNet, net, canonical.size());
        if (reject == null && (ref == null || periodStart == null || periodEnd == null)) {
            reject = RejectReason.PARSE_ERRORS;
            detail = "The statement ref or period is missing";
        }
        if (reject == null && periodStart.isAfter(periodEnd)) {
            reject = RejectReason.PARSE_ERRORS;
            detail = "The period starts after it ends";
        }
        return new Evaluation(parse, oracle, null, reject, detail, counterparty, fromFile, header, lines, linesHash,
                PreviewFacts.canonicalLinesSha256(ref, canonical), bindings);
    }

    /** Stores a preview of the template on the file (8.9 step 5) and audits it. */
    TemplatePreviewView storePreview(UUID templateId, FileRow file, Evaluation e, Instant now) {
        ImportFileState outcome = e.reject() != null ? ImportFileState.REJECTED : e.oracle().outcome();
        OracleMethod method = e.reject() != null || e.oracle() == null ? null : e.oracle().method();
        TemplatePreviewView data = Views.storedPreview(e, outcome, now);
        store.preview(templateId, file.id(), outcome, method, json.writeValueAsString(data), now);
        audit.record("template.previewed", TEMPLATE, templateId.toString(), "Previewed on " + file.fileName(),
                data("importFileId", file.id(), "outcome", outcome, "oracleMethod", method, "linesHash",
                        e.linesHash()));
        return data;
    }

    // --- helpers -----------------------------------------------------------------------------------------------------

    /** computed_totals; a CASH_COUNT adds {@code countedMinor} and {@code countedAt} (r2a 2.7, banking.v_cash_count). */
    String computedJson(StatementKind kind, Evaluation e) {
        Map<String, Object> map = new LinkedHashMap<>();
        e.oracle().computed().forEach((total, value) -> map.put(total.name(), value));
        if (kind == StatementKind.CASH_COUNT) {
            long counted = 0;
            String countedAt = null;
            for (app.mizan.intake.CanonicalLine line : e.parse().canonicalLines()) {
                if (line instanceof app.mizan.intake.CashCountLine c) {
                    counted += c.amountMinor();
                    countedAt = countedAt == null ? c.countedAt() : countedAt;
                }
            }
            map.put("countedMinor", counted);
            if (countedAt != null) {
                map.put("countedAt", countedAt);
            }
        }
        return json.writeValueAsString(map);
    }

    String totalsJson(Map<DeclaredTotal, Long> totals) {
        Map<String, Long> map = new LinkedHashMap<>();
        totals.forEach((total, value) -> map.put(total.name(), value));
        return json.writeValueAsString(map);
    }

    static Map<String, Object> statementData(StatementRow s) {
        return data("revision", s.revision(), "statementKey", s.statementKey(), "lineCount", s.lineCount(),
                "computedNetMinor", s.computedNetMinor());
    }

    /** An audit data map; null values are left out. */
    public static Map<String, Object> data(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            Object value = keyValues[i + 1];
            if (value != null) {
                map.put((String) keyValues[i], value instanceof Enum<?> e ? e.name() : value instanceof UUID
                        ? value.toString() : value);
            }
        }
        return map;
    }

    static String stem(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    public IntakeStore store() {
        return store;
    }

    public JsonMapper json() {
        return json;
    }

    public AppClock clock() {
        return clock;
    }

    /** Text cleanup shared with the parser (canonical text or null). */
    static final class TemplateParserText {

        private TemplateParserText() {
        }

        static String clean(String text) {
            if (text == null) {
                return null;
            }
            String stripped = text.strip();
            return stripped.isEmpty() ? null : stripped;
        }
    }
}
