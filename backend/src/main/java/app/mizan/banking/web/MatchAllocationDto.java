package app.mizan.banking.web;

import java.util.UUID;

/**
 * An allocation to a ledger open item.
 *
 * @param accountKey  ledger system key of the item's account (REMITTANCE_IN_TRANSIT, PROVIDER_PAYABLE)
 * @param openItemKey e.g. {@code REMIT:NILE:NE-20261104}
 * @param openItemId  ledger.v_open_item.id, when known
 * @param partyId     the item's party (provider), when it has one
 * @param amountMinor signed like the bank amount; clears the item by this much
 */
public record MatchAllocationDto(String accountKey, String openItemKey, UUID openItemId, UUID partyId,
        long amountMinor) {
}
