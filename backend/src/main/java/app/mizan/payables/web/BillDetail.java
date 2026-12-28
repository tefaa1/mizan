package app.mizan.payables.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record BillDetail(
        UUID id,
        String number,
        String kind,
        String state,
        UUID partyId,
        String partyKind,
        String partyName,
        String vendorInvoiceNumber,
        LocalDate billDate,
        LocalDate receivedOn,
        LocalDate dueDate,
        String currency,
        String category,
        String description,
        long netMinor,
        long vatMinor,
        long rcVatMinor,
        long totalMinor,
        long allocatedMinor,
        long clearedMinor,
        long settledExternallyMinor,
        long openMinor,
        String whtTaxCode,
        String source,
        UUID eInvoiceDocumentId,
        String evidenceStatus,
        UUID advancePaymentId,
        UUID relatedBillId,
        boolean onHold,
        String holdReason,
        String consignmentRef,
        JsonNode duplicateSuspects,
        JsonNode policyFlags,
        UUID approvalRequestId,
        LocalDate approvedOn,
        LocalDate paidOn,
        LocalDate voidedOn,
        UUID scheduledRunId,
        List<UUID> attachmentDocumentIds,
        List<BillLineDto> lines,
        int version) {
}
