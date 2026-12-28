package app.mizan.ledger.web;

import app.mizan.ledger.JournalKind;
import app.mizan.ledger.LineKind;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.web.CursorPage;
import app.mizan.platform.web.DomainException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Journals (screen 18 drill-down). docs/spec/ledger.md 13. */
@RestController
@Tag(name = LedgerWeb.TAG, description = LedgerWeb.TAG_DESCRIPTION)
public class JournalsController {

    private final JdbcClient jdbc;
    private final EntityContext entities;

    JournalsController(JdbcClient jdbc, EntityContext entities) {
        this.jdbc = jdbc;
        this.entities = entities;
    }

    @GetMapping("/api/journals")
    @PreAuthorize("hasAuthority('ledger:read')")
    @Operation(summary = "List journals of the current entity, newest first (cursor paging)",
            description = "q matches the number or the description; from/to filter the document date.")
    @Transactional(readOnly = true)
    public CursorPage<JournalSummaryDto> list(
            @RequestParam(name = "periodId", required = false) UUID periodId,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "kind", required = false) JournalKind kind,
            @RequestParam(name = "sourceModule", required = false) @Size(max = 40) String sourceModule,
            @RequestParam(name = "businessEventId", required = false) UUID businessEventId,
            @RequestParam(name = "late", required = false) Boolean late,
            @RequestParam(name = "originalPeriodId", required = false) UUID originalPeriodId,
            @RequestParam(name = "q", required = false) @Size(max = 100) String q,
            @RequestParam(name = "cursor", required = false) @Size(max = 200) String cursor,
            @RequestParam(name = "limit", defaultValue = LedgerWeb.DEFAULT_LIMIT) @Min(1) @Max(LedgerWeb.MAX_LIMIT)
            int limit) {
        LegalEntity entity = entities.requireEntity();
        OffsetDateTime afterTs = null;
        UUID afterId = null;
        if (cursor != null) {
            List<String> parts = LedgerCursors.decode(cursor, 2);
            try {
                afterTs = OffsetDateTime.parse(parts.get(0));
                afterId = UUID.fromString(parts.get(1));
            } catch (RuntimeException e) {
                throw LedgerCursors.invalid();
            }
        }
        String query = q == null || q.isBlank() ? null : q.strip().toLowerCase();
        List<Row> rows = jdbc.sql("""
                        select j.id, j.number, j.document_date, j.period_id, fp.code as period_code, j.late, j.kind,
                               j.source_module, j.source_type, j.source_id, j.business_event_id, j.generation,
                               j.reverses_journal_id, r.id as reversed_by, j.description, j.created_at,
                               t.line_count, t.total_debit, j.original_period_id, op.code as original_period_code
                        from ledger.journal j
                        join ledger.fiscal_period fp on fp.id = j.period_id
                        left join ledger.fiscal_period op on op.id = j.original_period_id
                        left join ledger.journal r on r.reverses_journal_id = j.id
                        cross join lateral (select count(*) as line_count,
                                                   coalesce(sum(greatest(p.functional_amount_minor, 0)), 0) as total_debit
                                            from ledger.posting p where p.journal_id = j.id) t
                        where j.entity_id = :entity
                          and (cast(:periodId as uuid) is null or j.period_id = cast(:periodId as uuid))
                          and (cast(:from as date) is null or j.document_date >= cast(:from as date))
                          and (cast(:to as date) is null or j.document_date <= cast(:to as date))
                          and (cast(:kind as text) is null or j.kind = cast(:kind as text))
                          and (cast(:module as text) is null or j.source_module = cast(:module as text))
                          and (cast(:event as uuid) is null or j.business_event_id = cast(:event as uuid))
                          and (cast(:late as boolean) is null or j.late = cast(:late as boolean))
                          and (cast(:original as uuid) is null or j.original_period_id = cast(:original as uuid))
                          and (cast(:q as text) is null or strpos(lower(coalesce(j.number, '')), cast(:q as text)) > 0
                               or strpos(lower(j.description), cast(:q as text)) > 0)
                          and (cast(:afterTs as timestamptz) is null
                               or (j.created_at, j.id) < (cast(:afterTs as timestamptz), cast(:afterId as uuid)))
                        order by j.created_at desc, j.id desc
                        limit :limit
                        """)
                .param("entity", entity.id()).param("periodId", periodId).param("from", from).param("to", to)
                .param("kind", kind == null ? null : kind.name()).param("module", sourceModule)
                .param("event", businessEventId).param("late", late).param("original", originalPeriodId).param("q", query)
                .param("afterTs", afterTs).param("afterId", afterId).param("limit", limit + 1)
                .query((rs, n) -> new Row(new JournalSummaryDto(rs.getObject("id", UUID.class),
                        rs.getString("number"), rs.getObject("document_date", LocalDate.class),
                        rs.getObject("period_id", UUID.class), rs.getString("period_code"), rs.getBoolean("late"),
                        JournalKind.valueOf(rs.getString("kind")), rs.getString("source_module"),
                        rs.getString("source_type"), rs.getObject("source_id", UUID.class),
                        rs.getObject("business_event_id", UUID.class), (Integer) rs.getObject("generation"),
                        rs.getObject("reverses_journal_id", UUID.class), rs.getObject("reversed_by", UUID.class),
                        rs.getString("description"), rs.getInt("line_count"), rs.getLong("total_debit"),
                        entity.functionalCurrency(), rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("original_period_id", UUID.class), rs.getString("original_period_code")),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .list();
        if (rows.size() <= limit) {
            return CursorPage.last(rows.stream().map(Row::dto).toList());
        }
        Row last = rows.get(limit - 1);
        return CursorPage.of(rows.subList(0, limit).stream().map(Row::dto).toList(),
                LedgerCursors.encode(last.createdAt(), last.dto().id()));
    }

    private record Row(JournalSummaryDto dto, OffsetDateTime createdAt) {
    }

    @GetMapping("/api/journals/{id}")
    @PreAuthorize("hasAuthority('ledger:read')")
    @Operation(summary = "Get a journal with its lines")
    @Transactional(readOnly = true)
    public JournalDto get(@PathVariable("id") UUID id) {
        LegalEntity entity = entities.requireEntity();
        String ccy = entity.functionalCurrency();
        List<JournalLineDto> lines = jdbc.sql("""
                        select p.id, p.line_no, p.account_id, a.code, a.name_en, a.name_ar, p.txn_currency,
                               p.txn_amount_minor, p.functional_amount_minor, p.fx_rate_id, p.open_item_key, p.party_id,
                               p.line_kind, p.tax_code, p.memo
                        from ledger.posting p join ledger.account a on a.id = p.account_id
                        where p.journal_id = :id and p.entity_id = :entity
                        order by p.line_no
                        """)
                .param("id", id).param("entity", entity.id())
                .query((rs, n) -> {
                    long functional = rs.getLong("functional_amount_minor");
                    return new JournalLineDto(rs.getObject("id", UUID.class), rs.getInt("line_no"),
                            rs.getObject("account_id", UUID.class), rs.getString("code"), rs.getString("name_en"),
                            rs.getString("name_ar"), rs.getString("txn_currency"), rs.getLong("txn_amount_minor"),
                            functional, ccy, Math.max(functional, 0), Math.max(-functional, 0),
                            rs.getObject("fx_rate_id", UUID.class), rs.getString("open_item_key"),
                            rs.getObject("party_id", UUID.class), LineKind.valueOf(rs.getString("line_kind")),
                            rs.getString("tax_code"), rs.getString("memo"));
                })
                .list();
        long totalDebit = lines.stream().mapToLong(JournalLineDto::debitMinor).sum();
        return jdbc.sql("""
                        select j.*, fp.code as period_code, op.code as original_period_code, e.event_key,
                               r.id as reversed_by, rs.code as ruleset_code
                        from ledger.journal j
                        join ledger.fiscal_period fp on fp.id = j.period_id
                        left join ledger.fiscal_period op on op.id = j.original_period_id
                        left join ledger.business_event e on e.id = j.business_event_id
                        left join ledger.journal r on r.reverses_journal_id = j.id
                        left join posting.posting_ruleset rs on rs.id = j.ruleset_id
                        where j.id = :id and j.entity_id = :entity
                        """)
                .param("id", id).param("entity", entity.id())
                .query((rs, n) -> journal(rs, ccy, totalDebit, lines))
                .optional()
                .orElseThrow(() -> new DomainException("journal_not_found", "Journal " + id + " was not found",
                        HttpStatus.NOT_FOUND));
    }

    private static JournalDto journal(ResultSet rs, String ccy, long totalDebit, List<JournalLineDto> lines)
            throws SQLException {
        OffsetDateTime numberedAt = rs.getObject("numbered_at", OffsetDateTime.class);
        Instant numbered = numberedAt == null ? null : numberedAt.toInstant();
        return new JournalDto(rs.getObject("id", UUID.class), rs.getString("number"),
                rs.getObject("document_date", LocalDate.class), rs.getObject("period_id", UUID.class),
                rs.getString("period_code"), rs.getBoolean("late"), rs.getObject("original_period_id", UUID.class),
                rs.getString("original_period_code"), JournalKind.valueOf(rs.getString("kind")),
                rs.getString("source_module"), rs.getString("source_type"), rs.getObject("source_id", UUID.class),
                rs.getObject("business_event_id", UUID.class), rs.getString("event_key"),
                (Integer) rs.getObject("generation"), rs.getObject("reverses_journal_id", UUID.class),
                rs.getObject("reversed_by", UUID.class), rs.getObject("ruleset_id", UUID.class),
                rs.getString("ruleset_code"), (Integer) rs.getObject("ruleset_version"), rs.getString("rule_id"),
                rs.getString("description"), totalDebit, ccy, numbered, rs.getObject("posted_by", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(), lines);
    }
}
