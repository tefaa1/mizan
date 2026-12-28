package app.mizan.tax.web;

import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record TaxEvidenceResolutionRequest(
        String kind,
        String feeinvKey,
        UUID documentId,
        UUID periodId,
        String findingKey,
        String resolution,
        String documentRef,
        String reasonCode,
        String note) {
}
