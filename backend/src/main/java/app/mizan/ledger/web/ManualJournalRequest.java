package app.mizan.ledger.web;

import java.time.LocalDate;
import java.util.List;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record ManualJournalRequest(
        LocalDate documentDate,
        String description,
        String currency,
        List<ManualJournalLine> lines) {
}
