package app.mizan.payables;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code BillApproved} (r2a 4.2): key {@code BillApproved:{billId}}, document date = billDate. CreditNoteApproved uses the same shape with kind CREDIT_NOTE and relatedBillId.
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record BillApproved(
        UUID billId,
        String number,
        String kind,
        UUID partyId,
        String vendorInvoiceNumber,
        LocalDate billDate,
        LocalDate dueDate,
        String currency,
        String apAccountKey,
        String openItemKey,
        long totalMinor,
        long payableMinor,
        List<Line> lines,
        AdvanceSettlement advanceSettlement,
        UUID relatedBillId) {

    /** One coded line. */
    public record Line(
            int lineNo,
            UUID accountId,
            long netMinor,
            long vatMinor,
            long rcVatMinor,
            String taxCode,
            String vatTreatment,
            String costCenter) {
    }

    /** The advance a claim is settled against. */
    public record AdvanceSettlement(
            UUID advancePaymentId,
            String advanceKey,
            long amountMinor) {
    }
}
