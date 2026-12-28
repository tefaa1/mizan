package app.mizan.postingrules.internal.ast;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Text with {@code {path}} placeholders, optionally {@code {path|yyyy-MM}} for a date format. */
public record Template(List<Part> parts) {

    /** A template part. */
    public sealed interface Part permits Literal, Placeholder {
    }

    /** Literal text. */
    public record Literal(String text) implements Part {

        public Literal {
            Objects.requireNonNull(text, "text");
        }
    }

    /** A value taken from the payload; {@code format} is a date pattern or null. */
    public record Placeholder(Path path, String format) implements Part {

        public Placeholder {
            Objects.requireNonNull(path, "path");
        }
    }

    public Template {
        parts = List.copyOf(parts);
    }

    /** True when the template has no placeholder. */
    public boolean isConstant() {
        return parts.stream().allMatch(Literal.class::isInstance);
    }

    /** The literal text before the first placeholder. */
    public String literalPrefix() {
        StringBuilder prefix = new StringBuilder();
        for (Part part : parts) {
            if (part instanceof Literal literal) {
                prefix.append(literal.text());
            } else {
                break;
            }
        }
        return prefix.toString();
    }

    /**
     * Parses {@code text}.
     *
     * @throws IllegalArgumentException for an unclosed brace or a bad placeholder
     */
    public static Template parse(String text) {
        Objects.requireNonNull(text, "template");
        List<Part> parts = new ArrayList<>();
        StringBuilder literal = new StringBuilder();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '{') {
                int end = text.indexOf('}', i);
                if (end < 0) {
                    throw new IllegalArgumentException("Unclosed '{' in template: " + text);
                }
                if (!literal.isEmpty()) {
                    parts.add(new Literal(literal.toString()));
                    literal.setLength(0);
                }
                String body = text.substring(i + 1, end);
                int bar = body.indexOf('|');
                String path = bar < 0 ? body : body.substring(0, bar);
                String format = bar < 0 ? null : body.substring(bar + 1);
                if (format != null && format.isBlank()) {
                    throw new IllegalArgumentException("Empty format in template: " + text);
                }
                parts.add(new Placeholder(Path.parse(path), format));
                i = end + 1;
            } else if (c == '}') {
                throw new IllegalArgumentException("Unopened '}' in template: " + text);
            } else {
                literal.append(c);
                i++;
            }
        }
        if (!literal.isEmpty()) {
            parts.add(new Literal(literal.toString()));
        }
        return new Template(parts);
    }
}
