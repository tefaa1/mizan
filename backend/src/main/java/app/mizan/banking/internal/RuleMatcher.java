package app.mizan.banking.internal;

import app.mizan.banking.BankLineCategory;
import app.mizan.banking.BankRuleState;
import app.mizan.banking.BankRuleView;
import app.mizan.platform.text.ArabicText;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Bank rules applied to one line (docs/spec/banking.md 9): the first ACTIVE rule by (priority, code) whose conditions
 * all hold wins. Pure: the caller loads the rules and the line.
 */
public final class RuleMatcher {

    /** Separators of raw narration tokens (as the reference strategies split them). */
    static final Pattern SPLIT = Pattern.compile("[\\s,;:()\\[\\]]+");

    /** What a line looks like to the rules. */
    public record Line(UUID moneyAccountId, long amountMinor, String narration, String narrationNormalized,
            String reference) {
    }

    /** The winning rule and what it says. */
    public record Match(BankRuleView rule, BankLineCategory category, String categoryReference) {
    }

    private RuleMatcher() {
    }

    /**
     * @param rules           the entity's rules (only ACTIVE ones are considered)
     * @param systemOfRecord  true when SYSTEM_OF_RECORD rules may apply (FINANCE_OPS entities)
     */
    public static Optional<Match> match(Line line, List<BankRuleView> rules, boolean systemOfRecord) {
        List<BankRuleView> ordered = new ArrayList<>(rules);
        ordered.sort(Comparator.comparingInt(BankRuleView::priority).thenComparing(BankRuleView::code));
        for (BankRuleView rule : ordered) {
            if (rule.state() != BankRuleState.ACTIVE) {
                continue;
            }
            if (rule.category() == BankLineCategory.SYSTEM_OF_RECORD && !systemOfRecord) {
                continue;
            }
            Optional<Match> match = apply(rule, line);
            if (match.isPresent()) {
                return match;
            }
        }
        return Optional.empty();
    }

    /** The rule's verdict on the line, ignoring its state. */
    public static Optional<Match> apply(BankRuleView rule, Line line) {
        if (rule.moneyAccountId() != null && !rule.moneyAccountId().equals(line.moneyAccountId())) {
            return Optional.empty();
        }
        if (!rule.direction().accepts(line.amountMinor())) {
            return Optional.empty();
        }
        long absolute = Math.abs(line.amountMinor());
        if ((rule.amountMinMinor() != null && absolute < rule.amountMinMinor())
                || (rule.amountMaxMinor() != null && absolute > rule.amountMaxMinor())) {
            return Optional.empty();
        }
        String narration = line.narrationNormalized() == null ? "" : line.narrationNormalized();
        if (!rule.narrationAny().isEmpty() && rule.narrationAny().stream().noneMatch(narration::contains)) {
            return Optional.empty();
        }
        List<String> tokens = tokens(line);
        if (rule.referencePrefix() != null
                && tokens.stream().noneMatch(token -> token.startsWith(rule.referencePrefix()))) {
            return Optional.empty();
        }
        String reference = line.reference();
        if (rule.category() == BankLineCategory.OWN_TRANSFER) {
            Optional<String> transfer = tokens.stream()
                    .filter(token -> token.startsWith(rule.transferReferencePrefix())
                            && token.length() > rule.transferReferencePrefix().length())
                    .findFirst();
            if (transfer.isEmpty()) {
                return Optional.empty();
            }
            reference = transfer.get();
        }
        return Optional.of(new Match(rule, rule.category(), reference));
    }

    /** The reference first, then the raw narration tokens. */
    static List<String> tokens(Line line) {
        List<String> tokens = new ArrayList<>();
        if (line.reference() != null && !line.reference().isBlank()) {
            tokens.add(line.reference().strip());
        }
        if (line.narration() != null) {
            for (String token : SPLIT.split(line.narration().strip())) {
                if (!token.isEmpty()) {
                    tokens.add(token);
                }
            }
        }
        return tokens;
    }

    /** Rule tokens as stored: normalized, blank ones dropped, duplicates removed, in the given order. */
    public static List<String> normalizeTokens(List<String> tokens) {
        List<String> normalized = new ArrayList<>();
        if (tokens == null) {
            return normalized;
        }
        for (String token : tokens) {
            String key = ArabicText.normalizeForMatch(token);
            if (key != null && !key.isBlank() && !normalized.contains(key)) {
                normalized.add(key);
            }
        }
        return normalized;
    }
}
