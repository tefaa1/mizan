package app.mizan.intake.internal.pipeline;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.LineType;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementState;
import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.template.FileFormat;
import app.mizan.intake.internal.template.TemplateSource;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.platform.tenancy.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The intake tables (V40): plain SQL over {@code intake.*}, every statement bound to the tenant of the caller and fenced
 * by RLS. Times are bound from {@code AppClock.instant()} by the callers, never read from the database clock.
 */
@Component
public class IntakeStore {

    static final String FILE_COLUMNS = """
            f.id, f.entity_id, f.file_name, f.content_type, f.size_bytes, encode(f.sha256, 'hex') as sha256_hex,
            f.document_id, f.format, f.kind, f.counterparty_party_id, f.fingerprint, f.state, f.template_id,
            f.template_version, f.oracle_method, f.oracle_report::text as oracle_report, f.row_count, f.error_count,
            f.errors::text as errors, f.reject_reason, f.oracle_bank_line_id, f.spot_check_request_id, f.uploaded_by,
            f.uploaded_at, f.state_changed_at, f.version, f.ai_draft_correlation_id, f.ai_draft_state,
            f.ai_draft_failure, f.ai_draft_provenance, f.ai_draft_attempts,
            (select s.id from intake.statement s where s.import_file_id = f.id) as statement_id""";

    static final String TEMPLATE_COLUMNS = """
            t.id, t.family_id, t.template_version, t.name, t.kind, t.counterparty_party_id, t.format, t.fingerprint,
            t.dsl::text as dsl, t.state, t.source, t.author_id, t.activated_by, t.activated_at, t.suspended_at,
            t.suspended_reason, t.suspended_by_file_id, t.retired_at, t.preview_import_file_id, t.preview_outcome,
            t.preview_oracle_method, t.previewed_at, t.preview_report::text as preview_report,
            t.spot_check_request_id, t.spot_check_passed_at, t.version, t.created_at, t.updated_at,
            t.ai_correlation_id""";

    static final String STATEMENT_COLUMNS = """
            s.id, s.entity_id, s.import_file_id, s.kind, s.counterparty_party_id, s.statement_ref, s.statement_key,
            s.period_start, s.period_end, s.statement_date, s.account_ref, s.revision, s.supersedes_statement_id,
            (select n.id from intake.statement n where n.supersedes_statement_id = s.id and n.state <> 'REJECTED')
                as superseded_by_statement_id,
            s.state, s.oracle_method, s.currency, s.opening_balance_minor, s.closing_balance_minor,
            s.declared_net_minor, s.computed_net_minor, s.line_count, s.declared_totals::text as declared_totals,
            s.computed_totals::text as computed_totals, s.lines_hash, s.revision_request_id, s.published_at,
            s.state_changed_at, s.created_at, s.version""";

    static final String LINE_COLUMNS = """
            l.id, l.statement_id, l.line_no, l.line_type, l.line_key, l.line_hash, l.source_row, l.txn_date,
            l.value_date, l.reference, l.awb, l.carrier_code, l.amount_minor, l.currency, l.description,
            l.payload::text as payload""";

    /** An import file row. JSON columns are text. */
    public record FileRow(UUID id, UUID entityId, String fileName, String contentType, long sizeBytes, String sha256Hex,
            UUID documentId, FileFormat format, StatementKind kind, UUID counterpartyPartyId, String fingerprint,
            ImportFileState state, UUID templateId, Integer templateVersion, OracleMethod oracleMethod,
            String oracleReport, Integer rowCount, int errorCount, String errors, RejectReason rejectReason,
            UUID oracleBankLineId, UUID spotCheckRequestId, UUID uploadedBy, Instant uploadedAt,
            Instant stateChangedAt, int version, UUID statementId, AiDraftRow aiDraft) {
    }

    /** The last AI draft of a file (R3); null when none was ever asked. State: QUEUED, RUNNING, DRAFTED or FAILED. */
    public record AiDraftRow(UUID correlationId, String state, String failure, String provenance, int attempts) {
    }

    /** A template version row. */
    public record TemplateRow(UUID id, UUID familyId, int templateVersion, String name, StatementKind kind,
            UUID counterpartyPartyId, FileFormat format, String fingerprint, String dsl, TemplateState state,
            TemplateSource source, UUID authorId, UUID activatedBy, Instant activatedAt, Instant suspendedAt,
            String suspendedReason, UUID suspendedByFileId, Instant retiredAt, UUID previewImportFileId,
            ImportFileState previewOutcome, OracleMethod previewOracleMethod, Instant previewedAt,
            String previewReport, UUID spotCheckRequestId, Instant spotCheckPassedAt, int version, Instant createdAt,
            Instant updatedAt, UUID aiCorrelationId) {
    }

