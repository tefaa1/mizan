package app.mizan.banking.matching;

import app.mizan.platform.text.ArabicText;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Reference tokens of bank lines and open items (docs/spec/banking.md 7.3, strategies 1 and 2). */
final class ReferenceTokens {

    /** Separators of line tokens: whitespace, comma, semicolon, colon, parentheses and brackets. */
    static final Pattern SPLIT = Pattern.compile("[\\s,;:()\\[\\]]+");

    /** Adjacent normalized tokens joined when comparing compact forms ("SWF 2026 09" = "SWF-2026-09"). */
    static final int MAX_JOINED = 4;

    /** Compact item tokens shorter than this are too weak to match on their own. */
    static final int MIN_COMPACT_LENGTH = 4;

    private ReferenceTokens() {
    }

    /** The raw tokens of the line's reference and narration, case-sensitive. */
    static Set<String> raw(LineView line) {
        Set<String> tokens = new LinkedHashSet<>();
        addRaw(tokens, line.reference());
        addRaw(tokens, line.narration());
        return tokens;
    }

    private static void addRaw(Set<String> tokens, String text) {
        if (text == null) {
            return;
        }
        for (String token : SPLIT.split(text.strip())) {
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
    }

    /**
     * The compact normalized tokens of the line (letters and digits only, after {@code normalizeForMatch}), plus every
     * run of up to {@link #MAX_JOINED} adjacent tokens joined, so spacing and separators never hide a reference.
     */
    static Set<String> compact(LineView line) {
        Set<String> tokens = new LinkedHashSet<>();
        addCompact(tokens, line.reference());
        addCompact(tokens, line.narration());
        return tokens;
    }

    private static void addCompact(Set<String> tokens, String text) {
        if (text == null) {
            return;
        }
        String normalized = ArabicText.normalizeForMatch(text);
        List<String> words = new ArrayList<>();
        for (String word : normalized.split("[^\\p{L}\\p{N}]+")) {
            if (!word.isEmpty()) {
                words.add(word);
            }
        }
        for (int i = 0; i < words.size(); i++) {
            StringBuilder joined = new StringBuilder();
            for (int j = i; j < Math.min(words.size(), i + MAX_JOINED); j++) {
                joined.append(words.get(j));
                tokens.add(joined.toString());
            }
        }
    }

    /** {@code normalizeForMatch(text)} with only its letters and digits. */
    static String compact(String text) {
        if (text == null) {
            return "";
        }
        return ArabicText.normalizeForMatch(text).replaceAll("[^\\p{L}\\p{N}]+", "");
    }
}
