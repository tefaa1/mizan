package app.mizan.banking.web;

import app.mizan.banking.MatchSide;
import java.util.UUID;

/**
 * One member of a match group as stored ({@code banking.v_match_item}).
 *
 * @param side        BANK_LINE (bankLineId set) or OPEN_ITEM (accountKey, openItemKey set)
 * @param amountMinor signed amount of the member
 */
public record MatchItemDto(UUID id, MatchSide side, UUID bankLineId, String accountKey, String openItemKey,
        UUID openItemId, UUID partyId, long amountMinor) {
}