    /** A statement row. */
    public record StatementRow(UUID id, UUID entityId, UUID importFileId, StatementKind kind, UUID counterpartyPartyId,
            String statementRef, String statementKey, LocalDate periodStart, LocalDate periodEnd,
            LocalDate statementDate, String accountRef, int revision, UUID supersedesStatementId,
            UUID supersededByStatementId, StatementState state, OracleMethod oracleMethod, String currency,
            Long openingBalanceMinor, Long closingBalanceMinor, Long declaredNetMinor, long computedNetMinor,
            int lineCount, String declaredTotals, String computedTotals, String linesHash, UUID revisionRequestId,
            Instant publishedAt, Instant stateChangedAt, Instant createdAt, int version) {
    }

    /** A statement line row. */
    public record LineRow(UUID id, UUID statementId, int lineNo, LineType lineType, String lineKey, String lineHash,
            Integer sourceRow, LocalDate txnDate, LocalDate valueDate, String reference, String awb,
            String carrierCode, long amountMinor, String currency, String description, String payload) {
    }

    /** A line to insert. */
    public record NewLine(UUID id, int lineNo, LineType lineType, String lineKey, String lineHash, Integer sourceRow,
            LocalDate txnDate, LocalDate valueDate, String reference, String referenceNormalized, String awb,
            String awbNormalized, String carrierCode, long amountMinor, String currency, String description,
            String descriptionNormalized, String payload) {
    }

    private final JdbcClient jdbc;
    private final JdbcTemplate template;

    public IntakeStore(JdbcClient jdbc, JdbcTemplate template) {
        this.jdbc = jdbc;
        this.template = template;
    }

    public JdbcClient jdbc() {
        return jdbc;
    }

    // --- files ---------------------------------------------------------------------------------------------------------

    public void insertFile(UUID id, UUID entityId, String fileName, String contentType, long size, byte[] sha256,
            UUID documentId, StatementKind kind, UUID counterpartyPartyId, UUID uploadedBy, Instant now) {
        jdbc.sql("""
                insert into intake.import_file (id, tenant_id, entity_id, file_name, content_type, size_bytes, sha256,
                    document_id, kind, counterparty_party_id, state, uploaded_by, uploaded_at, state_changed_at)
                values (:id, :tenantId, :entityId, :fileName, :contentType, :size, :sha, :documentId, :kind,
                    :counterparty, 'UPLOADED', :uploadedBy, :now, :now)""")
                .param("id", id).param("tenantId", TenantContext.require()).param("entityId", entityId)
                .param("fileName", fileName).param("contentType", contentType).param("size", size)
                .param("sha", sha256).param("documentId", documentId).param("kind", name(kind))
                .param("counterparty", counterpartyPartyId).param("uploadedBy", uploadedBy)
                .param("now", ts(now)).update();
    }

    public Optional<FileRow> findLiveFileBySha(UUID entityId, byte[] sha256) {
        return jdbc.sql("select " + FILE_COLUMNS + " from intake.import_file f where f.entity_id = :entityId"
                        + " and f.sha256 = :sha and f.state <> 'REJECTED'")
                .param("entityId", entityId).param("sha", sha256).query(IntakeStore::file).optional();
    }

    public Optional<FileRow> findFile(UUID id) {
        return jdbc.sql("select " + FILE_COLUMNS + " from intake.import_file f where f.id = :id")
                .param("id", id).query(IntakeStore::file).optional();
    }

    public Optional<FileRow> lockFile(UUID id) {
        jdbc.sql("select id from intake.import_file where id = :id for update").param("id", id)
                .query(UUID.class).optional();
        return findFile(id);
    }

    public void scanned(UUID id, FileFormat format, String fingerprint, Instant now) {
        jdbc.sql("""
                update intake.import_file set state = 'SCANNED', format = :format, fingerprint = :fingerprint,
                    state_changed_at = :now, version = version + 1 where id = :id""")
                .param("id", id).param("format", format.name()).param("fingerprint", fingerprint)
                .param("now", ts(now)).update();
    }

