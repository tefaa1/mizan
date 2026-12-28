package app.mizan.tax;

/** Job types the tax module handles or enqueues (r2a 5.1, r2b 5). */
public final class TaxJobs {

    /** Paged ETA document sync, payload {@link SyncEtaDocuments}. */
    public static final String SYNC_ETA = "tax.sync-eta";
    /** Links a drafted bill to its received document, payload {@link LinkBill}. */
    public static final String LINK_BILL = "tax.link-bill";
    /** Evaluates the fee-invoice tie-out of a key month, payload {@link FeeInvoiceTieoutRequest}. */
    public static final String FEE_INVOICE_TIEOUT = "tax.fee-invoice-tieout";
    /** Stores the rows of an ISSUED_DOCUMENTS statement as SENT documents, payload {@code intake.StatementPublished}. */
    public static final String PROCESS_ISSUED_DOCUMENTS = "tax.process-issued-documents";

    /** Handled by payables: a DRAFT bill from a received document, payload {@link ReceivedDocumentParsed}. */
    public static final String PAYABLES_CREATE_DRAFT_BILL = "payables.create-draft-bill";
    /** Handled by payables: evidence status change, payload {@link ReceivedDocumentStatusChanged}. */
    public static final String PAYABLES_EVIDENCE_CHANGED = "payables.evidence-changed";
    /** Handled by payables: a TAX payment REQUESTED at return lock, payload {@link TaxPaymentRequest}. */
    public static final String PAYABLES_REQUEST_TAX_PAYMENT = "payables.request-tax-payment";
    /** Handled by disputes (R1 job): FEE_INVOICE_MISMATCH drafts. */
    public static final String DISPUTES_RAISE_EXCEPTIONS = "disputes.raise-exceptions";

    private TaxJobs() {
    }
}
