package app.mizan.reporting;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code GET /api/journal-feed} item: one journal with its lines, in posting order. {@code sourceType} is the
 * business event type (OrderDelivered, RemittanceVerified, ...); {@code amountMinor} the journal's total debits.
 */
public record JournalFeedEntry(UUID journalId, String number, LocalDate documentDate, String periodCode,
        String sourceType, String description, long amountMinor, String currency, Instant postedAt,
        UUID reversesJournalId, List<JournalFeedLine> lines) {

    public JournalFeedEntry {
        lines = List.copyOf(lines);
    }
}
