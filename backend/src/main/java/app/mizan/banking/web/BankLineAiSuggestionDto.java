package app.mizan.banking.web;

import app.mizan.banking.BankLineAiSuggestion;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The latest suggestion run's result for a bank line. {@code reason} and {@code reasonParams} are rendered by the client;
 * quote offsets are UTF-16 offsets into the line's narration (-1 for quotes of a candidate).
 */
public record BankLineAiSuggestionDto(
        UUID correlationId,
        BankLineAiSuggestion.State state,
        String provenance,
        String badge,
        String matchType,
        UUID matchGroupId,
        List<BankLineAiSuggestion.Quote> evidence,
        BankLineAiSuggestion.Explanation explanation,
        String validator,
        String reason,
        Map<String, Object> reasonParams) {

    public static BankLineAiSuggestionDto of(BankLineAiSuggestion s) {
        return s == null ? null : new BankLineAiSuggestionDto(s.correlationId(), s.state(), s.provenance(), s.badge(),
                s.matchType(), s.matchGroupId(), s.evidence(), s.explanation(), s.validator(), s.reason(),
                s.reasonParams());
    }
}
