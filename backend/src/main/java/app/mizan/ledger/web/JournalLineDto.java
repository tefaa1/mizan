package app.mizan.ledger.web;

import app.mizan.ledger.LineKind;
import java.util.UUID;

/**
 * One journal line. Signed amounts are + = debit: {@code txnAmountMinor} in {@code txnCurrency},
 * {@code functionalAmountMinor} in {@code functionalCurrency}; {@code debitMinor}/{@code creditMinor} split the
 * functional amount for display.
 */
public record JournalLineDto(
        UUID id,
        int lineNo,
        UUID accountId,
        String accountCode,
        String accountNameEn,
        String accountNameAr,
        String txnCurrency,
        long txnAmountMinor,
        long functionalAmountMinor,
        String functionalCurrency,
        long debitMinor,
        long creditMinor,
        UUID fxRateId,
        String openItemKey,
        UUID partyId,
        LineKind lineKind,
        String taxCode,
        String memo) {
}
