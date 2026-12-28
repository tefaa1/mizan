package app.mizan.banking.web;

import java.time.LocalDate;
import java.util.UUID;

/** A cash count of a cash box ({@code banking.v_cash_count}, r2a 3, 7.6); state BALANCED or VARIANCE_*. */
public record CashCountDto(
        UUID statementId,
        String number,
        UUID moneyAccountId,
        LocalDate countedOn,
        long countedMinor,
        long bookMinor,
        long varianceMinor,
        String state,
        UUID approvalRequestId,
        UUID countedBy) {
}
