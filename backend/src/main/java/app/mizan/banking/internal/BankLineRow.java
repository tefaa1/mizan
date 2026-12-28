package app.mizan.banking.internal;

import app.mizan.banking.BankLineCategory;
import app.mizan.banking.BankLineState;
import app.mizan.banking.matching.LineView;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.UUID;

/** One {@code banking.bank_line} row. */
record BankLineRow(
        UUID id,
        UUID entityId,
        UUID moneyAccountId,
        UUID statementId,
        UUID statementLineId,
        int lineNo,
        LocalDate bookingDate,
        LocalDate valueDate,
        long amountMinor,
        String currency,
        String narration,
        String narrationNormalized,
        String reference,
        String referenceNormalized,
        String bankReference,
        String transactionCode,
        BankLineState state,
        BankLineCategory category,
        String categoryReference,
        UUID bankRuleId,
        Integer bankRuleVersion,
        UUID matchGroupId,
        int version) {

    static final String COLUMNS = """
            l.id, l.entity_id, l.money_account_id, l.statement_id, l.statement_line_id, l.line_no, l.booking_date,
            l.value_date, l.amount_minor, l.currency, l.narration, l.narration_normalized, l.reference,
            l.reference_normalized, l.bank_reference, l.transaction_code, l.state, l.category, l.category_reference,
            l.bank_rule_id, l.bank_rule_version, l.match_group_id, l.version""";

    static BankLineRow map(ResultSet rs, int row) throws SQLException {
        String category = rs.getString("category");
        return new BankLineRow(
                rs.getObject("id", UUID.class),
                rs.getObject("entity_id", UUID.class),
                rs.getObject("money_account_id", UUID.class),
                rs.getObject("statement_id", UUID.class),
                rs.getObject("statement_line_id", UUID.class),
                rs.getInt("line_no"),
                Sql.date(rs, "booking_date"),
                Sql.date(rs, "value_date"),
                rs.getLong("amount_minor"),
                rs.getString("currency").trim(),
                rs.getString("narration"),
                rs.getString("narration_normalized"),
                rs.getString("reference"),
                rs.getString("reference_normalized"),
                rs.getString("bank_reference"),
                rs.getString("transaction_code"),
                BankLineState.valueOf(rs.getString("state")),
                category == null ? null : BankLineCategory.valueOf(category),
                rs.getString("category_reference"),
                rs.getObject("bank_rule_id", UUID.class),
                Sql.nullableInt(rs, "bank_rule_version"),
                rs.getObject("match_group_id", UUID.class),
                rs.getInt("version"));
    }

    LineView toLineView() {
        return new LineView(id, statementId, lineNo, bookingDate, valueDate, amountMinor, currency, narration,
                narrationNormalized, reference, referenceNormalized);
    }

    RuleMatcher.Line toRuleLine() {
        return new RuleMatcher.Line(moneyAccountId, amountMinor, narration, narrationNormalized, reference);
    }
}
