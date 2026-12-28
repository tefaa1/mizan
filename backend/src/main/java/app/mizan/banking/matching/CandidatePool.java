package app.mizan.banking.matching;

import app.mizan.platform.calendar.CalendarRules;
import app.mizan.platform.text.ArabicText;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The open items one engine pass may clear, with their availability (docs/spec/banking.md 7.1), the entity's calendar
 * and contract terms, and the party names used as narration hints. In memory only: the engine reduces availability as
 * it proposes, so two lines of one chunk never take the same money.
 */
public final class CandidatePool {

    private static final Pattern PARENTHESIZED = Pattern.compile("\\([^)]*\\)");

    private final List<CandidateItem> items;
    private final Map<String, Long> available = new HashMap<>();
    private final CalendarRules calendar;
    private final Tolerances tolerances;
    private final Map<UUID, List<String>> partyNames;
    private final List<LineView> peers = new ArrayList<>();

    private CandidatePool(List<CandidateItem> items, CalendarRules calendar, Tolerances tolerances,
            Map<UUID, List<String>> partyNames) {
        this.items = items;
        this.calendar = calendar;
        this.tolerances = tolerances;
        this.partyNames = partyNames;
        for (CandidateItem item : items) {
            available.put(item.identity(), item.availableMinor());
        }
    }

    /**
     * A pool of the given items (any order; kept by opened_on, then key).
     *
     * @param partyNames names of the item parties (English, Arabic, code), raw: normalized here for narration hints
     */
    public static CandidatePool of(Collection<CandidateItem> items, CalendarRules calendar, Tolerances tolerances,
            Map<UUID, ? extends Collection<String>> partyNames) {
        List<CandidateItem> sorted = new ArrayList<>(items);
        sorted.sort(Comparator.comparing(CandidateItem::openedOn).thenComparing(CandidateItem::itemKey)
                .thenComparing(CandidateItem::accountKey));
        Map<UUID, List<String>> names = new LinkedHashMap<>();
        if (partyNames != null) {
            partyNames.forEach((party, raw) -> {
                List<String> normalized = new ArrayList<>();
                for (String name : raw) {
                    String key = hintKey(name);
                    if (key != null && key.length() >= 3 && !normalized.contains(key)) {
                        normalized.add(key);
                    }
                }
                names.put(party, List.copyOf(normalized));
            });
        }
        return new CandidatePool(List.copyOf(sorted), Objects.requireNonNull(calendar, "calendar"),
                Objects.requireNonNull(tolerances, "tolerances"), names);
    }

    /** A party name as a narration hint: normalized, without parenthesized parts ("(fictional)"). */
    static String hintKey(String name) {
        if (name == null) {
            return null;
        }
        String normalized = ArabicText.normalizeForMatch(PARENTHESIZED.matcher(name).replaceAll(" "));
        return normalized == null || normalized.isBlank() ? null : normalized;
    }

    /** Every item with money left to clear, by opened_on then key. */
    public List<CandidateItem> openItems() {
        List<CandidateItem> open = new ArrayList<>();
        for (CandidateItem item : items) {
            if (available(item) != 0) {
                open.add(item);
            }
        }
        return open;
    }

    /**
     * R2: accounts whose items the amount-only strategies (AMOUNT_DATE, SUBSET_SUM, FEE_NETTED) may take. The payables
     * items (PAY:, BILL:, EMP:, ADV:, PAYROLL:, SI:, SALTAX:) clear only by reference, so an amount coincidence never
     * settles a supplier.
     */
    public static final java.util.Set<String> AMOUNT_ACCOUNTS = java.util.Set.of("REMITTANCE_IN_TRANSIT",
            "PROVIDER_PAYABLE", "PAYOUT_IN_TRANSIT");

    /** The open items the amount-only strategies may use. */
    public List<CandidateItem> amountItems() {
        List<CandidateItem> open = new ArrayList<>();
        for (CandidateItem item : openItems()) {
            if (AMOUNT_ACCOUNTS.contains(item.accountKey())) {
                open.add(item);
            }
        }
        return open;
    }

    /** Every item of the pool, cleared or not. */
    public List<CandidateItem> allItems() {
        return items;
    }

    /** What is left of the item after this pass's proposals. */
    public long available(CandidateItem item) {
        return available.getOrDefault(item.identity(), 0L);
    }

    /** Takes {@code amountMinor} (signed like the item) off the item. */
    public void consume(CandidateItem item, long amountMinor) {
        long left = available(item);
        if (Long.signum(amountMinor) != Long.signum(left) || Math.abs(amountMinor) > Math.abs(left)) {
            throw new IllegalStateException("Allocation " + amountMinor + " exceeds what is left of " + item.itemKey()
                    + " (" + left + ")");
        }
        available.put(item.identity(), left - amountMinor);
    }

    public CalendarRules calendar() {
        return calendar;
    }

    public Tolerances tolerances() {
        return tolerances;
    }

    /** Business days from {@code from} to {@code to} (negative when {@code to} is earlier). */
    public int businessDays(java.time.LocalDate from, java.time.LocalDate to) {
        return calendar.businessDaysBetween(from, to);
    }

    /**
     * The party whose name the line's narration (or reference) carries, or null: the first party, in the order the pool
     * was given them, with a name of at least three characters contained in the normalized narration.
     */
    public UUID partyHint(LineView line) {
        String text = line.narrationNormalized() + " "
                + (line.referenceNormalized() == null ? "" : line.referenceNormalized());
        for (Map.Entry<UUID, List<String>> party : partyNames.entrySet()) {
            for (String name : party.getValue()) {
                if (text.contains(name)) {
                    return party.getKey();
                }
            }
        }
        return null;
    }

    /** The other undecided lines of the chunk (FEE_NETTED split transfers). */
    public List<LineView> peers() {
        return List.copyOf(peers);
    }

    /** Set by the engine before each line. */
    public void setPeers(Collection<LineView> lines) {
        peers.clear();
        peers.addAll(lines);
    }
}
