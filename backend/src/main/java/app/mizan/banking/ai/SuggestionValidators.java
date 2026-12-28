package app.mizan.banking.ai;

import app.mizan.banking.BankLineAiSuggestion.State;
import app.mizan.banking.ai.Leftovers.Leftover;
import app.mizan.banking.ai.MatchSuggestions.Decision;
import app.mizan.banking.ai.MatchSuggestions.Evidence;
import app.mizan.banking.ai.MatchSuggestions.EvidenceSource;
import app.mizan.banking.ai.MatchSuggestions.LineSuggestion;
import app.mizan.banking.ai.MatchSuggestions.MatchType;
import app.mizan.banking.internal.SuggestionPort.Item;
import app.mizan.platform.text.ArabicText;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Java's verdict on an answer (r3.md 5.4, B1-B7; B8 runs in the writing transaction). In order, the first failure decides.
 * The model proposes; nothing it says reaches the books unless every check here passes and a person approves it.
 */
final class SuggestionValidators {

    static final String KNOWN_HANDLES = "known_handles";
    static final String SINGLE_PROVIDER = "single_provider";
    static final String BALANCES = "balances";
    static final String QUOTES_VERBATIM = "quotes_verbatim";
    static final String MATCH_TYPE_EVIDENCE = "match_type_evidence";
    static final String NOT_ALLOCATED = "not_allocated";
    static final String RUN_CONFLICTS = "run_conflicts";
    static final String WRITE_RECHECK = "write_recheck";

    private static final Pattern MASK = Pattern.compile("[«»]");

    /**
     * @param answer    null when the answer left the line out (treated as "no suggestion")
     * @param items     the chosen candidates that exist
     * @param validator REJECTED: the check that failed
     */
    record Verdict(Leftover leftover, State state, LineSuggestion answer, List<Item> items, long toleranceMinor,
            String validator, String reason, Map<String, Object> params) {

        MatchType matchType() {
            return answer == null || answer.decision() == Decision.NO_SUGGESTION ? MatchType.NONE : answer.matchType();
        }

        boolean suggested() {
            return answer != null && answer.decision() == Decision.SUGGEST;
        }

        Verdict rejected(String validator, String reason, Map<String, Object> params) {
            return new Verdict(leftover, State.REJECTED, answer, items, toleranceMinor, validator, reason, params);
        }
    }

    /** @param unknownLines line handles in the answer that the request did not contain, or answered twice */
    record Result(List<Verdict> verdicts, List<String> unknownLines) {

        int proposals() {
            return (int) verdicts.stream().filter(Verdict::suggested).count() + unknownLines.size();
        }

        int valid() {
            return (int) verdicts.stream().filter(v -> v.state() == State.VALID).count();
        }
    }

    private record Failure(String validator, String reason, Map<String, Object> params) {
    }

    private SuggestionValidators() {
    }

    static Result check(MatchSuggestions answer, Leftovers batch) {
        Map<String, LineSuggestion> byLine = new HashMap<>();
        List<String> unknown = new ArrayList<>();
        Set<String> known = new HashSet<>();
        batch.lines().forEach(l -> known.add(l.handle()));
        for (LineSuggestion s : answer.lines()) {
            if (!known.contains(s.line()) || byLine.putIfAbsent(s.line(), s) != null) {
                unknown.add(s.line());
            }
        }
        List<Verdict> verdicts = new ArrayList<>();
        for (Leftover l : batch.lines()) {
            verdicts.add(check(batch, l, byLine.get(l.handle())));
        }
        return new Result(conflicts(verdicts), unknown);
    }

    private static Verdict check(Leftovers batch, Leftover l, LineSuggestion s) {
        if (s == null || s.decision() == Decision.NO_SUGGESTION) {
            return new Verdict(l, State.NONE, s, List.of(), 0, null, null, Map.of());
        }
        List<Item> items = s.candidates().stream().distinct().map(batch.candidates()::get).filter(Objects::nonNull)
                .toList();
        long tolerance = items.isEmpty() ? 0 : batch.tolerance(l.line(), items.getFirst());
        Failure f = failure(batch, l, s, items, tolerance);
        return f == null ? new Verdict(l, State.VALID, s, items, tolerance, null, null, Map.of())
                : new Verdict(l, State.REJECTED, s, items, tolerance, f.validator(), f.reason(), f.params());
    }

    private static Failure failure(Leftovers batch, Leftover l, LineSuggestion s, List<Item> items, long tolerance) {
        Set<String> members = new HashSet<>(batch.membership(l));
        if (s.candidates().isEmpty()) {
            return new Failure(KNOWN_HANDLES, "unknown_candidate", Map.of());
        }
        for (String handle : s.candidates()) {
            if (!members.contains(handle)) {
                return new Failure(KNOWN_HANDLES, "unknown_candidate", Map.of("candidate", handle));
            }
        }
        if (new HashSet<>(s.candidates()).size() != s.candidates().size()) {
            return new Failure(KNOWN_HANDLES, "duplicate_candidate", Map.of());
        }
        if (items.stream().map(Item::partyId).distinct().count() > 1) {
            return new Failure(SINGLE_PROVIDER, "mixed_providers",
                    Map.of("providers", items.stream().map(Item::providerCode).distinct().toList()));
        }
        long difference = l.line().amountMinor() - items.stream().mapToLong(Item::availableMinor).sum();
        if (Math.abs(difference) > tolerance) {
            return new Failure(BALANCES, "amount_mismatch", Map.of("differenceMinor", difference, "toleranceMinor",
                    tolerance));
        }
        Failure quotes = quotes(l, s, batch);
        if (quotes != null) {
            return quotes;
        }
        Failure type = matchType(batch, l, s, items);
        if (type != null) {
            return type;
        }
        for (Item item : items) {
            if (item.availableMinor() != item.balanceMinor()) {
                return new Failure(NOT_ALLOCATED, "already_allocated", Map.of("statementRef", item.statementRef()));
            }
        }
        return null;
    }

