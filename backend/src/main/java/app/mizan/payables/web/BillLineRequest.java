package app.mizan.payables.web;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record BillLineRequest(
        int lineNo,
        String description,
        String itemCode,
        String sku,
        BigDecimal quantity,
        Long unitPriceMinor,
        long netMinor,
        String taxCode,
        Long vatMinor,
        String vatTreatment,
        UUID accountId,
        String costCenter,
        String expenseCategory,
        String costComponent,
        UUID receiptDocumentId) {
}
