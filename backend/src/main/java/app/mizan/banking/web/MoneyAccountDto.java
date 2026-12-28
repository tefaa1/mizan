package app.mizan.banking.web;

import app.mizan.banking.MoneyAccountKind;
import app.mizan.banking.MoneyAccountState;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A money account with its statement position and line counts ({@code GET /api/money-accounts}).
 *
 * @param lastClosingBalanceMinor closing balance of the latest processed statement (null before the first one)
 * @param statementGapMinor       sum of accepted STATEMENT_GAP differences
 * @param unmatchedCount          UNMATCHED lines (the workbench's to-do)
 * @param proposedCount           lines held by a PROPOSED group (in review or ambiguous)
 */
public record MoneyAccountDto(
        UUID id,
        String code,
        MoneyAccountKind kind,
        String name,
        UUID bankPartyId,
        String bankName,
        String currency,
        String ibanLast4,
        UUID ledgerAccountId,
        long openingBalanceMinor,
        LocalDate openingDate,
        MoneyAccountState state,
        UUID lastStatementId,
        LocalDate lastStatementEndDate,
        Long lastClosingBalanceMinor,
        long statementGapMinor,
        long unmatchedCount,
        long proposedCount,
        int version,
        Long cashBalanceMinor,
        UUID custodianUserId,
        UUID settledByMoneyAccountId,
        String fileFormat,
        java.util.List<CashCountDto> counts) {
}