    private static Failure quotes(Leftover l, LineSuggestion s, Leftovers batch) {
        for (Evidence e : s.evidence()) {
            String quote = ArabicText.canonicalize(e.quote());
            if (MASK.matcher(quote).find()) {
                return new Failure(QUOTES_VERBATIM, "quote_contains_mask", Map.of());
            }
            Item item = batch.candidates().get(e.candidate());
            boolean found = !quote.isBlank() && switch (e.source()) {
                case NARRATION -> ArabicText.canonicalize(l.maskedNarration()).contains(quote);
                case CANDIDATE_REF -> item != null && quote.equals(ArabicText.canonicalize(item.statementRef()));
                case CANDIDATE_PROVIDER_NAME -> item != null && Leftovers.providerNames(item).stream()
                        .anyMatch(n -> quote.equals(ArabicText.canonicalize(n)));
            };
            if (!found) {
                return new Failure(QUOTES_VERBATIM, "quote_not_found", Map.of("source", e.source().name()));
            }
        }
        return null;
    }

    private static Failure matchType(Leftovers batch, Leftover l, LineSuggestion s, List<Item> items) {
        List<String> quotes = s.evidence().stream().filter(e -> e.source() == EvidenceSource.NARRATION)
                .map(Evidence::quote).toList();
        if (s.matchType() == MatchType.COUNTERPARTY_ALIAS) {
            String narration = ArabicText.canonicalize(l.maskedNarration());
            boolean similar = quotes.stream().map(ArabicText::canonicalize).anyMatch(q ->
                    Leftovers.providerNames(items.getFirst()).stream()
                            .anyMatch(n -> TrigramSimilarity.namesProvider(q, narration, n)));
            if (!similar) {
                return new Failure(MATCH_TYPE_EVIDENCE, "alias_not_similar", Map.of());
            }
            Failure other = otherBatchNamed(batch, l, items);
            if (other != null) {
                return other;
            }
            List<List<Item>> sets = batch.balancingSets(l.line(), items.getFirst().partyId());
            boolean only = sets.size() == 1 && identities(sets.getFirst()).equals(identities(items));
            return only ? null : new Failure(MATCH_TYPE_EVIDENCE, "ambiguous_by_amount", Map.of("solutions",
                    sets.stream().map(set -> set.stream().map(Item::statementRef).toList()).toList()));
        }
        for (Item item : items) {
            if (quotes.stream().noneMatch(q -> BatchNaming.names(q, l.line().valueDate(), item))) {
                return new Failure(MATCH_TYPE_EVIDENCE, "batch_not_named", Map.of("statementRef",
                        item.statementRef()));
            }
        }
        Failure other = otherBatchNamed(batch, l, items);
        if (other != null) {
            return other;
        }
        return s.matchType() == MatchType.NARRATION_REFERENCES_BATCH ? null
                : new Failure(MATCH_TYPE_EVIDENCE, "batch_not_named", Map.of());
    }

    /** The narration names a statement of the provider that is not among the chosen ones. */
    private static Failure otherBatchNamed(Leftovers batch, Leftover l, List<Item> items) {
        Set<String> chosen = identities(items);
        for (Item other : batch.providerItems(l.line(), items.getFirst().partyId())) {
            if (!chosen.contains(other.identity())
                    && BatchNaming.names(l.maskedNarration(), l.line().valueDate(), other)) {
                return new Failure(MATCH_TYPE_EVIDENCE, "other_batch_named", Map.of("statementRef",
                        other.statementRef()));
            }
        }
        return null;
    }

    private static Set<String> identities(List<Item> items) {
        Set<String> identities = new HashSet<>();
        items.forEach(i -> identities.add(i.identity()));
        return identities;
    }

    /** B7: valid suggestions of one run that share an item contradict each other, so none of them stands. */
    private static List<Verdict> conflicts(List<Verdict> verdicts) {
        Map<String, List<String>> users = new LinkedHashMap<>();
        for (Verdict v : verdicts) {
            if (v.state() == State.VALID) {
                v.items().forEach(i -> users.computeIfAbsent(i.identity(), k -> new ArrayList<>())
                        .add(v.leftover().handle()));
            }
        }
        return verdicts.stream().map(v -> v.state() != State.VALID ? v : v.items().stream()
                .filter(i -> users.get(i.identity()).size() > 1).findFirst()
                .map(i -> v.rejected(RUN_CONFLICTS, "conflicting_suggestions", Map.of("statementRef",
                        i.statementRef(), "lines", users.get(i.identity()))))
                .orElse(v)).toList();
    }
}
