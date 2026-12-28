package app.mizan.ledger.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Trial balance of the current entity as of a business date (screen 19), from {@code ledger.fn_account_balances}:
 * frozen balances of closed periods plus live postings. {@code balanced}: total debits equal total credits.
 */
public record TrialBalanceDto(
        UUID entityId,
        LocalDate asOf,
        String currency,
        List<TrialBalanceLineDto> lines,
        long totalDebitMinor,
        long totalCreditMinor,
        boolean balanced) {
}
