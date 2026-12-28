package app.mizan.postingrules.internal.ast;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * A member path of a ruleset expression (docs/spec/ledger.md 12.1): dot-separated names resolved against the current
 * {@code forEach} element, then its parents, then the payload ({@link Anchor#CURRENT}); {@code $.name} forces the
 * payload root, {@code ^.name} the parent element.
 */
public record Path(Anchor anchor, List<String> names) {

    /** Where the first name is looked up. */
    public enum Anchor {
        CURRENT,
        ROOT,
        PARENT
    }

    public Path {
        Objects.requireNonNull(anchor, "anchor");
        names = List.copyOf(names);
        if (names.isEmpty()) {
            throw new IllegalArgumentException("A path names at least one member");
        }
        for (String name : names) {
            if (!name.matches("[A-Za-z][A-Za-z0-9_]*")) {
                throw new IllegalArgumentException("Not a member name: '" + name + "'");
            }
        }
    }

    /** Parses {@code a.b}, {@code $.a.b} or {@code ^.a}. */
    public static Path parse(String text) {
        Objects.requireNonNull(text, "path");
        String body = text.strip();
        Anchor anchor = Anchor.CURRENT;
        if (body.startsWith("$.")) {
            anchor = Anchor.ROOT;
            body = body.substring(2);
        } else if (body.startsWith("^.")) {
            anchor = Anchor.PARENT;
            body = body.substring(2);
        }
        return new Path(anchor, Arrays.asList(body.split("\\.", -1)));
    }

    @Override
    public String toString() {
        String prefix = switch (anchor) {
            case CURRENT -> "";
            case ROOT -> "$.";
            case PARENT -> "^.";
        };
        return prefix + String.join(".", names);
    }
}
