package app.mizan.platform.audit;

import app.mizan.platform.web.DomainException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.UUID;

/**
 * The keyset of {@code GET /api/audit-events}: the {@code (at, id)} of the last event of a page, opaque to clients
 * (base64url of {@code <instant>|<id>}).
 */
record AuditCursor(Instant at, UUID id) {

    private static final int MAX_LENGTH = 200;

    static AuditCursor of(AuditEventDto last) {
        return new AuditCursor(last.at(), last.id());
    }

    String encode() {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((at + "|" + id).getBytes(StandardCharsets.UTF_8));
    }

    /** The cursor a page issued; 400 {@code invalid_cursor} for anything else. */
    static AuditCursor decode(String cursor) {
        if (cursor == null || cursor.length() > MAX_LENGTH) {
            throw invalid();
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor.strip()), StandardCharsets.UTF_8);
            int bar = raw.indexOf('|');
            if (bar < 0) {
                throw invalid();
            }
            return new AuditCursor(Instant.parse(raw.substring(0, bar)), UUID.fromString(raw.substring(bar + 1)));
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw invalid();
        }
    }

    private static DomainException invalid() {
        return DomainException.badRequest("invalid_cursor",
                "The cursor is not one this list issued. Start again without a cursor.");
    }
}
