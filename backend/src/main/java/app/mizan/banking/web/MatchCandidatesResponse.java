package app.mizan.banking.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Candidates for one bank line ({@code GET /api/bank-lines/{id}/candidates}): a closed, deterministic candidate set
 * (same currency, REMITTANCE_IN_TRANSIT and PROVIDER_PAYABLE items with something available, inside the widened
 * business-day window) ranked for the maker, plus the engine's complete suggestions.
 */
public record MatchCandidatesResponse(
        UUID bankLineId,
        long amountMinor,
        String currency,
        LocalDate valueDate,
        long toleranceMinor,
        List<MatchCandidateDto> candidates,
        List<MatchSuggestionDto> suggestions) {
}
