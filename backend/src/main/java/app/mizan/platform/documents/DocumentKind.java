package app.mizan.platform.documents;

/** What a stored document is ({@code document.kind}). */
public enum DocumentKind {
    /** A file a user uploaded (statements, opening files). */
    UPLOAD,
    /** The printable evidence pack of a claim. */
    EVIDENCE_PACK,
    /** The CSV of statement rows cited by a claim. */
    EVIDENCE_CSV,
    /** An e-mail queued in the outbox (nothing leaves the machine). */
    EMAIL,
    /** A report export. */
    EXPORT,
    /** A print view. */
    PRINT,
    /** A sample file of the demo tour ({@code GET /api/demo/files}). */
    SAMPLE,
    /** r2a: an expense receipt (portal claims). */
    RECEIPT,
    /** r2a: a supplier invoice or bank letter. */
    INVOICE,
    /** r2a: a payment file (pain.001, bank CSV); reading it needs payments:release. */
    PAYMENT_FILE
}
