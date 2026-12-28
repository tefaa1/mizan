package app.mizan.payables.web;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PaymentRunSummary(
        UUID id,
        String number,
        String state,
        UUID moneyAccountId,
        String currency,
        LocalDate proposedOn,
        LocalDate valueDate,
        long totalMinor,
        long transferTotalMinor,
        long chequeTotalMinor,
        int paymentCount,
        int version) {
}
