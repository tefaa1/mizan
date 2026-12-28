package app.mizan.banking.ai;

import app.mizan.banking.ai.MatchSuggestions.Decision;
import app.mizan.banking.ai.MatchSuggestions.Evidence;
import app.mizan.banking.ai.MatchSuggestions.EvidenceSource;
import app.mizan.banking.ai.MatchSuggestions.LineSuggestion;
import app.mizan.banking.ai.MatchSuggestions.MatchType;
import app.mizan.banking.internal.SuggestionPort.Item;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The deterministic answer the mock gives for an input without a fixture (never a model): the candidate finder's best
 * item when it alone balances and the narration names it, or names its provider and nothing else balances.
 */
final class OfflineBaseline {

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final int MAX_WORDS = 4;

    private OfflineBaseline() {
    }

    static MatchSuggestions answer(Leftovers batch) {
        return new MatchSuggestions(batch.lines().stream().map(l -> answer(batch, l)).toList());
    }

    private static LineSuggestion answer(Leftovers batch, Leftovers.Leftover l) {
        LineSuggestion none = new LineSuggestion(l.handle(), Decision.NO_SUGGESTION, List.of(), MatchType.NONE,
                List.of());
        if (l.ranked().isEmpty()) {
            return none;
        }
        Item best = l.ranked().getFirst();
        if (Math.abs(l.line().amountMinor() - best.availableMinor()) > batch.tolerance(l.line(), best)) {
            return none;
        }
        String narration = l.maskedNarration();
        for (String part : narration.split("«[^»]*»")) {
            if (BatchNaming.names(part, l.line().valueDate(), best)) {
                return suggest(batch, l, best, MatchType.NARRATION_REFERENCES_BATCH, part.strip());
            }
        }
        String alias = alias(narration, best);
        return alias == null || batch.balancingSets(l.line(), best.partyId()).size() != 1 ? none
                : suggest(batch, l, best, MatchType.COUNTERPARTY_ALIAS, alias);
    }

    private static LineSuggestion suggest(Leftovers batch, Leftovers.Leftover l, Item item, MatchType type,
            String quote) {
        return new LineSuggestion(l.handle(), Decision.SUGGEST, List.of(batch.handle(item)), type,
                List.of(new Evidence(EvidenceSource.NARRATION, "", quote)));
    }

    /** The run of up to four narration words nearest to a provider name, or null below the threshold. */
    private static String alias(String narration, Item item) {
        List<int[]> words = new ArrayList<>();
        Matcher m = WORD.matcher(narration);
        while (m.find()) {
            words.add(new int[] {m.start(), m.end()});
        }
        String best = null;
        double similarity = 0;
        for (int from = 0; from < words.size(); from++) {
            for (int to = from; to < Math.min(words.size(), from + MAX_WORDS); to++) {
                String quote = narration.substring(words.get(from)[0], words.get(to)[1]);
                for (String name : Leftovers.providerNames(item)) {
                    double s = quote.contains("«") ? 0 : TrigramSimilarity.wordSimilarity(quote, name);
                    if (s > similarity && TrigramSimilarity.namesProvider(quote, narration, name)) {
                        similarity = s;
                        best = quote;
                    }
                }
            }
        }
        return best;
    }
}
