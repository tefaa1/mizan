package app.mizan.commerce.support;

import app.mizan.platform.web.DomainException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * The opaque keyset cursors of the list endpoints (docs/spec/commerce.md 7.10): base64url without padding. Orders:
 * {@code {orderedAt epoch micros}:{id}}; shipments: the last id. A cursor that does not decode is 400
 * {@code invalid_cursor}.
 */
public final class Cursors {

    /** Position of an order in {@code ordered_at desc, id desc}. */
    public record OrderPosition(Instant orderedAt, UUID id) {
    }

    private Cursors() {
    }

    public static String order(Instant orderedAt, UUID id) {
        long micros = ChronoUnit.MICROS.between(Instant.EPOCH, orderedAt);
        return encode(micros + ":" + id);
    }

    public static OrderPosition parseOrder(String cursor) {
        String text = decode(cursor);
        int colon = text.indexOf(':');
        if (colon <= 0) {
            throw invalid();
        }
        try {
            long micros = Long.parseLong(text.substring(0, colon));
            return new OrderPosition(Instant.EPOCH.plus(micros, ChronoUnit.MICROS),
                    UUID.fromString(text.substring(colon + 1)));
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
    }

    public static String shipment(UUID id) {
        return encode(id.toString());
    }

    public static UUID parseShipment(String cursor) {
        try {
            return UUID.fromString(decode(cursor));
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
    }

    private static String encode(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            throw invalid();
        }
        try {
            return new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
    }

    private static DomainException invalid() {
        return new DomainException("invalid_cursor", "The cursor is not valid for this list.", HttpStatus.BAD_REQUEST);
    }
}