    public void templateFound(UUID id, UUID templateId, int templateVersion, StatementKind kind, UUID counterparty,
            Instant now) {
        jdbc.sql("""
                update intake.import_file set state = 'TEMPLATE_FOUND', template_id = :templateId,
                    template_version = :templateVersion, kind = coalesce(kind, :kind),
                    counterparty_party_id = coalesce(counterparty_party_id, :counterparty),
                    state_changed_at = :now, version = version + 1 where id = :id""")
                .param("id", id).param("templateId", templateId).param("templateVersion", templateVersion)
                .param("kind", kind.name()).param("counterparty", counterparty).param("now", ts(now)).update();
    }

    public void moveFile(UUID id, ImportFileState state, Instant now) {
        jdbc.sql("update intake.import_file set state = :state, state_changed_at = :now, version = version + 1"
                        + " where id = :id")
                .param("id", id).param("state", state.name()).param("now", ts(now)).update();
    }

    public void parsed(UUID id, int rowCount, int errorCount, String errorsJson, Instant now) {
        jdbc.sql("""
                update intake.import_file set state = 'PARSED', row_count = :rows, error_count = :errorCount,
                    errors = cast(:errors as jsonb), state_changed_at = :now, version = version + 1 where id = :id""")
                .param("id", id).param("rows", rowCount).param("errorCount", errorCount).param("errors", errorsJson)
                .param("now", ts(now)).update();
    }

    public void oracle(UUID id, ImportFileState state, OracleMethod method, String reportJson, UUID bankLineId,
            Instant now) {
        jdbc.sql("""
                update intake.import_file set state = :state, oracle_method = :method,
                    oracle_report = cast(:report as jsonb), oracle_bank_line_id = :bankLine,
                    state_changed_at = :now, version = version + 1 where id = :id""")
                .param("id", id).param("state", state.name()).param("method", name(method))
                .param("report", reportJson).param("bankLine", bankLineId).param("now", ts(now)).update();
    }

    public void oracleReport(UUID id, String reportJson) {
        jdbc.sql("update intake.import_file set oracle_report = cast(:report as jsonb) where id = :id")
                .param("id", id).param("report", reportJson).update();
    }

    public void rejectFile(UUID id, RejectReason reason, Instant now) {
        jdbc.sql("""
                update intake.import_file set state = 'REJECTED', reject_reason = :reason, state_changed_at = :now,
                    version = version + 1 where id = :id""")
                .param("id", id).param("reason", reason.name()).param("now", ts(now)).update();
    }

    public void fileSpotCheck(UUID id, UUID requestId) {
        jdbc.sql("update intake.import_file set spot_check_request_id = :request, version = version + 1 where id = :id")
                .param("id", id).param("request", requestId).update();
    }

    public void fileCounterparty(UUID id, UUID counterparty) {
        jdbc.sql("update intake.import_file set counterparty_party_id = :counterparty where id = :id")
                .param("id", id).param("counterparty", counterparty).update();
    }

    /** A new AI draft was asked for (the caller holds the file's lock). */
    public void aiDraftQueued(UUID id, UUID correlationId) {
        jdbc.sql("""
                update intake.import_file set ai_draft_state = 'QUEUED', ai_draft_correlation_id = :correlation,
                    ai_draft_failure = null, ai_draft_provenance = null, ai_draft_attempts = ai_draft_attempts + 1
                 where id = :id""")
                .param("id", id).param("correlation", correlationId).update();
    }

    /** Moves the AI draft {@code correlationId} between states; false when the file is on another draft or state. */
    public boolean aiDraftMoved(UUID id, UUID correlationId, String from, String to, String failure,
            String provenance) {
        return jdbc.sql("""
                update intake.import_file set ai_draft_state = :to, ai_draft_failure = :failure,
                    ai_draft_provenance = :provenance
                 where id = :id and ai_draft_correlation_id = :correlation and ai_draft_state = :from""")
                .param("id", id).param("correlation", correlationId).param("from", from).param("to", to)
                .param("failure", failure).param("provenance", provenance).update() == 1;
    }

    public void templateAiCorrelation(UUID id, UUID correlationId) {
        jdbc.sql("update intake.import_template set ai_correlation_id = :correlation where id = :id")
                .param("id", id).param("correlation", correlationId).update();
    }

    /** NEEDS_MAPPING files of a fingerprint in every bound entity, locked. */
    public List<UUID> lockWaitingFiles(String fingerprint) {
        return jdbc.sql("select id from intake.import_file where fingerprint = :fp and state = 'NEEDS_MAPPING'"
                        + " order by uploaded_at, id for update")
                .param("fp", fingerprint).query(UUID.class).list();
    }

