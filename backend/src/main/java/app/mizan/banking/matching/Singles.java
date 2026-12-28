package app.mizan.banking.matching;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One line against one item (reference and amount strategies), with the shortfall and excess rules of 7.3. */
final class Singles {

    private Singles() {
    }

    /**
     * Within tolerance: the item's available amount is allocated and the difference goes to BANK_CHARGES or SUSPENSE.
     * A shortfall beyond tolerance allocates the bank amount (partial clearing, flag SHORT); an excess beyond tolerance
     * allocates the item and leaves the excess as difference (flag OVER). Both wait for a person.
     */
    static Solution of(LineView line, CandidateItem item, long available, long tolerance,
            Map<String, Object> evidence) {
        long amount = line.amountMinor();
        long allocation;
        Set<Solution.Flag> flags = EnumSet.noneOf(Solution.Flag.class);
        if (Math.abs(amount - available) <= tolerance) {
            allocation = available;
        } else if (Math.abs(amount) < Math.abs(available)) {
            allocation = amount;
            flags.add(Solution.Flag.SHORT);
        } else {
            allocation = available;
            flags.add(Solution.Flag.OVER);
        }
        Map<String, Object> facts = new LinkedHashMap<>(evidence);
        facts.put("openItemKey", item.itemKey());
        facts.put("availableMinor", available);
        return new Solution(List.of(line), List.of(new Solution.Allocation(item, allocation)), tolerance, flags, facts);
    }

    /** True when the item can take money of the line's sign (money in clears debit items, money out credit items). */
    static boolean sameSign(LineView line, long available) {
        return available != 0 && Long.signum(available) == line.sign();
    }
}
