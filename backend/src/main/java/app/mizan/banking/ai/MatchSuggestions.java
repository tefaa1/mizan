package app.mizan.banking.ai;

import java.util.List;

/** The closed answer of the {@code match-suggest} use case (r3.md 5.3): handles, enums and verbatim quotes only. */
public record MatchSuggestions(List<LineSuggestion> lines) {

    public record LineSuggestion(String line, Decision decision, List<String> candidates, MatchType matchType,
                                 List<Evidence> evidence) {
    }

    /** @param candidate the quoted candidate's handle; "" for {@link EvidenceSource#NARRATION} */
    public record Evidence(EvidenceSource source, String candidate, String quote) {
    }

    public enum Decision {
        SUGGEST, NO_SUGGESTION
    }

    public enum MatchType {
        NARRATION_REFERENCES_BATCH, COUNTERPARTY_ALIAS, NONE
    }

    public enum EvidenceSource {
        NARRATION, CANDIDATE_REF, CANDIDATE_PROVIDER_NAME
    }
}
