package app.mizan.ledger.web;

import java.time.LocalDate;
import java.util.UUID;

/**
 * One posting of an account's GL detail (screen 19), oldest first. Signed amounts (+ = debit); functional amounts in
 * {@code currency}; {@code runningBalanceMinor}: the account's functional balance after this posting, continued across
 * pages by the cursor.
 */
public record GlDetailLineDto(
        UUID postingId,
        UUID journalId,
        String journalNumber,
        LocalDate documentDate,
        String periodCode,
        boolean late,
        int lineNo,
        String description,
        String txnCurrency,
        long txnAmountMinor,
        long functionalAmountMinor,
        String currency,
        long debitMinor,
        long creditMinor,
        long runningBalanceMinor,
        String openItemKey,
        UUID partyId,
        String sourceModule,
        String sourceType,
        UUID sourceId) {
}
