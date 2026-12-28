package app.mizan.payables.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.UUID;

/** One {@code payables.bill} row (the columns the services use). */
record BillRow(UUID id, UUID entityId, String number, String kind, String state, UUID partyId, String partyKind,
        String vendorInvoiceNumber, LocalDate billDate, LocalDate dueDate, String currency, String category,
        long netMinor, long vatMinor, long rcVatMinor, long totalMinor, long allocatedMinor, long clearedMinor,
        long settledExternallyMinor, String whtTaxCode, long earlyDiscountMinor, LocalDate earlyDiscountUntil,
        String source, UUID eInvoiceDocumentId, String evidenceStatus, UUID advancePaymentId, UUID relatedBillId,
        boolean onHold, UUID approvalRequestId, UUID scheduledRunId, UUID createdBy, int version) {

    static final String COLUMNS = """
            id, entity_id, number, kind, state, party_id, party_kind, vendor_invoice_number, bill_date, due_date,
            currency, category, net_minor, vat_minor, rc_vat_minor, total_minor, allocated_minor, cleared_minor,
            settled_externally_minor, wht_tax_code, early_discount_minor, early_discount_until, source,
            e_invoice_document_id, evidence_status, advance_payment_id, related_bill_id, on_hold, approval_request_id,
            scheduled_run_id, created_by, version""";

    static BillRow map(ResultSet rs, int n) throws SQLException {
        return new BillRow(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                rs.getString("number"), rs.getString("kind"), rs.getString("state"),
                rs.getObject("party_id", UUID.class), rs.getString("party_kind"),
                rs.getString("vendor_invoice_number"), rs.getObject("bill_date", LocalDate.class),
                rs.getObject("due_date", LocalDate.class), rs.getString("currency"), rs.getString("category"),
                rs.getLong("net_minor"), rs.getLong("vat_minor"), rs.getLong("rc_vat_minor"),
                rs.getLong("total_minor"), rs.getLong("allocated_minor"), rs.getLong("cleared_minor"),
                rs.getLong("settled_externally_minor"), rs.getString("wht_tax_code"),
                rs.getLong("early_discount_minor"), rs.getObject("early_discount_until", LocalDate.class),
                rs.getString("source"), rs.getObject("e_invoice_document_id", UUID.class),
                rs.getString("evidence_status"), rs.getObject("advance_payment_id", UUID.class),
                rs.getObject("related_bill_id", UUID.class), rs.getBoolean("on_hold"),
                rs.getObject("approval_request_id", UUID.class), rs.getObject("scheduled_run_id", UUID.class),
                rs.getObject("created_by", UUID.class), rs.getInt("version"));
    }

    boolean isClaim() {
        return "EXPENSE_CLAIM".equals(kind);
    }

    boolean isCreditNote() {
        return "CREDIT_NOTE".equals(kind);
    }

    String openItemKey() {
        return (isClaim() ? "EMP:" : "BILL:") + id;
    }

    long openMinor() {
        return totalMinor - allocatedMinor - settledExternallyMinor;
    }
}
