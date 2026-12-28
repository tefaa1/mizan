package app.mizan.reporting.internal;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.DocumentRef;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.web.CursorPage;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import app.mizan.reporting.ExportBatch;
import app.mizan.reporting.ExportScope;
import app.mizan.reporting.ExportTemplate;
import app.mizan.reporting.ExportExclusion;
import app.mizan.reporting.ExportJob;
import app.mizan.reporting.ExportTarget;
import app.mizan.reporting.ExportTieOut;
import app.mizan.reporting.ExportTieOutRow;
import app.mizan.reporting.JournalFeedEntry;
import app.mizan.reporting.JournalFeedLine;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Summarized-journal exports with their tie-out, and the journal feed (docs/spec/reporting.md 6). Exports are platform
 * documents of kind EXPORT; reporting keeps no table.
 */
@Service
public class Exports {

    /** Event types whose journals a FINANCE_OPS export leaves out (the system of record books them). */
    static final List<String> FINANCE_OPS_EXCLUDED = List.of("BankLineMatched", "BankMatchReversed",
            "BankLineCategorized", "GoLiveApproved");

    static final String SUBJECT_TYPE = "export";
    static final String NON_EXPORTABLE = "NON_EXPORTABLE_ACCOUNTS";

    private static final String CLASSIFIED_JOURNALS = """
            with j as (
                select j.id, coalesce(oe.event_type, e.event_type) as event_type
                from ledger.v_journal j
                left join ledger.v_business_event e on e.id = j.business_event_id
                left join ledger.v_journal o on o.id = j.reverses_journal_id
                left join ledger.v_business_event oe on oe.id = o.business_event_id
                where j.entity_id = :entity and j.period_id = :period),
                 ex as (select j.id, j.event_type from j
                        where not :full
                          and ((:financeOps and j.event_type in (:excludedTypes))
                               or j.event_type = 'GoLiveApproved'))
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Documents documents;
    private final AuditLog audit;
    private final ReportQueries queries;

    Exports(JdbcClient jdbc, JsonMapper json, Documents documents, AuditLog audit, ReportQueries queries) {
        this.jdbc = jdbc;
        this.json = json;
        this.documents = documents;
        this.audit = audit;
        this.queries = queries;
    }

    /** The result of {@link #create}: the export and whether this call stored it. */
    public record Created(ExportJob job, boolean created) {
    }

    /** The facts of an export kept in its document's metadata. */
    public record ExportFacts(ExportTarget target, String period, int version, String mode, long lineCount, UUID entityId,
            ExportTieOut tieOut, ExportScope scope) {
    }

    private final Map<ExportTarget, ExportTemplate> templates = new java.util.EnumMap<>(ExportTarget.class);

    @org.springframework.beans.factory.annotation.Autowired
    void templates(List<ExportTemplate> available) {
        available.forEach(t -> templates.put(t.target(), t));
    }

    /** R1 signature: SUBLEDGER scope. */
    @Transactional
    public Created create(UUID entityId, ExportTarget target, String periodCode) {
        return create(entityId, target, periodCode, ExportScope.SUBLEDGER);
    }

    record PeriodState(String status, int closeCount) {
    }

    private PeriodState periodState(UUID periodId) {
        return jdbc.sql("select fp.status, fp.close_count from ledger.v_fiscal_period fp where fp.id = :id")
                .param("id", periodId)
                .query((rs, n) -> new PeriodState(rs.getString(1), rs.getInt(2)))
                .single();
    }

    // --- create -------------------------------------------------------------------------------------------------------

    /**
     * Builds the export of a period and stores it as a new version unless the latest version of the same (target,
     * entity, period) has the same content. A concurrent duplicate surfaces as 409 {@code duplicate} from Documents;
     * the caller retries in a new transaction, which then finds the winner.
     */
    @Transactional
    public Created create(UUID entityId, ExportTarget target, String periodCode, ExportScope scope) {
        LegalEntity entity = queries.entity(entityId);
        ReportQueries.Period period = queries.period(entityId, periodCode);
        boolean full = scope == ExportScope.FULL;
        boolean financeOps = !full; // SUBLEDGER leaves the bank side out in both modes (r2b 6.5)
        if (full && entity.mode() != EntityMode.BOOKS) {
            throw new DomainException("books_mode_required", "A FULL export needs an entity in Books mode.",
                    HttpStatus.CONFLICT, Map.of("mode", entity.mode().name()));
        }
        String currency = entity.functionalCurrency();
        String keyTarget = full ? target.name() + "_FULL" : target.name();
        String prefix = "export:" + keyTarget + ":" + entityId + ":" + period.code() + ":";

        // a CLOSED period exports once per close (r2b 6.5): version c{close_count}, reused until a reopen and re-close
        PeriodState state = periodState(period.id());
        boolean closed = "CLOSED".equals(state.status());
        if (closed) {
            UUID existing = jdbc.sql("""
                            select d.id from document d
                            where d.kind = 'EXPORT' and d.entity_id = :entity and d.subject_type = 'export'
                              and d.subject_key = :key
                            """)
                    .param("entity", entityId)
                    .param("key", prefix + "c" + state.closeCount())
                    .query(UUID.class)
                    .optional()
                    .orElse(null);
            if (existing != null) {
                return new Created(find(entityId, existing).orElseThrow().asReused(), false);
            }
        }

        Built built = switch (target) {
            case GENERIC_CSV -> buildCsv(entity, period, financeOps, full);
            case JSON_FEED -> buildJson(entity, period, financeOps, full);
            case ZOHO_BOOKS_JOURNAL_CSV -> buildTemplate(templates.get(target), entity, period, financeOps, scope,
                    closed ? "c" + state.closeCount() : "open");
        };
        String sha = sha256Hex(built.content());
        int version;
        String versionLabel;
        if (closed) {
            version = state.closeCount();
            versionLabel = "c" + version;
        } else {
            Latest latest = latest(entityId, prefix);
            if (latest != null && latest.sha256Hex().equals(sha)) {
                return new Created(find(entityId, latest.id()).orElseThrow().asReused(), false);
            }
            version = latest == null ? 1 : latest.version() + 1;
            versionLabel = Integer.toString(version);
        }
        ExportTieOut tieOut = tieOut(entity, period, financeOps, full, built.exportedByAccount(), built.debit(),
                built.credit(), currency);
        String mode = entity.mode().name();
        ExportFacts facts = new ExportFacts(target, period.code(), version, mode, built.lineCount(), entityId, tieOut,
                scope);
        boolean csv = target != ExportTarget.JSON_FEED;
        String fileName = (target == ExportTarget.ZOHO_BOOKS_JOURNAL_CSV ? "zoho-journals-" : "journals-")
                + entity.code() + "-" + period.code() + (full ? "-full" : "") + "-v" + versionLabel
                + (csv ? ".csv" : ".json");
        DocumentRef ref = documents.store(new NewDocument(entityId, DocumentKind.EXPORT, SUBJECT_TYPE, null,
                prefix + versionLabel, fileName, csv ? "text/csv" : "application/json",
                json.valueToTree(facts)), built.content());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("target", target.name());
        data.put("period", period.code());
        data.put("version", versionLabel);
        data.put("scope", scope.name());
        data.put("mode", mode);
        data.put("sha256", ref.sha256Hex());
        data.put("lineCount", built.lineCount());
        data.put("tieOut", tieOut.state());
        audit.recordForEntity(entityId, "export.created", SUBJECT_TYPE, ref.id().toString(),
                "Exported " + target.name() + " for " + period.code() + " (version " + versionLabel + ", tie-out "
                        + tieOut.state() + ")", data);
        return new Created(toJob(ref.id(), ref.fileName(), ref.subjectKey(), ref.sha256Hex(), ref.createdAt(),
                null, facts), true);
    }

    record Latest(UUID id, int version, String sha256Hex) {
    }

    private Latest latest(UUID entityId, String prefix) {
        return jdbc.sql("""
                        select d.id, split_part(d.subject_key, ':', 5)::int as version, encode(d.sha256, 'hex') as sha
                        from document d
                        where d.kind = 'EXPORT' and d.entity_id = :entity and d.subject_type = 'export'
                          and starts_with(d.subject_key, :prefix)
                          and split_part(d.subject_key, ':', 5) ~ '^[0-9]+$'
                        order by split_part(d.subject_key, ':', 5)::int desc
                        limit 1
                        """)
                .param("entity", entityId)
                .param("prefix", prefix)
                .query((rs, n) -> new Latest(rs.getObject("id", UUID.class), rs.getInt("version"), rs.getString("sha")))
                .optional()
                .orElse(null);
    }

    /** Content and control totals of a built export. */
    record Built(byte[] content, long lineCount, Map<String, Long> exportedByAccount, long debit, long credit) {
    }

    private Built buildTemplate(ExportTemplate template, LegalEntity entity, ReportQueries.Period period,
            boolean financeOps, ExportScope scope, String version) {
        if (template == null || !template.supportsScope(scope)) {
            throw new DomainException("export_target_unavailable", "This export target does not support " + scope + ".",
                    HttpStatus.UNPROCESSABLE_ENTITY, Map.of("scope", scope.name()));
        }
        boolean full = scope == ExportScope.FULL;
        List<ExportBatch.Posting> postings = jdbc.sql(CLASSIFIED_JOURNALS + """
                        select p.journal_id, coalesce(jj.number, '') as number, jj.document_date, jj.description,
                               p.line_no, a.code, a.name_en, p.memo, pt.name_en as party_name, p.txn_currency,
                               p.txn_amount_minor, p.functional_amount_minor
                        from ledger.v_posting p
                        join ledger.v_journal jj on jj.id = p.journal_id
                        join ledger.v_account a on a.id = p.account_id
                        left join party pt on pt.id = p.party_id
                        where p.entity_id = :entity and p.period_id = :period and (a.exportable or :full)
                          and p.journal_id not in (select ex.id from ex)
                        order by jj.document_date, jj.number, p.journal_id, p.line_no
                        """)
                .param("entity", entity.id())
                .param("period", period.id())
                .param("financeOps", financeOps)
                .param("full", full)
                .param("excludedTypes", FINANCE_OPS_EXCLUDED)
                .query((rs, n) -> new ExportBatch.Posting(rs.getObject("journal_id", UUID.class),
                        rs.getString("number"), rs.getObject("document_date", LocalDate.class),
                        rs.getString("description"), rs.getInt("line_no"), rs.getString("code"),
                        rs.getString("name_en"), rs.getString("memo"), rs.getString("party_name"),
                        rs.getString("txn_currency"), rs.getLong("txn_amount_minor"),
                        rs.getLong("functional_amount_minor")))
                .list();
        Map<String, String> accountMap = new LinkedHashMap<>();
        if (entity.settings() != null) {
            var map = entity.settings().path("exports").path("zohoBooks").path("accountMap");
            if (map.isObject()) {
                map.properties().forEach(e -> accountMap.put(e.getKey(), e.getValue().asString()));
            }
        }
        ExportBatch batch = new ExportBatch(entity.id(), entity.code(), period.code(), version, scope,
                entity.functionalCurrency(), accountMap, postings);
        StringBuilder csv = new StringBuilder(app.mizan.platform.text.CsvSafe.BOM);
        csv.append(app.mizan.platform.text.CsvSafe.textRow(template.header().toArray(String[]::new)));
        template.rows(batch).forEach(csv::append);
        Map<String, Long> byAccount = new LinkedHashMap<>();
        long debit = 0;
        long credit = 0;
        for (ExportBatch.Posting p : postings) {
            byAccount.merge(p.accountCode(), p.functionalAmountMinor(), Long::sum);
            debit += Math.max(p.functionalAmountMinor(), 0);
            credit += Math.max(-p.functionalAmountMinor(), 0);
        }
        return new Built(csv.toString().getBytes(StandardCharsets.UTF_8), postings.size(), byAccount, debit, credit);
    }

    private Built buildCsv(LegalEntity entity, ReportQueries.Period period, boolean financeOps, boolean full) {
        List<ExportCsv.Row> rows = jdbc.sql(CLASSIFIED_JOURNALS + """
                        select p.document_date, a.code, a.name_en, coalesce(split_part(p.open_item_key, ':', 1), '')
                                   as key_prefix,
                               sum(greatest(p.functional_amount_minor, 0))::bigint as debit,
                               sum(greatest(-p.functional_amount_minor, 0))::bigint as credit,
                               count(distinct p.journal_id)::bigint as journals
                        from ledger.v_posting p
                        join ledger.v_account a on a.id = p.account_id
                        where p.entity_id = :entity and p.period_id = :period and (a.exportable or :full)
                          and p.journal_id not in (select ex.id from ex)
                        group by p.document_date, a.code, a.name_en, 4
                        order by p.document_date, a.code, 4
                        """)
                .param("entity", entity.id())
                .param("period", period.id())
                .param("financeOps", financeOps).param("full", full)
                .param("excludedTypes", FINANCE_OPS_EXCLUDED)
                .query((rs, n) -> new ExportCsv.Row(rs.getObject("document_date", LocalDate.class),
                        rs.getString("code"), rs.getString("name_en"), rs.getString("key_prefix"), rs.getLong("debit"),
                        rs.getLong("credit"), rs.getLong("journals")))
                .list();
        Map<String, Long> byAccount = new LinkedHashMap<>();
        long debit = 0;
        long credit = 0;
        for (ExportCsv.Row row : rows) {
            byAccount.merge(row.accountCode(), row.netMinor(), Long::sum);
            debit += row.debitMinor();
            credit += row.creditMinor();
        }
        String csv = ExportCsv.render(period.code(), entity.functionalCurrency(), rows);
        return new Built(csv.getBytes(StandardCharsets.UTF_8), rows.size(), byAccount, debit, credit);
    }

    private Built buildJson(LegalEntity entity, ReportQueries.Period period, boolean financeOps, boolean full) {
        if (full) {
            throw new DomainException("export_target_unavailable", "JSON_FEED supports the SUBLEDGER scope only.",
                    HttpStatus.UNPROCESSABLE_ENTITY, Map.of("scope", "FULL"));
        }
        List<JournalFeedEntry> journals = feedEntries(entity, financeOps, null, period.code(), Integer.MAX_VALUE);
        Map<String, Long> byAccount = new LinkedHashMap<>();
        long debit = 0;
        long credit = 0;
        for (JournalFeedEntry journal : journals) {
            for (JournalFeedLine line : journal.lines()) {
                byAccount.merge(line.accountCode(), line.debitMinor() - line.creditMinor(), Long::sum);
                debit += line.debitMinor();
                credit += line.creditMinor();
            }
        }
        ObjectNode root = json.createObjectNode();
        root.put("period", period.code());
        root.put("entityCode", entity.code());
        root.put("currency", entity.functionalCurrency());
        root.set("journals", json.valueToTree(journals));
        return new Built(json.writeValueAsBytes(root), journals.size(), byAccount, debit, credit);
    }

    // --- tie-out ------------------------------------------------------------------------------------------------------

    record AccountMovement(UUID accountId, String code, String name, boolean exportable, long movement,
            long excluded) {
    }

    private ExportTieOut tieOut(LegalEntity entity, ReportQueries.Period period, boolean financeOps, boolean full,
            Map<String, Long> exported, long exportedDebit, long exportedCredit, String currency) {
        List<AccountMovement> movements = jdbc.sql(CLASSIFIED_JOURNALS + """
                        , bal_end as (select b.account_id, b.balance_minor
                                      from ledger.fn_account_balances(:entity, :end) b),
                          bal_start as (select b.account_id, b.balance_minor
                                        from ledger.fn_account_balances(:entity, :before) b),
                          excl as (select p.account_id, sum(p.functional_amount_minor)::bigint as amount
                                   from ledger.v_posting p
                                   where p.entity_id = :entity and p.period_id = :period
                                     and p.journal_id in (select ex.id from ex)
                                   group by p.account_id)
                        select a.id, a.code, a.name_en, a.exportable,
                               (coalesce(be.balance_minor, 0) - coalesce(bs.balance_minor, 0))::bigint as movement,
                               coalesce(x.amount, 0)::bigint as excluded
                        from ledger.v_account a
                        left join bal_end be on be.account_id = a.id
                        left join bal_start bs on bs.account_id = a.id
                        left join excl x on x.account_id = a.id
                        where a.entity_id = :entity and a.is_postable
                        order by a.code
                        """)
                .param("entity", entity.id())
                .param("period", period.id())
                .param("financeOps", financeOps).param("full", full)
                .param("excludedTypes", FINANCE_OPS_EXCLUDED)
                .param("end", period.end())
                .param("before", period.start().minusDays(1))
                .query((rs, n) -> new AccountMovement(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("name_en"), rs.getBoolean("exportable"), rs.getLong("movement"),
                        rs.getLong("excluded")))
                .list();
        Set<UUID> bankAccounts = Set.copyOf(jdbc.sql("""
                        select m.ledger_account_id from banking.v_money_account m
                        where m.entity_id = :entity and m.ledger_account_id is not null
                        """)
                .param("entity", entity.id())
                .query(UUID.class)
                .list());

        List<ExportTieOutRow> rows = new ArrayList<>();
        boolean matches = exportedDebit == exportedCredit;
        for (AccountMovement account : movements) {
            boolean excludedAccount = !full && (!account.exportable()
                    || (financeOps && bankAccounts.contains(account.accountId())));
            long exportedMinor = exported.getOrDefault(account.code(), 0L);
            if (excludedAccount) {
                matches &= exportedMinor == 0;
                continue;
            }
            long ledgerMinor = account.movement() - account.excluded();
            if (ledgerMinor == 0 && exportedMinor == 0) {
                continue;
            }
            long difference = exportedMinor - ledgerMinor;
            matches &= difference == 0;
            rows.add(new ExportTieOutRow(account.code(), account.name(), exportedMinor, ledgerMinor, difference));
        }
        return new ExportTieOut(matches, matches ? ExportTieOut.MATCHES : ExportTieOut.DIFFERENCES, currency,
                exportedDebit, exportedCredit, rows, full ? List.of() : exclusions(entity, period, financeOps));
    }

    private List<ExportExclusion> exclusions(LegalEntity entity, ReportQueries.Period period, boolean financeOps) {
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.sql(CLASSIFIED_JOURNALS + """
                        select ex.event_type, count(*)::bigint as cnt from ex group by ex.event_type
                        union all
                        select :nonExportable, count(distinct p.journal_id)::bigint
                        from ledger.v_posting p
                        join ledger.v_account a on a.id = p.account_id
                        where p.entity_id = :entity and p.period_id = :period and not a.exportable
                          and p.journal_id not in (select ex.id from ex)
                        """)
                .param("entity", entity.id())
                .param("period", period.id())
                .param("financeOps", financeOps).param("full", false)
                .param("excludedTypes", FINANCE_OPS_EXCLUDED)
                .param("nonExportable", NON_EXPORTABLE)
                .query((rs, n) -> counts.merge(rs.getString(1), rs.getLong(2), Long::sum))
                .list();
        List<ExportExclusion> result = new ArrayList<>();
        if (financeOps) {
            result.add(exclusion("BankLineMatched", "Bank matches", counts,
                    "Finance-ops mode: the system of record books the bank side"));
            result.add(exclusion("BankMatchReversed", "Reversed bank matches", counts,
                    "Finance-ops mode: the system of record books the bank side"));
            result.add(exclusion("BankLineCategorized", "Categorized bank lines", counts,
                    "Finance-ops mode: the system of record books the bank side"));
        }
        // every mode (fix M7): the opening journal offsets every line to 3900, which is never exported, so exporting the
        // rest of it would leave the file unbalanced; the system of record already holds the opening balances
        result.add(exclusion("GoLiveApproved", "Opening balances", counts,
                "The system of record already holds the opening balances"));
        result.add(exclusion(NON_EXPORTABLE, "Opening balance and system-of-record clearing lines", counts,
                "Accounts marked never exported (3900, 3910)"));
        return result;
    }

    private static ExportExclusion exclusion(String kind, String label, Map<String, Long> counts, String reason) {
        return new ExportExclusion(kind, label, counts.getOrDefault(kind, 0L), reason);
    }

    // --- read ---------------------------------------------------------------------------------------------------------

    record DocRow(UUID id, String fileName, String subjectKey, String sha, Instant createdAt, UUID createdBy,
            String metadata) {
    }

    private static final String DOC_COLUMNS = """
            select d.id, d.file_name, d.subject_key, encode(d.sha256, 'hex') as sha, d.created_at, d.created_by,
                   d.metadata::text as metadata
            from document d
            """;

    @Transactional(readOnly = true)
    public java.util.Optional<ExportJob> find(UUID entityId, UUID id) {
        return jdbc.sql(DOC_COLUMNS + """
                        where d.id = :id and d.entity_id = :entity and d.kind = 'EXPORT' and d.subject_type = 'export'
                        """)
                .param("id", id)
                .param("entity", entityId)
                .query(this::docRow)
                .optional()
                .map(this::toJob);
    }

    @Transactional(readOnly = true)
    public ExportJob require(UUID entityId, UUID id) {
        return find(entityId, id).orElseThrow(() -> new DomainException("export_not_found",
                "There is no export " + id + ".", HttpStatus.NOT_FOUND, Map.of("exportId", id.toString())));
    }

    @Transactional(readOnly = true)
    public PageResponse<ExportJob> list(UUID entityId, int page, int size) {
        long total = jdbc.sql("""
                        select count(*) from document d
                        where d.entity_id = :entity and d.kind = 'EXPORT' and d.subject_type = 'export'
                        """)
                .param("entity", entityId)
                .query(Long.class)
                .single();
        List<ExportJob> items = jdbc.sql(DOC_COLUMNS + """
                        where d.entity_id = :entity and d.kind = 'EXPORT' and d.subject_type = 'export'
                        order by d.created_at desc, d.id desc
                        limit :size offset :offset
                        """)
                .param("entity", entityId)
                .param("size", size)
                .param("offset", PageResponse.offset(page, size))
                .query(this::docRow)
                .list()
                .stream()
                .map(this::toJob)
                .toList();
        return PageResponse.of(items, page, size, total);
    }

    private DocRow docRow(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        OffsetDateTime created = rs.getObject("created_at", OffsetDateTime.class);
        return new DocRow(rs.getObject("id", UUID.class), rs.getString("file_name"), rs.getString("subject_key"),
                rs.getString("sha"), created == null ? null : created.toInstant(),
                rs.getObject("created_by", UUID.class), rs.getString("metadata"));
    }

    private ExportJob toJob(DocRow row) {
        ExportFacts facts = json.readValue(row.metadata(), ExportFacts.class);
        return toJob(row.id(), row.fileName(), row.subjectKey(), row.sha(), row.createdAt(), row.createdBy(), facts);
    }

    private static ExportJob toJob(UUID id, String fileName, String subjectKey, String sha, Instant createdAt,
            UUID createdBy, ExportFacts facts) {
        return new ExportJob(id, facts.target(), facts.period(), facts.version(), ExportJob.READY, id, fileName,
                subjectKey, sha, facts.lineCount(), createdAt, createdBy, facts.mode(), facts.tieOut(),
                facts.scope() == null ? ExportScope.SUBLEDGER : facts.scope(), false);
    }

    // --- journal feed -------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public CursorPage<JournalFeedEntry> feed(UUID entityId, String cursor, String periodCode, int limit) {
        LegalEntity entity = queries.entity(entityId);
        FeedCursor after = FeedCursor.decode(cursor);
        if (periodCode != null) {
            queries.period(entityId, periodCode);
        }
        List<JournalFeedEntry> entries = feedEntries(entity, entity.mode() == EntityMode.FINANCE_OPS, after,
                periodCode, limit + 1);
        if (entries.size() <= limit) {
            return CursorPage.last(entries);
        }
        List<JournalFeedEntry> page = entries.subList(0, limit);
        JournalFeedEntry last = page.get(page.size() - 1);
        return CursorPage.of(page, new FeedCursor(last.postedAt(), last.journalId()).encode());
    }

    record FeedJournal(UUID id, String number, LocalDate documentDate, String periodCode, String eventType,
            String description, Instant createdAt, UUID reverses) {
    }

    record FeedLine(UUID journalId, int lineNo, String accountCode, long amount, String key) {
    }

    private List<JournalFeedEntry> feedEntries(LegalEntity entity, boolean financeOps, FeedCursor after,
            String periodCode, int limit) {
        List<FeedJournal> journals = jdbc.sql("""
                        select j.id, j.number, j.document_date, j.period_code,
                               coalesce(oe.event_type, e.event_type) as event_type, j.description, j.created_at,
                               j.reverses_journal_id
                        from ledger.v_journal j
                        left join ledger.v_business_event e on e.id = j.business_event_id
                        left join ledger.v_journal o on o.id = j.reverses_journal_id
                        left join ledger.v_business_event oe on oe.id = o.business_event_id
                        where j.entity_id = :entity
                          and (cast(:period as text) is null or j.period_code = cast(:period as text))
                          and (cast(:afterAt as timestamptz) is null
                               or (j.created_at, j.id) > (cast(:afterAt as timestamptz), cast(:afterId as uuid)))
                          and not ((:financeOps and coalesce(coalesce(oe.event_type, e.event_type), '')
                                    in (:excludedTypes))
                               or coalesce(oe.event_type, e.event_type) is not distinct from 'GoLiveApproved')
                        order by j.created_at, j.id
                        limit :limit
                        """)
                .param("entity", entity.id())
                .param("period", periodCode)
                .param("afterAt", after == null ? null : OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
                .param("afterId", after == null ? null : after.journalId())
                .param("financeOps", financeOps)
                .param("excludedTypes", FINANCE_OPS_EXCLUDED)
                .param("limit", limit)
                .query((rs, n) -> new FeedJournal(rs.getObject("id", UUID.class), rs.getString("number"),
                        rs.getObject("document_date", LocalDate.class), rs.getString("period_code"),
                        rs.getString("event_type"), rs.getString("description"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("reverses_journal_id", UUID.class)))
                .list();
        if (journals.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<JournalFeedLine>> lines = new LinkedHashMap<>();
        Map<UUID, Long> debits = new LinkedHashMap<>();
        List<UUID> ids = journals.stream().map(FeedJournal::id).toList();
        for (int from = 0; from < ids.size(); from += 1000) {
            List<UUID> chunk = ids.subList(from, Math.min(ids.size(), from + 1000));
            jdbc.sql("""
                            select p.journal_id, p.line_no, a.code, p.functional_amount_minor, p.open_item_key
                            from ledger.v_posting p
                            join ledger.v_account a on a.id = p.account_id
                            where p.entity_id = :entity and p.journal_id in (:ids) and a.exportable
                            order by p.journal_id, p.line_no
                            """)
                    .param("entity", entity.id())
                    .param("ids", chunk)
                    .query((rs, n) -> new FeedLine(rs.getObject("journal_id", UUID.class), rs.getInt("line_no"),
                            rs.getString("code"), rs.getLong("functional_amount_minor"),
                            rs.getString("open_item_key")))
                    .list()
                    .forEach(line -> {
                        lines.computeIfAbsent(line.journalId(), k -> new ArrayList<>()).add(new JournalFeedLine(
                                line.lineNo(), line.accountCode(), Math.max(line.amount(), 0),
                                Math.max(-line.amount(), 0), line.key()));
                        debits.merge(line.journalId(), Math.max(line.amount(), 0), Long::sum);
                    });
        }
        return journals.stream()
                .map(j -> new JournalFeedEntry(j.id(), j.number(), j.documentDate(), j.periodCode(), j.eventType(),
                        j.description(), debits.getOrDefault(j.id(), 0L), entity.functionalCurrency(), j.createdAt(),
                        j.reverses(), lines.getOrDefault(j.id(), List.of())))
                .toList();
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
