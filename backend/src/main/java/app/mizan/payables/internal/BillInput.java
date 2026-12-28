package app.mizan.payables.internal;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** What creates or replaces a bill: B3, a portal upload or claim, or an e-document draft. */
record BillInput(String kind, UUID partyId, String vendorInvoiceNumber, LocalDate billDate, LocalDate receivedOn,
        LocalDate dueDate, String currency, String category, String description, UUID relatedBillId,
        UUID advancePaymentId, String consignmentRef, UUID eInvoiceDocumentId, String issuerTaxId, String issuerName,
        List<Line> lines) {

    record Line(String description, String itemCode, String sku, BigDecimal quantity, Long unitPriceMinor,
            long netMinor, String taxCode, Long vatMinor, String vatTreatment, UUID accountId, String costCenter,
            String expenseCategory, String costComponent, UUID receiptDocumentId, LocalDate spentOn) {
    }
}
