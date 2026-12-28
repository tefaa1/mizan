package app.mizan.banking.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/**
 * A maker's manual proposal ({@code POST /api/match-groups}).
 *
 * @param bankLineIds          UNMATCHED lines of one money account
 * @param allocations          open-item allocations; lines minus allocations is the difference (BANK_CHARGES when
 *                             negative, SUSPENSE when positive), within the entity's manual difference limit
 * @param resolvesMatchGroupId an ambiguous RULE group of exactly these lines that this proposal resolves, or null
 * @param note                 shown to the checker
 */
public record ProposeMatchRequest(
        @NotEmpty @Size(max = 50) List<@NotNull UUID> bankLineIds,
        @NotEmpty @Size(max = 200) List<@NotNull @Valid MatchAllocationRequest> allocations,
        UUID resolvesMatchGroupId,
        @Size(max = 500) String note) {
}
