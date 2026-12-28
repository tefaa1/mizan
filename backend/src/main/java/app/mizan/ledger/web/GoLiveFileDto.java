package app.mizan.ledger.web;

import java.time.Instant;
import java.util.UUID;

/**
 * One go-live file as intake published it ({@code intake.v_statement} of kind OPENING_TB or OPENING_ITEMS; the latest
 * revision only).
 */
public record GoLiveFileDto(
        UUID statementId,
        UUID importFileId,
        String kind,
        String fileName,
        String statementRef,
        int revision,
        int lineCount,
        UUID documentId,
        Instant uploadedAt) {
}
