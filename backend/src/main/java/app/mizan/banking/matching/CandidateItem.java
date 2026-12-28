package app.mizan.banking.matching;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * An open item a bank line may clear ({@code ledger.v_open_item} of a candidate account, with its availability).
 *
 * @param accountKey     ledger system key of the item's account (REMITTANCE_IN_TRANSIT, PROVIDER_PAYABLE)
 * @param itemKey        the open-item key, e.g. {@code REMIT:NILE:NE-20261104}
 * @param partyId        the item's party (the provider), or null
 * @param balanceMinor   ledger balance, signed (+ = debit)
 * @param availableMinor balance minus the reservations of live match groups, signed like the balance
 * @param windowFrom     first value date of a bank line that may clear it by amount (opened_on - 2 BD)
 * @param windowTo       last such value date (opened_on + max(10, lag + grace) BD)
 */
public record CandidateItem(
        UUID id,
        String accountKey,
        String accountCode,
        String itemKey,
        UUID partyId,
        String partyCode,
        LocalDate openedOn,
        long balanceMinor,
        long availableMinor,
        LocalDate windowFrom,
        LocalDate windowTo) {

    public CandidateItem {
        Objects.requireNonNull(accountKey, "accountKey");
        Objects.requireNonNull(itemKey, "itemKey");
        Objects.requireNonNull(openedOn, "openedOn");
        windowFrom = windowFrom == null ? openedOn : windowFrom;
        windowTo = windowTo == null ? openedOn : windowTo;
    }

    /** The segment of the key after its last {@code :} ({@code REMIT:SWIFT:SWF-2026-09} -> {@code SWF-2026-09}). */
    public String token() {
        return itemKey.substring(itemKey.lastIndexOf(':') + 1);
    }

    /** True when a line with this value date may clear the item by amount (AMOUNT_DATE, SUBSET_SUM, FEE_NETTED). */
    public boolean inWindow(LocalDate valueDate) {
        return !valueDate.isBefore(windowFrom) && !valueDate.isAfter(windowTo);
    }

    /** {@code accountKey/itemKey}: the identity of the item inside the pool. */
    public String identity() {
        return accountKey + "/" + itemKey;
    }
}
