package app.mizan.banking.matching;

import app.mizan.ledger.SystemAccounts;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One way to match bank lines to open items. Signs (docs/spec/banking.md 5): allocations are signed like the bank amount
 * and the item's balance; {@code difference = amount - allocated}, negative to BANK_CHARGES, positive to SUSPENSE.
 *
 * @param lines          the bank lines (one, or several for a split transfer), by value date and line number
 * @param allocations    the items cleared and how much of each
 * @param toleranceMinor the contract tolerance that applied (0 without a contract)
 * @param flags          SHORT: the bank paid less than the item beyond tolerance (partial clearing); OVER: more
 * @param evidence       why the strategy found it (tokens, date distances, ...)
 */
public record Solution(
        List<LineView> lines,
        List<Allocation> allocations,
        long toleranceMinor,
        Set<Flag> flags,
        Map<String, Object> evidence) {

    /** Why a solution must wait for a person even when it is the only one. */
    public enum Flag {
        SHORT,
        OVER
    }

    /** {@code amountMinor} of {@code item}, signed like the item's balance. */
    public record Allocation(CandidateItem item, long amountMinor) {

        public Allocation {
            Objects.requireNonNull(item, "item");
            if (amountMinor == 0) {
                throw new IllegalArgumentException("An allocation is never zero");
            }
        }
    }

    public Solution {
        lines = List.copyOf(lines);
        List<Allocation> sorted = new ArrayList<>(allocations);
        sorted.sort(Comparator.comparing((Allocation a) -> a.item().openedOn())
                .thenComparing(a -> a.item().itemKey()));
        allocations = List.copyOf(sorted);
        flags = flags == null || flags.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(flags));
        evidence = evidence == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(evidence));
        if (lines.isEmpty() || allocations.isEmpty()) {
            throw new IllegalArgumentException("A solution has lines and allocations");
        }
    }

    public long amountMinor() {
        return lines.stream().mapToLong(LineView::amountMinor).sum();
    }

    public long allocatedMinor() {
        return allocations.stream().mapToLong(Allocation::amountMinor).sum();
    }

    public long differenceMinor() {
        return amountMinor() - allocatedMinor();
    }

    /** BANK_CHARGES for a negative difference, SUSPENSE for a positive one, null for none. */
    public String differenceAccountKey() {
        long difference = differenceMinor();
        return difference < 0 ? SystemAccounts.BANK_CHARGES : difference > 0 ? SystemAccounts.SUSPENSE : null;
    }

    public boolean withinTolerance() {
        return Math.abs(differenceMinor()) <= toleranceMinor;
    }

    /** The latest value date of the lines: the journal's document date. */
    public LocalDate valueDate() {
        return lines.stream().map(LineView::valueDate).max(Comparator.naturalOrder()).orElseThrow();
    }

    public LocalDate earliestOpenedOn() {
        return allocations.stream().map(a -> a.item().openedOn()).min(Comparator.naturalOrder()).orElseThrow();
    }

    /** The order of solutions of an ambiguous outcome: earliest opened_on, then the item keys. */
    public static final Comparator<Solution> ORDER = Comparator.comparing(Solution::earliestOpenedOn)
            .thenComparing(s -> String.join(",", s.allocations().stream().map(a -> a.item().itemKey()).toList()));

    /** The solution's signature (docs/spec/banking.md 7.4). */
    public String signature() {
        return Signatures.of(lines.stream().map(LineView::id).toList(),
                allocations.stream().map(a -> new Signatures.Member(a.item().accountKey(), a.item().itemKey(),
                        a.amountMinor())).toList());
    }
}
