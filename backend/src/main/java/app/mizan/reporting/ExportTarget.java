package app.mizan.reporting;

/** Export formats of R1 (SPEC 5.8) and R2b's Zoho Books manual-journal template (r2b 11.8). */
public enum ExportTarget {
    /** The generic summarized-journal CSV: one row per (journal date, account, open-item key prefix). */
    GENERIC_CSV,
    /** The period's journals with their lines as one JSON document. */
    JSON_FEED,
    /**
     * Zoho Books manual-journal import CSV: one line per posting. Verify per client against Zoho Books' current
     * manual-journal import template.
     */
    ZOHO_BOOKS_JOURNAL_CSV
}
