package app.mizan.reporting;

/**
 * What an export covers (r2b 6.5). {@code SUBLEDGER} (default, R1 behaviour): bank-side journals of finance-ops entities,
 * the opening journal and the never-exported accounts are left out. {@code FULL}: every journal and account (Books
 * mode only).
 */
public enum ExportScope {
    SUBLEDGER,
    FULL
}