    /** Whether another non-REJECTED file already verified through this bank line (tier 2). */
    public boolean bankLineUsed(UUID bankLineId, UUID exceptFileId) {
        return jdbc.sql("select count(*) from intake.import_file where oracle_bank_line_id = :line and id <> :id"
                        + " and state <> 'REJECTED'")
                .param("line", bankLineId).param("id", exceptFileId).query(Long.class).single() > 0;
    }

    /** Unused CREDIT lines of published, non-superseded BANK statements of the entity (tier 2 candidates). */
    /**
     * The next cash-count number {@code CNT-{entityCode}-{yyyy}-{seq:6}} (r2a 2.7, D16), under a transaction advisory
     * lock per entity and year so two counts never share one.
     */
    public String nextCountRef(UUID entityId, int year) {
        String code = jdbc.sql("select code from legal_entity where id = :e").param("e", entityId)
                .query(String.class).single();
        String prefix = "CNT-" + code + "-" + year + "-";
        jdbc.sql("select pg_advisory_xact_lock(hashtext(:k))").param("k", "intake.count-ref:" + entityId + ":" + year)
                .query().listOfRows();
        int last = jdbc.sql("""
                        select coalesce(max(substring(statement_ref from '([0-9]{6})$')::int), 0)
                        from intake.statement where entity_id = :e and kind = 'CASH_COUNT'
                          and statement_ref like :prefix
                        """).param("e", entityId).param("prefix", prefix + "%").query(Integer.class).single();
        return prefix + String.format(java.util.Locale.ROOT, "%06d", last + 1);
    }

    public List<UUID> bankCredits(UUID entityId, String currency, long amountMinor, LocalDate from, LocalDate to,
            UUID exceptFileId) {
        return jdbc.sql("""
                select l.id from intake.statement_line l
                  join intake.statement s on s.id = l.statement_id
                 where l.entity_id = :entityId and l.line_type = 'CREDIT' and l.currency = :currency
                   and l.amount_minor = :amount and l.txn_date between :from and :to
                   and s.kind = 'BANK' and s.state not in ('PENDING', 'REJECTED', 'SUPERSEDED')
                   and not exists (select 1 from intake.import_file f where f.oracle_bank_line_id = l.id
                                    and f.id <> :fileId and f.state <> 'REJECTED')
                 order by l.txn_date, l.id""")
                .param("entityId", entityId).param("currency", currency).param("amount", amountMinor)
                .param("from", from).param("to", to).param("fileId", exceptFileId).query(UUID.class).list();
    }

    // --- templates -----------------------------------------------------------------------------------------------------

    public void insertTemplate(UUID id, UUID familyId, int templateVersion, String name, StatementKind kind,
            UUID counterparty, FileFormat format, String fingerprint, String dsl, TemplateState state,
            TemplateSource source, UUID authorId, UUID activatedBy, Instant now) {
        jdbc.sql("""
                insert into intake.import_template (id, tenant_id, family_id, template_version, name, kind,
                    counterparty_party_id, format, fingerprint, dsl, state, source, author_id, activated_by,
                    activated_at, created_at, updated_at)
                values (:id, :tenantId, :familyId, :templateVersion, :name, :kind, :counterparty, :format, :fingerprint,
                    cast(:dsl as jsonb), :state, :source, :author, :activatedBy, :activatedAt, :now, :now)""")
                .param("id", id).param("tenantId", TenantContext.require()).param("familyId", familyId)
                .param("templateVersion", templateVersion).param("name", name).param("kind", kind.name())
                .param("counterparty", counterparty).param("format", format.name()).param("fingerprint", fingerprint)
                .param("dsl", dsl).param("state", state.name()).param("source", source.name())
                .param("author", authorId).param("activatedBy", activatedBy)
                .param("activatedAt", state == TemplateState.ACTIVE ? ts(now) : null).param("now", ts(now)).update();
    }

    public void updateDraft(UUID id, String name, StatementKind kind, UUID counterparty, String fingerprint, String dsl,
            UUID authorId, Instant now) {
        jdbc.sql("""
                update intake.import_template set name = :name, kind = :kind, counterparty_party_id = :counterparty,
                    fingerprint = :fingerprint, dsl = cast(:dsl as jsonb), author_id = :author,
                    source = case when source = 'AI_DRAFT' then 'MAPPER' else source end,
                    spot_check_passed_at = null, spot_check_request_id = null, updated_at = :now,
                    version = version + 1 where id = :id""")
                .param("id", id).param("name", name).param("kind", kind.name()).param("counterparty", counterparty)
                .param("fingerprint", fingerprint).param("dsl", dsl).param("author", authorId).param("now", ts(now))
                .update();
    }

