package app.mizan.tax.web;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record VatReturnSummary(
        UUID id,
        String kind,
        String periodCode,
        LocalDate periodStart,
        LocalDate periodEnd,
        String state,
        Long netMinor,
        String currency,
        LocalDate dueOn,
        LocalDate lockedOn,
        LocalDate filedOn,
        String filingReference,
        int version) {
}
