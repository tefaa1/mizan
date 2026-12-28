package app.mizan.banking.web;

import app.mizan.banking.BankLineState;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A bank line in the bank balance at the date but not (yet) in the book balance.
 *
 * @param reason {@code unmatched}, {@code in_review}, {@code ambiguous}, {@code approved_not_posted},
 *               {@code categorized_not_posted} or {@code booked_after_date}
 */
public record ReconciliationBankItemDto(UUID bankLineId, LocalDate bookingDate, LocalDate valueDate, String narration,
        String reference, long amountMinor, BankLineState state, String reason) {
}
