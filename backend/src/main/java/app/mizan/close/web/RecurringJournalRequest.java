package app.mizan.close.web;

import java.time.LocalDate;
import java.util.List;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record RecurringJournalRequest(
        String code,
        String nameEn,
        String nameAr,
        String kind,
        String currency,
        int dayOfPeriod,
        boolean autoReverse,
        List<RecurringJournalLine> lines,
        LocalDate effectiveFrom,
        LocalDate effectiveTo) {
}