    public void preview(UUID id, UUID fileId, ImportFileState outcome, OracleMethod method, String report,
            Instant previewedAt) {
        jdbc.sql("""
                update intake.import_template set preview_import_file_id = :fileId, preview_outcome = :outcome,
                    preview_oracle_method = :method, preview_report = cast(:report as jsonb),
                    previewed_at = :previewedAt, spot_check_passed_at = null, spot_check_request_id = null
                 where id = :id""")
                .param("id", id).param("fileId", fileId).param("outcome", outcome.name()).param("method", name(method))
                .param("report", report).param("previewedAt", ts(previewedAt)).update();
    }

    public Optional<TemplateRow> findTemplate(UUID id) {
        return jdbc.sql("select " + TEMPLATE_COLUMNS + " from intake.import_template t where t.id = :id")
                .param("id", id).query(IntakeStore::template).optional();
    }

    public Optional<TemplateRow> lockTemplate(UUID id) {
        jdbc.sql("select id from intake.import_template where id = :id for update").param("id", id)
                .query(UUID.class).optional();
        return findTemplate(id);
    }

    public Optional<TemplateRow> activeByFingerprint(String fingerprint) {
        return jdbc.sql("select " + TEMPLATE_COLUMNS + " from intake.import_template t where t.fingerprint = :fp"
                        + " and t.state = 'ACTIVE'")
                .param("fp", fingerprint).query(IntakeStore::template).optional();
    }

    /** DRAFT and SUSPENDED templates of the fingerprint or previewed on the file. */
    public List<TemplateRow> draftsFor(String fingerprint, UUID fileId) {
        return jdbc.sql("select " + TEMPLATE_COLUMNS + " from intake.import_template t"
                        + " where t.state in ('DRAFT', 'SUSPENDED')"
                        + " and (t.fingerprint = :fp or t.preview_import_file_id = :fileId)"
                        + " order by t.updated_at desc, t.id desc")
                .param("fp", fingerprint == null ? "" : fingerprint).param("fileId", fileId)
                .query(IntakeStore::template).list();
    }

    /** The family's rows, locked, newest version first. */
    public List<TemplateRow> lockFamily(UUID familyId) {
        jdbc.sql("select id from intake.import_template where family_id = :family order by id for update")
                .param("family", familyId).query(UUID.class).list();
        return jdbc.sql("select " + TEMPLATE_COLUMNS + " from intake.import_template t where t.family_id = :family"
                        + " order by t.template_version desc")
                .param("family", familyId).query(IntakeStore::template).list();
    }

    public int maxVersion(UUID familyId) {
        return jdbc.sql("select coalesce(max(template_version), 0) from intake.import_template where family_id = :f")
                .param("f", familyId).query(Integer.class).single();
    }

    public void retire(UUID id, Instant now) {
        jdbc.sql("update intake.import_template set state = 'RETIRED', retired_at = :now, updated_at = :now,"
                        + " version = version + 1 where id = :id")
                .param("id", id).param("now", ts(now)).update();
    }

    public void activate(UUID id, UUID activatedBy, Instant now) {
        jdbc.sql("""
                update intake.import_template set state = 'ACTIVE', activated_by = :by, activated_at = :now,
                    suspended_at = null, suspended_reason = null, suspended_by_file_id = null, updated_at = :now,
                    version = version + 1 where id = :id""")
                .param("id", id).param("by", activatedBy).param("now", ts(now)).update();
    }

    public void suspend(UUID id, String reason, UUID fileId, Instant now) {
        jdbc.sql("""
                update intake.import_template set state = 'SUSPENDED', suspended_at = :now, suspended_reason = :reason,
                    suspended_by_file_id = :fileId, updated_at = :now, version = version + 1
                 where id = :id and state = 'ACTIVE'""")
                .param("id", id).param("reason", reason.length() > 500 ? reason.substring(0, 500) : reason)
                .param("fileId", fileId).param("now", ts(now)).update();
    }

    public void templateSpotCheck(UUID id, UUID requestId) {
        jdbc.sql("update intake.import_template set spot_check_request_id = :request where id = :id")
                .param("id", id).param("request", requestId).update();
    }

    public void templateSpotCheckPassed(UUID id, Instant now) {
        jdbc.sql("update intake.import_template set spot_check_passed_at = :now where id = :id")
                .param("id", id).param("now", ts(now)).update();
    }

