package app.mizan.payables.web;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PaymentSummary(
        UUID id,
        String number,
        String kind,
        String method,
        String state,
        UUID partyId,
        String partyName,
        UUID runId,
        String runNumber,
        String currency,
        long grossMinor,
        long discountMinor,
        long whtMinor,
        long amountMinor,
        LocalDate neededBy,
        String chequeNumber,
        LocalDate releasedOn,
        LocalDate clearedOn,
        int version) {
}
