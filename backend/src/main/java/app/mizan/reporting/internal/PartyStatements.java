package app.mizan.reporting.internal;

import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.reporting.StatementOfAccount;
import app.mizan.reporting.StatementOfAccountLine;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Statement of account of a SUPPLIER or EMPLOYEE party (r2a 6.6, r2-integration 9): {@code ledger.fn_party_statement}
 * with the payables prefixes, in the entity's functional currency; a positive balance is owed to the party when
 * negative (debit + as in the courier statement).
 */
@Service
public class PartyStatements {

    static final String[] PREFIXES = {"BILL", "EMP", "ADV", "SUPADV"};

    private final JdbcClient jdbc;
    private final AppClock clock;
    private final ReportQueries queries;

    PartyStatements(JdbcClient jdbc, AppClock clock, ReportQueries queries) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.queries = queries;
    }

    /** The party's kind, or 404 party_not_found. */
    @Transactional(readOnly = true)
    public String partyKind(UUID partyId) {
        return jdbc.sql("select kind from party where id = :id")
                .param("id", partyId)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new DomainException("party_not_found", "There is no party " + partyId + ".",
                        HttpStatus.NOT_FOUND, Map.of("partyId", partyId.toString())));
    }

    record Row(String rowKind, LocalDate date, UUID postingId, String key, String prefix, long debit, long credit,
            UUID journalId, String journalNumber, String description, String reference) {
    }

    @Transactional(readOnly = true)
    public StatementOfAccount statement(UUID entityId, UUID partyId, LocalDate from, LocalDate to) {
        LegalEntity entity = queries.entity(entityId);
        LocalDate today = clock.today();
        LocalDate end = to != null ? to : today;
        LocalDate start = from != null ? from : end.withDayOfMonth(1);
        if (start.isAfter(end)) {
            throw new DomainException("invalid_range", "from must be on or before to.", HttpStatus.BAD_REQUEST,
                    Map.of("from", start.toString(), "to", end.toString()));
        }
        var party = jdbc.sql("select code, name_en, name_ar from party where id = :id")
                .param("id", partyId)
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)})
                .single();
        String ccy = entity.functionalCurrency();
        List<Row> rows = jdbc.sql("""
                        select s.row_kind, s.document_date, s.posting_id, s.open_item_key, s.key_prefix,
                               s.debit_minor, s.credit_minor, p.journal_id, j.number, coalesce(p.memo, j.description),
                               coalesce(b.vendor_invoice_number, b.number, pay.number)
                        from ledger.fn_party_statement(:party, :from, :to, cast(:prefixes as text[])) s
                        left join ledger.v_posting p on p.id = s.posting_id
                        left join ledger.v_journal j on j.id = p.journal_id
                        left join payables.v_bill b on b.open_item_key = s.open_item_key
                        left join payables.v_payment pay on pay.advance_key = s.open_item_key
                        where s.entity_id = :entity and s.txn_currency = :ccy
                        order by s.row_kind desc, s.document_date, j.created_at, s.posting_id
                        """)
                .param("party", partyId)
                .param("from", start)
                .param("to", end)
                .param("prefixes", PREFIXES)
                .param("entity", entityId)
                .param("ccy", ccy)
                .query((rs, n) -> new Row(rs.getString(1), rs.getObject(2, LocalDate.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getLong(6), rs.getLong(7),
                        rs.getObject(8, UUID.class), rs.getString(9), rs.getString(10), rs.getString(11)))
                .list();
        long opening = 0;
        long balance;
        long debit = 0;
        long credit = 0;
        List<StatementOfAccountLine> lines = new ArrayList<>();
        for (Row row : rows) {
            if (row.rowKind().equals("OPENING")) {
                opening += row.debit() - row.credit();
            }
        }
        balance = opening;
        for (Row row : rows) {
            if (!row.rowKind().equals("MOVEMENT")) {
                continue;
            }
            balance += row.debit() - row.credit();
            debit += row.debit();
            credit += row.credit();
            String[] label = label(row.prefix(), row.debit() - row.credit());
            String ref = row.reference() != null ? row.reference()
                    : row.key() == null ? null : row.key().substring(row.key().indexOf(':') + 1);
            lines.add(new StatementOfAccountLine(row.date(), label[0], label[1], label[2], ref, row.description(),
                    row.journalId(), row.journalNumber(), row.key(), row.debit(), row.credit(), balance));
        }
        return new StatementOfAccount(partyId, party[0], party[1], party[2], "Statement of account", "كشف حساب",
                start, end, today, ccy, opening, opening + debit - credit, debit, credit, lines, List.of());
    }

    /** Document type and its English and Arabic labels by key prefix and direction. */
    static String[] label(String prefix, long net) {
        boolean credit = net < 0;
        return switch (prefix == null ? "" : prefix) {
            case "BILL" -> credit ? new String[] {"BILL", "Bill", "فاتورة"}
                    : new String[] {"PAYMENT", "Payment", "سداد"};
            case "EMP" -> credit ? new String[] {"EXPENSE_CLAIM", "Expense claim", "مطالبة مصروفات"}
                    : new String[] {"PAYMENT", "Payment", "سداد"};
            case "ADV" -> credit ? new String[] {"ADVANCE_SETTLED", "Advance settled", "تسوية سلفة"}
                    : new String[] {"ADVANCE", "Advance", "سلفة"};
            case "SUPADV" -> credit ? new String[] {"PREPAYMENT_APPLIED", "Prepayment applied", "تسوية دفعة مقدمة"}
                    : new String[] {"PREPAYMENT", "Prepayment", "دفعة مقدمة"};
            default -> new String[] {"OTHER", "Other", "أخرى"};
        };
    }
}
