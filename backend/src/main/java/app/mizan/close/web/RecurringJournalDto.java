package app.mizan.close.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md), typed by lane CLS (r2b 6.4).
 */
public record RecurringJournalDto(
        UUID id,
        String code,
        int revision,
        String nameEn,
        String nameAr,
        String kind,
        String currency,
        int dayOfPeriod,
        boolean autoReverse,
        List<Line> lines,
        long totalMinor,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        String state,
        UUID createdBy,
        UUID activatedBy,
        int version) {

    public record Line(String accountCode, String accountName, String side, long amountMinor, String description) {
    }
}