    public List<TemplateRow> listTemplates(String where, java.util.Map<String, ?> params, int limit, long offset) {
        var spec = jdbc.sql("select " + TEMPLATE_COLUMNS + " from intake.import_template t where " + where
                + " order by case when t.state = 'ACTIVE' then 0 else 1 end, t.name, t.template_version desc, t.id"
                + " limit :limit offset :offset");
        params.forEach(spec::param);
        return spec.param("limit", limit).param("offset", offset).query(IntakeStore::template).list();
    }

    public long countTemplates(String where, java.util.Map<String, ?> params) {
        var spec = jdbc.sql("select count(*) from intake.import_template t where " + where);
        params.forEach(spec::param);
        return spec.query(Long.class).single();
    }

    // --- statements ----------------------------------------------------------------------------------------------------

    /** The live revisions of a business key, locked, oldest first. */
    public List<StatementRow> lockChain(UUID entityId, StatementKind kind, UUID counterparty, String statementRef,
            LocalDate periodStart, LocalDate periodEnd) {
        jdbc.sql("""
                select id from intake.statement
                 where entity_id = :entityId and kind = :kind and counterparty_party_id is not distinct from :cp
                   and statement_ref = :ref and period_start = :start and period_end = :end and state <> 'REJECTED'
                 order by revision for update""")
                .param("entityId", entityId).param("kind", kind.name()).param("cp", counterparty)
                .param("ref", statementRef).param("start", periodStart).param("end", periodEnd)
                .query(UUID.class).list();
        return jdbc.sql("select " + STATEMENT_COLUMNS + " " + """
                 from intake.statement s
                 where s.entity_id = :entityId and s.kind = :kind and s.counterparty_party_id is not distinct from :cp
                   and s.statement_ref = :ref and s.period_start = :start and s.period_end = :end
                   and s.state <> 'REJECTED'
                 order by s.revision""")
                .param("entityId", entityId).param("kind", kind.name()).param("cp", counterparty)
                .param("ref", statementRef).param("start", periodStart).param("end", periodEnd)
                .query(IntakeStore::statement).list();
    }

    /** Every revision of the business key of {@code statement} (REJECTED included), oldest first. */
    public List<StatementRow> chainOf(StatementRow s) {
        return jdbc.sql("select " + STATEMENT_COLUMNS + " " + """
                 from intake.statement s
                 where s.entity_id = :entityId and s.kind = :kind and s.counterparty_party_id is not distinct from :cp
                   and s.statement_ref = :ref and s.period_start = :start and s.period_end = :end
                 order by s.revision, s.created_at""")
                .param("entityId", s.entityId()).param("kind", s.kind().name()).param("cp", s.counterpartyPartyId())
                .param("ref", s.statementRef()).param("start", s.periodStart()).param("end", s.periodEnd())
                .query(IntakeStore::statement).list();
    }

    public void insertStatement(StatementRow s) {
        jdbc.sql("""
                insert into intake.statement (id, tenant_id, entity_id, import_file_id, kind, counterparty_party_id,
                    statement_ref, statement_key, period_start, period_end, statement_date, account_ref, revision,
                    supersedes_statement_id, state, oracle_method, currency, opening_balance_minor,
                    closing_balance_minor, declared_net_minor, computed_net_minor, line_count, declared_totals,
                    computed_totals, lines_hash, published_at, state_changed_at, created_at)
                values (:id, :tenantId, :entityId, :fileId, :kind, :cp, :ref, :key, :start, :end, :date, :account,
                    :revision, :supersedes, :state, :method, :currency, :opening, :closing, :declaredNet,
                    :computedNet, :lineCount, cast(:declaredTotals as jsonb), cast(:computedTotals as jsonb),
                    :linesHash, :publishedAt, :now, :now)""")
                .param("id", s.id()).param("tenantId", TenantContext.require()).param("entityId", s.entityId())
                .param("fileId", s.importFileId()).param("kind", s.kind().name()).param("cp", s.counterpartyPartyId())
                .param("ref", s.statementRef()).param("key", s.statementKey()).param("start", s.periodStart())
                .param("end", s.periodEnd()).param("date", s.statementDate()).param("account", s.accountRef())
                .param("revision", s.revision()).param("supersedes", s.supersedesStatementId())
                .param("state", s.state().name()).param("method", s.oracleMethod().name())
                .param("currency", s.currency()).param("opening", s.openingBalanceMinor())
                .param("closing", s.closingBalanceMinor()).param("declaredNet", s.declaredNetMinor())
                .param("computedNet", s.computedNetMinor()).param("lineCount", s.lineCount())
                .param("declaredTotals", s.declaredTotals()).param("computedTotals", s.computedTotals())
                .param("linesHash", s.linesHash()).param("publishedAt", ts(s.publishedAt()))
                .param("now", ts(s.createdAt())).update();
    }

