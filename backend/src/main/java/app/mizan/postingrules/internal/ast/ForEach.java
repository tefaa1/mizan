package app.mizan.postingrules.internal.ast;

import java.util.Arrays;
import java.util.List;

/**
 * An iteration over payload arrays: {@code lines} (each element of {@code lines}) or {@code lines[].fees} (each fee of
 * each line). The first segment is resolved like a path from the current element; later segments are members of the
 * previous segment's elements, whose scope becomes the parent of the next.
 */
public record ForEach(List<Path> segments) {

    public ForEach {
        segments = List.copyOf(segments);
        if (segments.isEmpty()) {
            throw new IllegalArgumentException("forEach names at least one array");
        }
    }

    public static ForEach parse(String text) {
        return new ForEach(Arrays.stream(text.strip().split("\\[\\]\\.", -1)).map(Path::parse).toList());
    }

    @Override
    public String toString() {
        return String.join("[].", segments.stream().map(Path::toString).toList());
    }
}
