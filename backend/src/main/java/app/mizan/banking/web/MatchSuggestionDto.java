package app.mizan.banking.web;

import app.mizan.banking.MatchStrategyKind;
import java.util.List;

/**
 * A complete solution the engine's strategies find for the line right now (what auto-match would propose), offered to
 * the maker as a one-click proposal.
 *
 * @param ambiguous true when the strategy found another solution as well
 */
public record MatchSuggestionDto(MatchStrategyKind strategy, boolean ambiguous, List<MatchAllocationDto> allocations,
        long differenceMinor, String differenceAccountKey) {
}
