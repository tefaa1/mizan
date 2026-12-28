package app.mizan.tax.web;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Result of a KSA evidence upload or QR check (r2c E5 {@code EInvoiceEvidenceDto}): the stored row in
 * {@code document} (camelCase of the columns), the decoded QR tags and whether a draft bill was requested.
 *
 * <p>Contract record of the R2 contracts phase: members after {@code billId} were added by lane TAX.
 */
public record EvidenceResult(
        UUID documentId,
        UUID duplicateOf,
        String evidenceStatus,
        JsonNode checks,
        UUID billId,
        EInvoiceDto document,
        JsonNode qrFields,
        boolean draftBillRequested) {
}
