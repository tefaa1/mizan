package app.mizan.ledger.web;

import app.mizan.ledger.JournalKind;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A journal with its lines (screen 18 detail). {@code originalPeriodCode}: the document date's period when the journal
 * is late; {@code rulesetCode}/{@code rulesetVersion}/{@code ruleId}: the rule that produced it.
 */
public record JournalDto(
        UUID id,
        String number,
        LocalDate documentDate,
        UUID periodId,
        String periodCode,
        boolean late,
        UUID originalPeriodId,
        String originalPeriodCode,
        JournalKind kind,
        String sourceModule,
        String sourceType,
        UUID sourceId,
        UUID businessEventId,
        String businessEventKey,
        Integer generation,
        UUID reversesJournalId,
        UUID reversedByJournalId,
        UUID rulesetId,
        String rulesetCode,
        Integer rulesetVersion,
        String ruleId,
        String description,
        long totalDebitMinor,
        String currency,
        Instant numberedAt,
        UUID postedBy,
        Instant createdAt,
        List<JournalLineDto> lines) {
}