    /** Batch insert of a statement's lines (D23 deviation: JDBC batch, RLS WITH CHECK applies to every row). */
    public void insertLines(UUID statementId, UUID entityId, List<NewLine> lines, Instant now) {
        UUID tenantId = TenantContext.require();
        Timestamp created = ts(now);
        String sql = """
                insert into intake.statement_line (id, tenant_id, entity_id, statement_id, line_no, line_type, line_key,
                    line_hash, source_row, txn_date, value_date, reference, reference_normalized, awb, awb_normalized,
                    carrier_code, amount_minor, currency, description, description_normalized, payload, created_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?)""";
        for (int from = 0; from < lines.size(); from += 1000) {
            List<NewLine> batch = lines.subList(from, Math.min(lines.size(), from + 1000));
            List<Object[]> args = new ArrayList<>(batch.size());
            for (NewLine l : batch) {
                args.add(new Object[] {l.id(), tenantId, entityId, statementId, l.lineNo(), l.lineType().name(),
                        l.lineKey(), l.lineHash(), l.sourceRow(), l.txnDate(), l.valueDate(), l.reference(),
                        l.referenceNormalized(), l.awb(), l.awbNormalized(), l.carrierCode(), l.amountMinor(),
                        l.currency(), l.description(), l.descriptionNormalized(), l.payload(), created});
            }
            template.batchUpdate(sql, args);
        }
    }

    public Optional<StatementRow> findStatement(UUID id) {
        return jdbc.sql("select " + STATEMENT_COLUMNS + " from intake.statement s where s.id = :id")
                .param("id", id).query(IntakeStore::statement).optional();
    }

    public Optional<StatementRow> lockStatement(UUID id) {
        jdbc.sql("select id from intake.statement where id = :id for update").param("id", id)
                .query(UUID.class).optional();
        return findStatement(id);
    }

    public Optional<StatementRow> statementOfFile(UUID fileId) {
        return jdbc.sql("select " + STATEMENT_COLUMNS + " from intake.statement s where s.import_file_id = :id")
                .param("id", fileId).query(IntakeStore::statement).optional();
    }

    public int moveStatement(UUID id, StatementState from, StatementState to, Instant now) {
        return jdbc.sql("""
                update intake.statement set state = :to, state_changed_at = :now, version = version + 1,
                    published_at = case when :to = 'PUBLISHED' then :now else published_at end
                 where id = :id and state = :from""")
                .param("id", id).param("from", from.name()).param("to", to.name()).param("now", ts(now)).update();
    }

    public void statementRevisionRequest(UUID id, UUID requestId) {
        jdbc.sql("update intake.statement set revision_request_id = :request, version = version + 1 where id = :id")
                .param("id", id).param("request", requestId).update();
    }

    public List<LineRow> lines(UUID statementId, int afterLineNo, int limit) {
        return jdbc.sql("select " + LINE_COLUMNS + " from intake.statement_line l where l.statement_id = :id"
                        + " and l.line_no > :after order by l.line_no limit :limit")
                .param("id", statementId).param("after", afterLineNo).param("limit", limit)
                .query(IntakeStore::line).list();
    }

    public List<LineRow> allLines(UUID statementId) {
        return jdbc.sql("select " + LINE_COLUMNS + " from intake.statement_line l where l.statement_id = :id"
                        + " order by l.line_no")
                .param("id", statementId).query(IntakeStore::line).list();
    }

