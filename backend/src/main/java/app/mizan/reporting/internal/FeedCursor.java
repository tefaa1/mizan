package app.mizan.reporting.internal;

import app.mizan.platform.web.DomainException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.UUID;

/**
 * The opaque cursor of the journal feed: base64url of {@code {createdAt ISO-8601}|{journal id}}, the last journal of
 * the previous page; the next page starts strictly after it in (created_at, id) order.
 */
public record FeedCursor(Instant createdAt, UUID journalId) {

    public String encode() {
        String raw = createdAt.toString() + "|" + journalId;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** Parses a cursor; null or blank gives null (the first page); anything else malformed is 400 invalid_cursor. */
    public static FeedCursor decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor.strip()), StandardCharsets.UTF_8);
            int bar = raw.indexOf('|');
            if (bar < 0) {
                throw invalid();
            }
            return new FeedCursor(Instant.parse(raw.substring(0, bar)), UUID.fromString(raw.substring(bar + 1)));
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw invalid();
        }
    }

    private static DomainException invalid() {
        return DomainException.badRequest("invalid_cursor", "The cursor is not one this feed returned.");
    }
}
