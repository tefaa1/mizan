package app.mizan.intake.internal;

/** Why an import file is REJECTED ({@code import_file.reject_reason}; docs/spec/intake.md section 3.1). */
public enum RejectReason {
    /** The content is not CSV, XLSX or MT940 (sniffed, whatever the name or declared type says). */
    UNSUPPORTED_FORMAT,
    /** Zip bomb limits, XXE, macros or an encrypted workbook. */
    UNSAFE_CONTENT,
    /** The kind (hint or template) is not processed in this release. */
    KIND_NOT_SUPPORTED,
    /** The upload's kind or counterparty hint disagrees with the template the layout matched. */
    HINT_MISMATCH,
    /** Rows could not be parsed (the errors list says which). */
    PARSE_ERRORS,
    /** The data region holds no line. */
    NO_LINES,
    /** No oracle tier passed (the report says what disagreed); the ACTIVE template is suspended. */
    ORACLE_FAILED,
    /** The statement needs a counterparty and neither the template, the file nor the upload named one. */
    COUNTERPARTY_UNKNOWN,
    /** Another revision of the same business key is still waiting for a spot check or an approval. */
    REVISION_PENDING,
    /** The lines are identical to the latest revision of the business key (a re-export of the same statement). */
    SAME_CONTENT,
    /** The SPOT_CHECK approval was rejected. */
    SPOT_CHECK_REJECTED,
    /** The STATEMENT_REVISION approval was rejected. */
    REVISION_REJECTED
}
