package app.mizan.ledger.web;

import app.mizan.ledger.AccountType;
import app.mizan.ledger.Side;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.CursorPage;
import app.mizan.platform.web.DomainException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Trial balance (screen 19) and GL detail. docs/spec/ledger.md 10.3 and 13. */
@RestController
@Tag(name = LedgerWeb.TAG, description = LedgerWeb.TAG_DESCRIPTION)
public class LedgerReportsController {

    private final JdbcClient jdbc;
    private final EntityContext entities;
    private final AppClock clock;

    LedgerReportsController(JdbcClient jdbc, EntityContext entities, AppClock clock) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.clock = clock;
    }

    @GetMapping("/api/ledger/trial-balance")
    @PreAuthorize("hasAuthority('ledger:read')")
    @Operation(summary = "Trial balance of the current entity as of a business date (default today)",
            description = "Net presentation per postable account: debit = max(balance, 0), credit = max(-balance, 0).")
    @Transactional(readOnly = true)
    public TrialBalanceDto trialBalance(
            @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate asOf,
            @RequestParam(name = "includeZero", defaultValue = "false") boolean includeZero) {
        LegalEntity entity = entities.requireEntity();
        LocalDate date = asOf != null ? asOf : clock.today();
        List<TrialBalanceLineDto> lines = jdbc.sql("""
                        select a.id, a.code, a.system_key, a.name_en, a.name_ar, a.type, a.normal_side, a.parent_id,
                               b.balance_minor
                        from ledger.fn_account_balances(:entity, :asOf) b
                        join ledger.account a on a.id = b.account_id
                        where :includeZero or b.balance_minor <> 0
                        order by a.code
                        """)
                .param("entity", entity.id()).param("asOf", date).param("includeZero", includeZero)
                .query((rs, n) -> {
                    long balance = rs.getLong("balance_minor");
                    return new TrialBalanceLineDto(rs.getObject("id", UUID.class), rs.getString("code"),
                            rs.getString("system_key"), rs.getString("name_en"), rs.getString("name_ar"),
                            AccountType.valueOf(rs.getString("type")), Side.valueOf(rs.getString("normal_side")),
                            rs.getObject("parent_id", UUID.class), Math.max(balance, 0), Math.max(-balance, 0),
                            balance);
                })
                .list();
        long debit = lines.stream().mapToLong(TrialBalanceLineDto::debitMinor).sum();
        long credit = lines.stream().mapToLong(TrialBalanceLineDto::creditMinor).sum();
        return new TrialBalanceDto(entity.id(), date, entity.functionalCurrency(), lines, debit, credit,
                debit == credit);
    }

    @GetMapping("/api/ledger/gl-detail")
    @PreAuthorize("hasAuthority('ledger:read')")
    @Operation(summary = "GL detail of one account with a running balance (cursor paging)",
            description = "accountId or accountCode is required; from/to filter the document date (to defaults to "
                    + "today); the running balance starts at the balance as of the day before from.")
    @Transactional(readOnly = true)
    public CursorPage<GlDetailLineDto> glDetail(
            @RequestParam(name = "accountId", required = false) UUID accountId,
            @RequestParam(name = "accountCode", required = false) @Pattern(regexp = "^[0-9A-Z][0-9A-Z._-]{0,19}$")
            String accountCode,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "openItemKey", required = false) @Size(max = 200) String openItemKey,
            @RequestParam(name = "cursor", required = false) @Size(max = 200) String cursor,
            @RequestParam(name = "limit", defaultValue = "100") @Min(1) @Max(500) int limit) {
        LegalEntity entity = entities.requireEntity();
        if (accountId == null && accountCode == null) {
            throw new DomainException("account_required", "Give accountId or accountCode.", HttpStatus.BAD_REQUEST);
        }
        UUID account = jdbc.sql("""
                        select id from ledger.account
                        where entity_id = :entity
                          and (cast(:id as uuid) is null or id = cast(:id as uuid))
                          and (cast(:code as text) is null or code = cast(:code as text))
                        """)
                .param("entity", entity.id()).param("id", accountId).param("code", accountCode)
                .query(UUID.class).optional()
                .orElseThrow(() -> new DomainException("account_not_found", "The account was not found.",
                        HttpStatus.NOT_FOUND));
        LocalDate end = to != null ? to : clock.today();
        long opening = 0;
        if (from != null && openItemKey == null) {
            opening = jdbc.sql("""
                            select coalesce((select balance_minor from ledger.fn_account_balances(:entity, :asOf)
                                             where account_id = :account), 0)
                            """)
                    .param("entity", entity.id()).param("asOf", from.minusDays(1)).param("account", account)
                    .query(Long.class).single();
        } else if (from != null) {
            opening = jdbc.sql("""
                            select coalesce(sum(functional_amount_minor), 0) from ledger.posting
                            where entity_id = :entity and account_id = :account and open_item_key = :key
                              and document_date < :from
                            """)
                    .param("entity", entity.id()).param("account", account).param("key", openItemKey)
                    .param("from", from).query(Long.class).single();
        }
        LocalDate afterDate = null;
        OffsetDateTime afterTs = null;
        UUID afterJournal = null;
        Integer afterLine = null;
        if (cursor != null) {
            List<String> parts = LedgerCursors.decode(cursor, 4);
            try {
                afterDate = LocalDate.parse(parts.get(0));
                afterTs = OffsetDateTime.parse(parts.get(1));
                afterJournal = UUID.fromString(parts.get(2));
                afterLine = Integer.parseInt(parts.get(3));
            } catch (RuntimeException e) {
                throw LedgerCursors.invalid();
            }
        }
        String ccy = entity.functionalCurrency();
        List<Row> rows = jdbc.sql("""
                        select * from (
                            select p.id, p.journal_id, j.number, p.document_date, fp.code as period_code, j.late,
                                   p.line_no, coalesce(p.memo, j.description) as description, p.txn_currency,
                                   p.txn_amount_minor, p.functional_amount_minor, p.open_item_key, p.party_id,
                                   j.source_module, j.source_type, j.source_id, j.created_at,
                                   :opening + sum(p.functional_amount_minor) over (
                                       order by p.document_date, j.created_at, p.journal_id, p.line_no
                                       rows between unbounded preceding and current row) as running
                            from ledger.posting p
                            join ledger.journal j on j.id = p.journal_id
                            join ledger.fiscal_period fp on fp.id = p.period_id
                            where p.entity_id = :entity and p.account_id = :account
                              and (cast(:from as date) is null or p.document_date >= cast(:from as date))
                              and p.document_date <= :to
                              and (cast(:key as text) is null or p.open_item_key = cast(:key as text))
                        ) x
                        where cast(:afterDate as date) is null
                           or (x.document_date, x.created_at, x.journal_id, x.line_no)
                              > (cast(:afterDate as date), cast(:afterTs as timestamptz), cast(:afterJournal as uuid),
                                 cast(:afterLine as int))
                        order by x.document_date, x.created_at, x.journal_id, x.line_no
                        limit :limit
                        """)
                .param("opening", opening).param("entity", entity.id()).param("account", account)
                .param("from", from).param("to", end).param("key", openItemKey)
                .param("afterDate", afterDate).param("afterTs", afterTs).param("afterJournal", afterJournal)
                .param("afterLine", afterLine).param("limit", limit + 1)
                .query((rs, n) -> {
                    long functional = rs.getLong("functional_amount_minor");
                    return new Row(new GlDetailLineDto(rs.getObject("id", UUID.class),
                            rs.getObject("journal_id", UUID.class), rs.getString("number"),
                            rs.getObject("document_date", LocalDate.class), rs.getString("period_code"),
                            rs.getBoolean("late"), rs.getInt("line_no"), rs.getString("description"),
                            rs.getString("txn_currency"), rs.getLong("txn_amount_minor"), functional, ccy,
                            Math.max(functional, 0), Math.max(-functional, 0), rs.getLong("running"),
                            rs.getString("open_item_key"), rs.getObject("party_id", UUID.class),
                            rs.getString("source_module"), rs.getString("source_type"),
                            rs.getObject("source_id", UUID.class)), rs.getObject("created_at", OffsetDateTime.class));
                })
                .list();
        if (rows.size() <= limit) {
            return CursorPage.last(rows.stream().map(Row::dto).toList());
        }
        Row last = rows.get(limit - 1);
        return CursorPage.of(rows.subList(0, limit).stream().map(Row::dto).toList(),
                LedgerCursors.encode(last.dto().documentDate(), last.createdAt(), last.dto().journalId(),
                        last.dto().lineNo()));
    }

    private record Row(GlDetailLineDto dto, OffsetDateTime createdAt) {
    }
}
