package app.mizan.payables.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PaymentRequest(
        String kind,
        String method,
        UUID partyId,
        String currency,
        long amountMinor,
        String purpose,
        LocalDate neededBy,
        UUID moneyAccountId,
        List<AllocationDto> allocations) {
}
