package app.mizan.ai;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Mask tokens such as {@code «PHONE-1»}; equal values get equal tokens within one instance (one request). */
public final class MaskTokens {

    private static final Pattern TOKEN = Pattern.compile("«[A-Z_]+-\\d+»");

    private final Map<String, Map<String, String>> tokens = new HashMap<>();

    public String token(String kind, String value) {
        Map<String, String> ofKind = tokens.computeIfAbsent(kind, ignored -> new HashMap<>());
        return ofKind.computeIfAbsent(value, ignored -> "«" + kind + "-" + (ofKind.size() + 1) + "»");
    }

    /** Replaces every finding of the detector with its token. */
    public String mask(String text, PiiDetector detector) {
        return mask(text, detector.scan(text));
    }

    /** Replaces the findings with their tokens. */
    public String mask(String text, java.util.List<PiiFinding> findings) {
        StringBuilder masked = new StringBuilder(text);
        String[] replacements = new String[findings.size()];
        for (int i = 0; i < replacements.length; i++) {
            PiiFinding finding = findings.get(i);
            replacements[i] = token(finding.kind().name(), text.substring(finding.start(), finding.end()));
        }
        for (int i = replacements.length - 1; i >= 0; i--) {
            masked.replace(findings.get(i).start(), findings.get(i).end(), replacements[i]);
        }
        return masked.toString();
    }

    /** The text with every token removed. */
    public static String strip(String text) {
        return TOKEN.matcher(text).replaceAll(" ");
    }
}
