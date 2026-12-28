package app.mizan.intake.internal.parse;

import app.mizan.intake.BankLine;
import app.mizan.intake.CanonicalLine;
import app.mizan.intake.CourierResponseLine;
import app.mizan.intake.OpeningItemLine;
import app.mizan.intake.OpeningTbLine;
import app.mizan.intake.R2Line;
import app.mizan.intake.RemittanceLine;
import app.mizan.platform.text.ArabicText;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Keys, hashes and the stored JSON of canonical lines (docs/spec/intake.md 8.6): the {@code line_key} revisions are
 * diffed on, the {@code line_hash} over the canonical JSON without {@code lineNo}, the statement's {@code lines_hash}
 * (template equivalence, D9), and the AWB normalization of {@code commerce.fn_normalize_awb}.
 */
public final class LineIdentity {

    /** The payload writer: the canonical line with its {@code kind} discriminator and its components only. */
    public static final JsonMapper JSON = JsonMapper.builder().build();

    private LineIdentity() {
    }

    /** NFKC, Arabic-Indic digits as ASCII, only {@code [0-9A-Za-z]}, upper case; null when nothing is left. */
    public static String normalizeAwb(String text) {
        if (text == null) {
            return null;
        }
        String canonical = ArabicText.canonicalize(text);
        StringBuilder out = new StringBuilder(canonical.length());
        for (int i = 0; i < canonical.length(); i++) {
            char c = canonical.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')) {
                out.append(c);
            } else if (c >= 'a' && c <= 'z') {
                out.append((char) (c - 32));
            }
        }
        return out.isEmpty() ? null : out.toString();
    }

    /** {@code description_normalized}. */
    public static String normalizeText(String text) {
        if (text == null) {
            return null;
        }
        String normalized = ArabicText.normalizeForMatch(text);
        return normalized.isEmpty() ? null : normalized;
    }

    /** The stored payload: the line as JSON with its {@code kind}. */
    public static ObjectNode payload(CanonicalLine line) {
        return (ObjectNode) JSON.valueToTree(line);
    }

    /** The canonical JSON of a payload: {@code lineNo} removed, properties sorted, nulls omitted, no whitespace. */
    public static String canonicalJson(JsonNode payload) {
        StringBuilder out = new StringBuilder();
        write(payload, out, true);
        return out.toString();
    }

    private static void write(JsonNode node, StringBuilder out, boolean top) {
        if (node.isObject()) {
            TreeMap<String, JsonNode> sorted = new TreeMap<>();
            for (Map.Entry<String, JsonNode> entry : node.properties()) {
                if (entry.getValue() == null || entry.getValue().isNull()) {
                    continue;
                }
                if (top && entry.getKey().equals("lineNo")) {
                    continue;
                }
                sorted.put(entry.getKey(), entry.getValue());
            }
            out.append('{');
            Iterator<Map.Entry<String, JsonNode>> it = sorted.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> entry = it.next();
                out.append(JSON.writeValueAsString(entry.getKey())).append(':');
                write(entry.getValue(), out, false);
                if (it.hasNext()) {
                    out.append(',');
                }
            }
            out.append('}');
        } else if (node.isArray()) {
            out.append('[');
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                write(node.get(i), out, false);
            }
            out.append(']');
        } else {
            out.append(JSON.writeValueAsString(node));
        }
    }

    /** Hex SHA-256 of the canonical JSON. */
    public static String lineHash(JsonNode payload) {
        return sha256(canonicalJson(payload));
    }

    /** Hex SHA-256 of the sorted line hashes joined by {@code \n}. */
    public static String linesHash(List<String> lineHashes) {
        List<String> sorted = new ArrayList<>(lineHashes);
        sorted.sort(null);
        return sha256(String.join("\n", sorted));
    }

    /** The keys of the lines in order, repeats suffixed {@code #2}, {@code #3}, ... */
    public static List<String> lineKeys(List<CanonicalLine> lines) {
        Map<String, Integer> seen = new HashMap<>();
        List<String> keys = new ArrayList<>(lines.size());
        for (CanonicalLine line : lines) {
            String key = baseKey(line);
            int count = seen.merge(key, 1, Integer::sum);
            keys.add(count == 1 ? key : key + "#" + count);
        }
        return keys;
    }

    /** The key of one line before repeat suffixes (docs/spec/intake.md 8.6). */
    public static String baseKey(CanonicalLine line) {
        return switch (line) {
            case RemittanceLine r -> switch (r.lineType()) {
                case ADJUSTMENT -> "ADJ:" + r.adjustmentKind() + ":" + firstNonNull(normalizeAwb(r.adjustmentReference()),
                        normalizeText(r.description()), "-");
                default -> {
                    String awb = normalizeAwb(r.awb());
                    yield awb != null ? "AWB:" + awb : "ORDER:" + firstNonNull(normalizeAwb(r.orderNumber()), "-");
                }
            };
            case BankLine b -> b.lineType() + ":" + b.txnDate() + ":" + b.amountMinor() + ":"
                    + firstNonNull(normalizeAwb(b.bankReference()), normalizeAwb(b.customerReference()), "");
            case CourierResponseLine c -> "AWB:" + firstNonNull(normalizeAwb(c.awb()), "-");
            case OpeningTbLine t -> "ACCOUNT:" + t.accountCode();
            case OpeningItemLine i -> switch (i.itemType()) {
                case PENDING_COD -> "PENDING_COD:" + firstNonNull(normalizeAwb(i.awb()), "-");
                case REMITTANCE_IN_TRANSIT, PROVIDER_PAYABLE -> i.itemType() + ":" + i.providerCode() + ":"
                        + i.statementRef();
                case BANK_BALANCE -> "BANK_BALANCE:" + i.moneyAccountCode();
            };
            case R2Line r -> r.baseKey();
        };
    }

    private static String firstNonNull(String... values) {
        for (String value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    public static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
