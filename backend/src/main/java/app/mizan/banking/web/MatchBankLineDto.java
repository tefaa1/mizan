package app.mizan.banking.web;

import java.time.LocalDate;
import java.util.UUID;

/** A bank line inside a match group. */
public record MatchBankLineDto(UUID bankLineId, int lineNo, LocalDate bookingDate, LocalDate valueDate,
        long amountMinor, String narration, String reference) {
}
