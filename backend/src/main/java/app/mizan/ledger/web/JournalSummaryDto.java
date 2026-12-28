package app.mizan.ledger.web;

import app.mizan.ledger.JournalKind;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A journal in a list (screen 18). {@code number} is null until the numbering job ran; {@code late}: booked into a
 * later open period than its document date's; {@code totalDebitMinor}: sum of the debit lines in the functional
 * {@code currency}.
 */
public record JournalSummaryDto(
        UUID id,
        String number,
        LocalDate documentDate,
        UUID periodId,
        String periodCode,
        boolean late,
        JournalKind kind,
        String sourceModule,
        String sourceType,
        UUID sourceId,
        UUID businessEventId,
        Integer generation,
        UUID reversesJournalId,
        UUID reversedByJournalId,
        String description,
        int lineCount,
        long totalDebitMinor,
        String currency,
        Instant createdAt,
        UUID originalPeriodId,
        String originalPeriodCode) {
}
