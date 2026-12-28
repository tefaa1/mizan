package app.mizan.banking.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The bank reconciliation statement of one money account at a date (PRODUCT 4.2 step 7):
 * {@code bankBalance - bankNotInBook + bookNotInBank - bookBalance = unexplainedDifference}; zero unexplained difference
 * is a close check (R2b).
 *
 * @param statementCoveredThrough the last day the processed statements cover; a later asOf is answered up to that day
 *                                (bankBalanceMinor) and flagged by {@code complete = false}
 * @param bankBalanceMinor        opening balance + bank lines booked up to asOf
 * @param bookBalanceMinor        the ledger account's balance at asOf (ledger.fn_account_balances)
 * @param complete                true when statements cover asOf
 */
public record ReconciliationStatementDto(
        UUID moneyAccountId,
        String moneyAccountCode,
        String currency,
        LocalDate asOf,
        LocalDate statementCoveredThrough,
        boolean complete,
        long bankBalanceMinor,
        long bookBalanceMinor,
        List<ReconciliationBankItemDto> bankNotInBook,
        long bankNotInBookMinor,
        List<ReconciliationBookItemDto> bookNotInBank,
        long bookNotInBankMinor,
        long unexplainedDifferenceMinor,
        boolean reconciled) {
}
