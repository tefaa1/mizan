package app.mizan.payables.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record BillUpsertRequest(
        String kind,
        UUID partyId,
        String vendorInvoiceNumber,
        LocalDate billDate,
        LocalDate receivedOn,
        LocalDate dueDate,
        String currency,
        String category,
        String description,
        UUID relatedBillId,
        UUID advancePaymentId,
        boolean acknowledgeDuplicates,
        List<BillLineRequest> lines,
        String consignmentRef) {
}
