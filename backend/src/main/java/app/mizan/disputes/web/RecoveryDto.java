package app.mizan.disputes.web;

import app.mizan.disputes.RecoveryKind;
import app.mizan.disputes.RecoveryState;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A recovery of a claim. Amounts are minor units of {@code currency}.
 *
 * @param amountMinor         gross amount (net + VAT)
 * @param allocatedMinor      allocated to the claim's lines; the rest is unallocated
 * @param receivableKey       open-item key the ClaimRecovered posting debits
 * @param approvalRequestId   the LUMP_SUM_ALLOCATION approval of a lump sum
 * @param allocations         allocations made
 * @param proposedAllocations a pending lump sum's largest-remainder proposal (empty otherwise)
 */
public record RecoveryDto(
        UUID id,
        RecoveryKind kind,
        RecoveryState state,
        String documentNumber,
        LocalDate documentDate,
        String currency,
        long netMinor,
        long vatMinor,
        long amountMinor,
        long allocatedMinor,
        String receivableKey,
        UUID attachmentDocumentId,
        UUID approvalRequestId,
        LocalDate recordedOn,
        String note,
        List<RecoveryAllocationDto> allocations,
        List<RecoveryAllocationDto> proposedAllocations) {
}
