package app.mizan.platform.web;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * One page of a list endpoint. {@code page} is zero-based, {@code size} is the requested page size and {@code total}
 * the number of matching items across all pages.
 */
public record PageResponse<T>(List<T> items, int page, int size, long total) {

    public PageResponse {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        if (page < 0 || size < 1 || total < 0) {
            throw new IllegalArgumentException("Invalid page: page=" + page + ", size=" + size + ", total=" + total);
        }
    }

    public static <T> PageResponse<T> of(List<T> items, int page, int size, long total) {
        return new PageResponse<>(items, page, size, total);
    }

    /** Offset of the first item of {@code page} for SQL {@code OFFSET}. */
    public static long offset(int page, int size) {
        return (long) page * size;
    }

    public <R> PageResponse<R> map(Function<? super T, ? extends R> mapper) {
        return new PageResponse<>(items.stream().<R>map(mapper).toList(), page, size, total);
    }
}
