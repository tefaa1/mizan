package app.mizan.banking;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A maker's match proposal (actor HUMAN, strategy MANUAL): whole bank lines of one money account against open-item
 * allocations. The difference ({@code sum(lines) - sum(allocations)}) goes to BANK_CHARGES when negative and SUSPENSE
 * when positive; it must stay within the entity's manual difference limit.
 *
 * @param bankLineIds          UNMATCHED lines of one money account (1-50)
 * @param allocations          allocations, signed like the bank amount (1-200)
 * @param resolvesMatchGroupId an ambiguous RULE group of the same lines that this proposal resolves (it becomes
 *                             REJECTED); null otherwise
 * @param note                 the maker's note for the checker, or null
 */
public record ManualProposal(UUID entityId, List<UUID> bankLineIds, List<Allocation> allocations,
        UUID resolvesMatchGroupId, String note) {

    public ManualProposal {
        Objects.requireNonNull(entityId, "entityId");
        bankLineIds = List.copyOf(Objects.requireNonNull(bankLineIds, "bankLineIds"));
        allocations = List.copyOf(Objects.requireNonNull(allocations, "allocations"));
        if (bankLineIds.isEmpty() || allocations.isEmpty()) {
            throw new IllegalArgumentException("A proposal needs at least one bank line and one allocation");
        }
    }

    /** One proposed allocation to the open item {@code openItemKey} of the account with system key {@code accountKey}. */
    public record Allocation(String accountKey, String openItemKey, long amountMinor) {

        public Allocation {
            Objects.requireNonNull(accountKey, "accountKey");
            Objects.requireNonNull(openItemKey, "openItemKey");
            if (amountMinor == 0) {
                throw new IllegalArgumentException("An allocation is never zero");
            }
        }
    }
}
