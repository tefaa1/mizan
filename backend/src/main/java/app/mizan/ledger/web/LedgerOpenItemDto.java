package app.mizan.ledger.web;

import app.mizan.ledger.Side;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One open item (balance = sum of its postings). {@code balanceMinor} and {@code originalMinor} are signed, + = debit,
 * in {@code currency}; {@code ageBusinessDays}: business days from {@code openedOn} to the business date on the entity
 * calendar (null when closed).
 */
public record LedgerOpenItemDto(
        UUID id,
        UUID accountId,
        String accountCode,
        String accountSystemKey,
        String itemKey,
        String keyPrefix,
        Side side,
        long balanceMinor,
        long originalMinor,
        String currency,
        UUID partyId,
        LocalDate openedOn,
        LocalDate lastMovementOn,
        LocalDate closedOn,
        Integer ageBusinessDays) {
}
