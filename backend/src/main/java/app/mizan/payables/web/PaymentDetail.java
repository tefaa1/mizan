package app.mizan.payables.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PaymentDetail(
        UUID id,
        String number,
        String kind,
        String method,
        String state,
        UUID partyId,
        String partyName,
        UUID refundId,
        UUID runId,
        String runNumber,
        UUID moneyAccountId,
        String currency,
        long grossMinor,
        long discountMinor,
        long whtMinor,
        long amountMinor,
        String purpose,
        LocalDate neededBy,
        String chequeNumber,
        LocalDate chequeDate,
        String inTransitKey,
        String advanceKey,
        long advanceOpenMinor,
        UUID approvalRequestId,
        LocalDate releasedOn,
        LocalDate presentedOn,
        LocalDate clearedOn,
        LocalDate failedOn,
        String failureReason,
        UUID matchGroupId,
        List<AllocationDto> allocations,
        int version) {
}
