package app.mizan.platform.web;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * One page of a keyset-paginated list (large ledgers: postings, statement lines, audit): {@code {"items": [...],
 * "nextCursor": "opaque" | null}}. The cursor is opaque to clients (typically the encoded sort key of the last item);
 * {@code null} means there is no further page.
 */
public record CursorPage<T>(List<T> items, String nextCursor) {

    public CursorPage {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
    }

    public static <T> CursorPage<T> of(List<T> items, String nextCursor) {
        return new CursorPage<>(items, nextCursor);
    }

    /** The last page. */
    public static <T> CursorPage<T> last(List<T> items) {
        return new CursorPage<>(items, null);
    }

    public boolean hasNext() {
        return nextCursor != null;
    }

    public <R> CursorPage<R> map(Function<? super T, ? extends R> mapper) {
        return new CursorPage<>(items.stream().<R>map(mapper).toList(), nextCursor);
    }
}
