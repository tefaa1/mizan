package app.mizan.close.web;

import java.time.LocalDate;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record RecurringJournalTransitionRequest(
        String to,
        LocalDate effectiveTo) {
}
