package app.mizan.banking.web;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A posting on the money account's ledger account in the book balance at the date but not in the bank balance (a
 * journal of another source, or a banking journal whose line the bank booked after the date).
 *
 * @param amountMinor signed, + = debit to the bank account (money in)
 */
public record ReconciliationBookItemDto(UUID postingId, UUID journalId, String journalNumber, LocalDate documentDate,
        String sourceModule, String description, long amountMinor) {
}
