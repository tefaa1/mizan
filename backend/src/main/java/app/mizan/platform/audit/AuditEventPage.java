package app.mizan.platform.audit;

import java.util.List;
import java.util.Objects;

/**
 * The body of {@code GET /api/audit-events}: a cursor page (SPEC 5.1, {@code {items, nextCursor}}) that also keeps the
 * offset-page members of the first release ({@code page}, {@code size}, {@code total}), so both kinds of client read
 * it.
 *
 * @param items      the events, newest first
 * @param page       the zero-based offset page that was asked for ({@code 0} when a {@code cursor} was given)
 * @param size       the requested page size
 * @param total      the number of matching events across all pages
 * @param nextCursor pass it back as {@code cursor} for the following events; null on the last page
 */
public record AuditEventPage(List<AuditEventDto> items, int page, int size, long total, String nextCursor,
        AuditChainStatus chain) {

    public AuditEventPage(List<AuditEventDto> items, int page, int size, long total, String nextCursor) {
        this(items, page, size, total, nextCursor, null);
    }

    public AuditEventPage withChain(AuditChainStatus status) {
        return new AuditEventPage(items, page, size, total, nextCursor, status);
    }

    public AuditEventPage {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
    }
}
