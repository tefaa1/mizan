package app.mizan.ledger.web;

import app.mizan.ledger.BusinessEventStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One business event and its posting status. {@code journalId}: the journal of its latest generation (null when
 * nothing was posted); {@code lastError}: sanitized reason of the last failure.
 */
public record BusinessEventDto(
        UUID id,
        String eventType,
        String eventKey,
        LocalDate documentDate,
        String sourceModule,
        String sourceType,
        UUID sourceId,
        BusinessEventStatus status,
        int attempts,
        String lastError,
        UUID journalId,
        Instant createdAt,
        Instant postedAt) {
}
