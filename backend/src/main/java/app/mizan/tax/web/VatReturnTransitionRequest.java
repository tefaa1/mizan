package app.mizan.tax.web;

import java.time.LocalDate;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record VatReturnTransitionRequest(
        String to,
        String filingReference,
        LocalDate filedOn,
        String note) {
}
