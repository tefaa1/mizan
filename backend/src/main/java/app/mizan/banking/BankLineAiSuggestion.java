package app.mizan.banking;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The latest match suggestion of a bank line ({@code banking.bank_line.ai_suggestion}, r3.md 5.6). Every number in it was
 * computed by Java; only the quotes come from the answer, and each was found verbatim in its source.
 *
 * @param aiCallId     the metered call, or null when none was made
 * @param provenance   {@code live}, {@code recorded}, {@code authored} or {@code baseline}; null without a call
 * @param badge        the honest UI label of the provenance
 * @param matchType    {@code NARRATION_REFERENCES_BATCH}, {@code COUNTERPARTY_ALIAS} or {@code NONE}
 * @param validator    the validator that rejected it, or null
 * @param reason       REJECTED or FALLBACK: the machine-readable reason
 * @param matchGroupId VALID: the PROPOSED group it became
 */
public record BankLineAiSuggestion(
        UUID correlationId,
        UUID aiCallId,
        String provenance,
        String badge,
        String handle,
        State state,
        String matchType,
        List<Allocation> allocations,
        List<Quote> evidence,
        Explanation explanation,
        String validator,
        String reason,
        Map<String, Object> reasonParams,
        UUID matchGroupId,
        UUID requestedBy,
        Instant at) {

    public BankLineAiSuggestion {
        allocations = allocations == null ? List.of() : List.copyOf(allocations);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        reasonParams = reasonParams == null ? Map.of() : reasonParams;
    }

    /** SUPERSEDED: a later decision (human proposal, rejection, reversal) replaced it; the record stays. */
    public enum State {
        VALID, REJECTED, NONE, FALLBACK, SUPERSEDED
    }

    public record Allocation(String accountKey, String openItemKey, String statementRef) {
    }

    /** @param start UTF-16 offset of the quote in the narration as displayed; -1 when it quotes a candidate */
    public record Quote(String source, String quote, int start, int end, String candidateRef) {
    }

    /** What the UI renders: the template key is the match type, the rest Java's own numbers. */
    public record Explanation(String template, List<Item> items, long bankMinor, long differenceMinor,
            long toleranceMinor, String currency) {
    }

    public record Item(String statementRef, LocalDate periodStart, LocalDate periodEnd, long openMinor, String quote) {
    }

    public BankLineAiSuggestion withGroup(UUID groupId) {
        return new BankLineAiSuggestion(correlationId, aiCallId, provenance, badge, handle, state, matchType,
                allocations, evidence, explanation, validator, reason, reasonParams, groupId, requestedBy, at);
    }

    public BankLineAiSuggestion rejected(String validator, String reason, Map<String, Object> params) {
        return new BankLineAiSuggestion(correlationId, aiCallId, provenance, badge, handle, State.REJECTED, matchType,
                allocations, evidence, explanation, validator, reason, params, null, requestedBy, at);
    }
}
