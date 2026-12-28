package app.mizan.ledger.web;

import app.mizan.platform.web.DomainException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.springframework.http.HttpStatus;

/**
 * Opaque cursors of the ledger lists (docs/spec/ledger.md 13): {@code base64url("part|part|...")}. A cursor that does
 * not decode to the expected number of parts is 400 {@code invalid_cursor}.
 */
final class LedgerCursors {

    private LedgerCursors() {
    }

    static String encode(Object... parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('|');
            }
            sb.append(parts[i]);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    static List<String> decode(String cursor, int parts) {
        try {
            String text = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            List<String> out = List.of(text.split("\\|", -1));
            if (out.size() != parts) {
                throw invalid();
            }
            return out;
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
    }

    static DomainException invalid() {
        return new DomainException("invalid_cursor", "The cursor is not valid for this list.", HttpStatus.BAD_REQUEST);
    }
}
