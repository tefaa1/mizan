package app.mizan.postingrules.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Canonical JSON (members sorted by name, no whitespace) and its SHA-256, the ruleset definition hash. */
public final class CanonicalJson {

    private CanonicalJson() {
    }

    public static JsonNode canonical(JsonMapper json, JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isObject()) {
            TreeMap<String, JsonNode> sorted = new TreeMap<>();
            node.properties().forEach(e -> sorted.put(e.getKey(), canonical(json, e.getValue())));
            ObjectNode out = json.createObjectNode();
            sorted.forEach(out::set);
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = json.createArrayNode();
            node.forEach(element -> out.add(canonical(json, element)));
            return out;
        }
        return node;
    }

    public static String text(JsonMapper json, JsonNode node) {
        return json.writeValueAsString(canonical(json, node));
    }

    public static String sha256(JsonMapper json, JsonNode node) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text(json, node).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
