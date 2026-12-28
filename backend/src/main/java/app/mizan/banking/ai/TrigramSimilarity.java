package app.mizan.banking.ai;

import app.mizan.platform.text.ArabicText;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code pg_trgm}'s {@code word_similarity} in Java, on {@link ArabicText#normalizeForMatch} forms, so validators and evals
 * need no database: the best set similarity between the first text's trigrams and any continuous extent of the second's.
 */
final class TrigramSimilarity {

    static final int MIN_QUOTE = 4;

    private TrigramSimilarity() {
    }

    /** 0 when either text has no letter or digit. */
    static double wordSimilarity(String text, String within) {
        Set<String> wanted = new HashSet<>(trigrams(text));
        List<String> extent = trigrams(within);
        if (wanted.isEmpty() || extent.isEmpty()) {
            return 0;
        }
        double best = 0;
        for (int from = 0; from < extent.size(); from++) {
            if (!wanted.contains(extent.get(from))) {
                continue;
            }
            Set<String> seen = new HashSet<>();
            int common = 0;
            for (int to = from; to < extent.size(); to++) {
                if (seen.add(extent.get(to)) && wanted.contains(extent.get(to))) {
                    common++;
                    best = Math.max(best, (double) common / (wanted.size() + seen.size() - common));
                }
            }
        }
        return best;
    }

    /**
     * Whether a quote is evidence that a narration names a provider: whole words of the narration with at least
     * {@value #MIN_QUOTE} letters or digits, similar to the name. The similarity alone is no evidence, because a single
     * letter is "half similar" to every word that starts with it.
     */
    static boolean namesProvider(String quote, String narration, String name) {
        return quote.codePoints().filter(Character::isLetterOrDigit).count() >= MIN_QUOTE
                && Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(quote.strip()) + "(?![\\p{L}\\p{N}])")
                        .matcher(narration).find()
                && wordSimilarity(quote, name) >= Leftovers.NAME_THRESHOLD;
    }

    /** Words padded with two spaces before and one after, in text order. */
    static List<String> trigrams(String text) {
        List<String> trigrams = new ArrayList<>();
        String normalized = ArabicText.normalizeForMatch(text == null ? "" : text);
        for (String word : normalized.split("[^\\p{L}\\p{N}]+")) {
            if (!word.isEmpty()) {
                String padded = "  " + word + " ";
                for (int i = 0; i + 3 <= padded.length(); i++) {
                    trigrams.add(padded.substring(i, i + 3));
                }
            }
        }
        return trigrams;
    }
}
