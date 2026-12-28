package app.mizan.payables.web;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record BillSummary(
        UUID id,
        String number,
        String kind,
        String state,
        UUID partyId,
        String partyName,
        String vendorInvoiceNumber,
        LocalDate billDate,
        LocalDate dueDate,
        String currency,
        long totalMinor,
        long openMinor,
        String evidenceStatus,
        boolean onHold,
        String source,
        int version) {
}
