package app.mizan.payables.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.UUID;

/** One {@code payables.payment} row with the derived keys of {@code payables.v_payment}. */
record PaymentRow(UUID id, UUID entityId, String number, String kind, String method, String state, UUID partyId,
        UUID refundId, UUID runId, String runNumber, UUID moneyAccountId, UUID partyBankAccountId, String currency,
        long grossMinor, long discountMinor, long whtMinor, long amountMinor, String purpose, LocalDate neededBy,
        String chequeNumber, LocalDate chequeDate, UUID requestedBy, UUID approvalRequestId, LocalDate releasedOn,
        LocalDate clearedOn, String allocations, long advanceSettledMinor, long advanceReturnedMinor,
        String inTransitKey, String advanceKey, String vouchers, int version) {

    static final String SELECT = """
            select p.id, p.entity_id, p.number, p.kind, p.method, p.state, p.party_id, p.refund_id, p.run_id,
                   r.number as run_number, p.money_account_id, p.party_bank_account_id, p.currency, p.gross_minor,
                   p.discount_minor, p.wht_minor, p.amount_minor, p.purpose, p.needed_by, p.cheque_number,
                   p.cheque_date, p.requested_by, p.approval_request_id, p.released_on, p.cleared_on,
                   p.allocations::text as allocations, p.advance_settled_minor, p.advance_returned_minor,
                   v.in_transit_key, v.advance_key, p.vouchers::text as vouchers, p.version
            from payables.payment p
                     left join payables.payment_run r on r.id = p.run_id
                     left join payables.v_payment v on v.id = p.id
            """;

    static PaymentRow map(ResultSet rs, int n) throws SQLException {
        return new PaymentRow(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                rs.getString("number"), rs.getString("kind"), rs.getString("method"), rs.getString("state"),
                rs.getObject("party_id", UUID.class), rs.getObject("refund_id", UUID.class),
                rs.getObject("run_id", UUID.class), rs.getString("run_number"),
                rs.getObject("money_account_id", UUID.class), rs.getObject("party_bank_account_id", UUID.class),
                rs.getString("currency"), rs.getLong("gross_minor"), rs.getLong("discount_minor"),
                rs.getLong("wht_minor"), rs.getLong("amount_minor"), rs.getString("purpose"),
                rs.getObject("needed_by", LocalDate.class), rs.getString("cheque_number"),
                rs.getObject("cheque_date", LocalDate.class), rs.getObject("requested_by", UUID.class),
                rs.getObject("approval_request_id", UUID.class), rs.getObject("released_on", LocalDate.class),
                rs.getObject("cleared_on", LocalDate.class), rs.getString("allocations"),
                rs.getLong("advance_settled_minor"), rs.getLong("advance_returned_minor"),
                rs.getString("in_transit_key"), rs.getString("advance_key"), rs.getString("vouchers"),
                rs.getInt("version"));
    }

    long advanceOpenMinor() {
        return "ADVANCE".equals(kind) || "PREPAYMENT".equals(kind)
                ? amountMinor - advanceSettledMinor - advanceReturnedMinor : 0;
    }
}
