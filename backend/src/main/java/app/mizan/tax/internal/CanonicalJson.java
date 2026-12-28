package app.mizan.tax.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The canonical form of a lock snapshot (r2b 4.3): keys sorted at every level, no insignificant whitespace, UTF-8.
 * Postgres {@code jsonb} reorders keys, so the canonical bytes are always rebuilt from the tree, never taken from the
 * column text.
 */
public final class CanonicalJson {

    private CanonicalJson() {
    }

    public static String write(JsonMapper json, JsonNode node) {
        StringBuilder out = new StringBuilder();
        append(json, node, out);
        return out.toString();
    }

    public static byte[] sha256(String canonical) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String hex(byte[] bytes) {
        return bytes == null ? null : HexFormat.of().formatHex(bytes);
    }

    private static void append(JsonMapper json, JsonNode node, StringBuilder out) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            out.append("null");
        } else if (node.isObject()) {
            List<String> names = new ArrayList<>(node.propertyNames());
            Collections.sort(names);
            out.append('{');
            for (int i = 0; i < names.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                out.append(json.writeValueAsString(names.get(i))).append(':');
                append(json, node.get(names.get(i)), out);
            }
            out.append('}');
        } else if (node.isArray()) {
            out.append('[');
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                append(json, node.get(i), out);
            }
            out.append(']');
        } else {
            out.append(json.writeValueAsString(node));
        }
    }
}
