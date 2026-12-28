package app.mizan.payables.web;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PaymentEventRequest(
        String type,
        LocalDate occurredOn,
        Long amountMinor,
        UUID moneyAccountId,
        String chequeNumber,
        String reason) {
}
