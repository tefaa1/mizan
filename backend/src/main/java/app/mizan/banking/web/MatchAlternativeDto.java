package app.mizan.banking.web;

import java.util.List;

/** Another solution the engine found for an ambiguous group (the maker may propose it instead). */
public record MatchAlternativeDto(List<MatchAllocationDto> allocations, long differenceMinor) {
}
