package app.mizan.tax.web;

import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record VatReturnBuildRequest(
        String kind,
        UUID periodId) {
}
