package app.mizan.banking;

import java.util.UUID;

/**
 * One member of a match group ({@code banking.v_match_item}): a bank line (bankLineId) or an open-item allocation
 * (accountKey + openItemKey).
 */
public record MatchItemView(
        UUID id,
        MatchSide side,
        UUID bankLineId,
        String accountKey,
        String openItemKey,
        UUID openItemId,
        UUID partyId,
        long amountMinor) {
}
