package app.mizan.banking;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Payload of {@code BankLineMatched:{matchGroupId}} (SPEC 4.3), submitted when a match group is approved. Posts (EG
 * system ruleset) Dr/Cr the money account's BANK account by {@code amountMinor} against each allocation's account and
 * open-item key, and the difference to {@code differenceAccountKey}. Signs follow the bank: + = money in; an allocation
 * of the same sign as its item's balance reduces it. {@code amountMinor = sum(allocations) + differenceMinor}.
 *
 * @param matchGroupId         the approved group
 * @param moneyAccountId       its money account
 * @param ledgerAccountId      the money account's ledger account (BANK)
 * @param valueDate            the latest value date of its bank lines: the journal's document date
 * @param amountMinor          signed sum of its bank lines
 * @param currency             the money account's currency (addition to SPEC 4.3; the entity's functional currency in R1)
 * @param allocations          the cleared open items
 * @param differenceMinor      {@code amountMinor - sum(allocations)}; 0 when none
 * @param differenceAccountKey BANK_CHARGES (difference < 0), SUSPENSE (difference > 0), null when the difference is 0
 */
public record BankLineMatched(
        UUID matchGroupId,
        UUID moneyAccountId,
        UUID ledgerAccountId,
        LocalDate valueDate,
        long amountMinor,
        String currency,
        List<Allocation> allocations,
        long differenceMinor,
        String differenceAccountKey) {

    public BankLineMatched {
        Objects.requireNonNull(matchGroupId, "matchGroupId");
        Objects.requireNonNull(moneyAccountId, "moneyAccountId");
        Objects.requireNonNull(ledgerAccountId, "ledgerAccountId");
        Objects.requireNonNull(valueDate, "valueDate");
        Objects.requireNonNull(currency, "currency");
        allocations = List.copyOf(Objects.requireNonNull(allocations, "allocations"));
        if (allocations.isEmpty()) {
            throw new IllegalArgumentException("A match clears at least one open item");
        }
        long allocated = 0;
        for (Allocation allocation : allocations) {
            allocated = Math.addExact(allocated, allocation.amountMinor());
        }
        if (Math.subtractExact(amountMinor, allocated) != differenceMinor) {
            throw new IllegalArgumentException("amountMinor must equal the allocations plus the difference");
        }
        if ((differenceMinor == 0) != (differenceAccountKey == null)) {
            throw new IllegalArgumentException("A difference needs an account key, and only a difference has one");
        }
    }

    /**
     * One cleared open item.
     *
     * @param openItemKey the ledger open-item key, e.g. {@code REMIT:NILE:NE-20261104}
     * @param accountKey  the ledger system key of the item's account, e.g. {@code REMITTANCE_IN_TRANSIT}
     * @param amountMinor the allocation, signed like the bank amount
     */
    public record Allocation(String openItemKey, String accountKey, long amountMinor) {

        public Allocation {
            Objects.requireNonNull(openItemKey, "openItemKey");
            Objects.requireNonNull(accountKey, "accountKey");
            if (amountMinor == 0) {
                throw new IllegalArgumentException("An allocation is never zero");
            }
        }
    }
}