    public List<LineRow> linesByNo(UUID statementId, List<Integer> lineNos) {
        if (lineNos.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("select " + LINE_COLUMNS + " from intake.statement_line l where l.statement_id = :id"
                        + " and l.line_no in (:nos) order by l.line_no")
                .param("id", statementId).param("nos", lineNos).query(IntakeStore::line).list();
    }

    // --- mapping ---------------------------------------------------------------------------------------------------

    static FileRow file(ResultSet rs, int row) throws SQLException {
        return new FileRow(uuid(rs, "id"), uuid(rs, "entity_id"), rs.getString("file_name"),
                rs.getString("content_type"), rs.getLong("size_bytes"), rs.getString("sha256_hex"),
                uuid(rs, "document_id"), en(FileFormat.class, rs.getString("format")),
                en(StatementKind.class, rs.getString("kind")), uuid(rs, "counterparty_party_id"),
                rs.getString("fingerprint"), ImportFileState.valueOf(rs.getString("state")), uuid(rs, "template_id"),
                integer(rs, "template_version"), en(OracleMethod.class, rs.getString("oracle_method")),
                rs.getString("oracle_report"), integer(rs, "row_count"), rs.getInt("error_count"),
                rs.getString("errors"), en(RejectReason.class, rs.getString("reject_reason")),
                uuid(rs, "oracle_bank_line_id"), uuid(rs, "spot_check_request_id"), uuid(rs, "uploaded_by"),
                instant(rs, "uploaded_at"), instant(rs, "state_changed_at"), rs.getInt("version"),
                uuid(rs, "statement_id"), rs.getString("ai_draft_state") == null ? null
                        : new AiDraftRow(uuid(rs, "ai_draft_correlation_id"), rs.getString("ai_draft_state"),
                                rs.getString("ai_draft_failure"), rs.getString("ai_draft_provenance"),
                                rs.getInt("ai_draft_attempts")));
    }

    static TemplateRow template(ResultSet rs, int row) throws SQLException {
        return new TemplateRow(uuid(rs, "id"), uuid(rs, "family_id"), rs.getInt("template_version"),
                rs.getString("name"), StatementKind.valueOf(rs.getString("kind")), uuid(rs, "counterparty_party_id"),
                FileFormat.valueOf(rs.getString("format")), rs.getString("fingerprint"), rs.getString("dsl"),
                TemplateState.valueOf(rs.getString("state")), TemplateSource.valueOf(rs.getString("source")),
                uuid(rs, "author_id"), uuid(rs, "activated_by"), instant(rs, "activated_at"),
                instant(rs, "suspended_at"), rs.getString("suspended_reason"), uuid(rs, "suspended_by_file_id"),
                instant(rs, "retired_at"), uuid(rs, "preview_import_file_id"),
                en(ImportFileState.class, rs.getString("preview_outcome")),
                en(OracleMethod.class, rs.getString("preview_oracle_method")), instant(rs, "previewed_at"),
                rs.getString("preview_report"), uuid(rs, "spot_check_request_id"),
                instant(rs, "spot_check_passed_at"), rs.getInt("version"), instant(rs, "created_at"),
                instant(rs, "updated_at"), uuid(rs, "ai_correlation_id"));
    }

    static StatementRow statement(ResultSet rs, int row) throws SQLException {
        return new StatementRow(uuid(rs, "id"), uuid(rs, "entity_id"), uuid(rs, "import_file_id"),
                StatementKind.valueOf(rs.getString("kind")), uuid(rs, "counterparty_party_id"),
                rs.getString("statement_ref"), rs.getString("statement_key"), date(rs, "period_start"),
                date(rs, "period_end"), date(rs, "statement_date"), rs.getString("account_ref"), rs.getInt("revision"),
                uuid(rs, "supersedes_statement_id"), uuid(rs, "superseded_by_statement_id"),
                StatementState.valueOf(rs.getString("state")), OracleMethod.valueOf(rs.getString("oracle_method")),
                rs.getString("currency"), longOrNull(rs, "opening_balance_minor"),
                longOrNull(rs, "closing_balance_minor"), longOrNull(rs, "declared_net_minor"),
                rs.getLong("computed_net_minor"), rs.getInt("line_count"), rs.getString("declared_totals"),
                rs.getString("computed_totals"), rs.getString("lines_hash"), uuid(rs, "revision_request_id"),
                instant(rs, "published_at"), instant(rs, "state_changed_at"), instant(rs, "created_at"),
                rs.getInt("version"));
    }

    static LineRow line(ResultSet rs, int row) throws SQLException {
        return new LineRow(uuid(rs, "id"), uuid(rs, "statement_id"), rs.getInt("line_no"),
                LineType.valueOf(rs.getString("line_type")), rs.getString("line_key"), rs.getString("line_hash"),
                integer(rs, "source_row"), date(rs, "txn_date"), date(rs, "value_date"), rs.getString("reference"),
                rs.getString("awb"), rs.getString("carrier_code"), rs.getLong("amount_minor"), rs.getString("currency"),
                rs.getString("description"), rs.getString("payload"));
    }

    static UUID uuid(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, UUID.class);
    }

    static Integer integer(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    static Long longOrNull(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    static LocalDate date(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDate.class);
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    static <E extends Enum<E>> E en(Class<E> type, String value) {
        return value == null ? null : Enum.valueOf(type, value);
    }

    static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }

    static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }
}
