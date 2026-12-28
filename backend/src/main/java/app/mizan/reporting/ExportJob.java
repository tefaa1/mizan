package app.mizan.reporting;

import java.time.Instant;
import java.util.UUID;

/**
 * An export: a document of kind EXPORT with subject key {@code export:{target}:{entityId}:{period}:{version}} and its
 * SHA-256 checksum. The id is the document id. Built synchronously, so {@code state} is {@code READY}. For a CLOSED
 * period the version is {@code c{close_count}} (r2b 6.5): re-exporting answers the same document with
 * {@code reused = true} until a reopen and re-close.
 *
 * @param mode      the entity mode the export ran in (FINANCE_OPS leaves out the bank side and the opening balances)
 * @param lineCount CSV data rows (GENERIC_CSV, ZOHO_BOOKS_JOURNAL_CSV) or journals (JSON_FEED)
 * @param scope     SUBLEDGER or FULL
 * @param reused    true when this request answered an existing export
 */
public record ExportJob(UUID id, ExportTarget target, String period, int version, String state, UUID documentId,
        String fileName, String subjectKey, String checksumSha256, long lineCount, Instant createdAt, UUID createdBy,
        String mode, ExportTieOut tieOut, ExportScope scope, boolean reused) {

    public static final String READY = "READY";

    /** The same export answered again. */
    public ExportJob asReused() {
        return new ExportJob(id, target, period, version, state, documentId, fileName, subjectKey, checksumSha256,
                lineCount, createdAt, createdBy, mode, tieOut, scope, true);
    }
}
