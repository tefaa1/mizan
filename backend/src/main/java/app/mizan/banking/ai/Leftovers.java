package app.mizan.banking.ai;

import app.mizan.banking.internal.SuggestionPort.Item;
import app.mizan.banking.internal.SuggestionPort.Line;
import app.mizan.banking.internal.SuggestionPort.Universe;
import app.mizan.banking.matching.Budget;
import app.mizan.banking.matching.SubsetSearch;
import app.mizan.ai.MaskTokens;
import app.mizan.ai.PiiDetector;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * One batch of leftovers with the candidates Java found for each (r3.md 5.2) and the handles the prompt uses instead of
 * ids. Pure and deterministic: the same data gives the same handles, whatever the ids are.
 */
final class Leftovers {

    /** Statement date in [value date - 30 BD, value date + 5 BD]. */
    static final int WINDOW_BEFORE_BD = 30;
    static final int WINDOW_AFTER_BD = 5;
    /** Word similarity from which a text counts as naming a provider; frozen on the dev split. */
    static final double NAME_THRESHOLD = 0.35;

    record Limits(int perLine, int hardCap) {
        static final Limits DEFAULT = new Limits(12, 16);
    }

    /** A leftover: its handle, its masked narration and its candidates, best first. */
    record Leftover(String handle, Line line, String maskedNarration, List<Item> ranked) {
    }

    private final String currency;
    private final Universe universe;
    private final List<Leftover> lines;
    private final Map<String, Item> candidates;
    private final Map<String, String> handles;

    private Leftovers(String currency, Universe universe, List<Leftover> lines, Map<String, Item> candidates) {
        this.currency = currency;
        this.universe = universe;
        this.lines = List.copyOf(lines);
        this.candidates = candidates;
        this.handles = new LinkedHashMap<>();
        candidates.forEach((handle, item) -> handles.put(item.identity(), handle));
    }

    static Leftovers of(List<Line> leftovers, Universe universe, Limits limits) {
        List<Line> sorted = new ArrayList<>(leftovers);
        sorted.sort(Comparator.comparing(Line::valueDate).thenComparingLong(Line::amountMinor)
                .thenComparing(Line::narration).thenComparing(l -> l.id().toString()));
        MaskTokens tokens = new MaskTokens();
        PiiDetector detector = new PiiDetector();
        List<List<Item>> ranked = sorted.stream().map(line -> find(line, universe, limits)).toList();
        Map<String, Item> found = new LinkedHashMap<>();
        ranked.forEach(items -> items.forEach(i -> found.put(i.identity(), i)));
        // a candidate's own reference stays readable, else a purely numeric one could never be quoted
        Set<String> references = references(found.values());
        List<Leftover> lines = new ArrayList<>();
        for (Line line : sorted) {
            lines.add(new Leftover("L" + (lines.size() + 1), line, tokens.mask(line.narration(),
                    detector.scan(line.narration(), references)), ranked.get(lines.size())));
        }
        List<Item> all = new ArrayList<>(found.values());
        all.sort(Comparator.comparing(Item::statementDate).thenComparing(Item::itemKey)
                .thenComparing(Item::accountKey));
        Map<String, Item> candidates = new LinkedHashMap<>();
        all.forEach(i -> candidates.put("C" + (candidates.size() + 1), i));
        return new Leftovers(sorted.isEmpty() ? "" : sorted.getFirst().currency(), universe, lines, candidates);
    }

    private static Set<String> references(Collection<Item> items) {
        return items.stream().map(Item::statementRef).collect(Collectors.toUnmodifiableSet());
    }

    /** The statement references of the candidates. */
    Set<String> references() {
        return references(candidates.values());
    }

    String currency() {
        return currency;
    }

    List<Leftover> lines() {
        return lines;
    }

    Map<String, Item> candidates() {
        return candidates;
    }

    String handle(Item item) {
        return handles.get(item.identity());
    }

    /** The candidate handles of a line, in handle order (the ranking is not sent). */
    List<String> membership(Leftover leftover) {
        Set<String> own = new LinkedHashSet<>();
        leftover.ranked().forEach(i -> own.add(handle(i)));
        return candidates.keySet().stream().filter(own::contains).toList();
    }

    long tolerance(Line line, Item item) {
        return universe.tolerances().tolerance(item.partyId(), line.valueDate(), line.amountMinor());
    }

    /** Every open item of the provider in the line's window with the line's sign, nearest in date first. */
    List<Item> providerItems(Line line, UUID partyId) {
        return inWindow(line, universe).stream().filter(i -> i.partyId().equals(partyId))
                .sorted(Comparator.comparingInt((Item i) -> Math.abs(distance(line, i, universe)))
                        .thenComparing(Item::itemKey)).toList();
    }

    /** Up to three sets of at most four of the provider's items that balance the line. */
    List<List<Item>> balancingSets(Line line, UUID partyId) {
        List<Item> items = providerItems(line, partyId);
        items = new ArrayList<>(items.subList(0, Math.min(items.size(), SubsetSearch.MAX_ITEMS)));
        items.sort(Comparator.comparing(Item::statementDate).thenComparing(Item::itemKey));
        long[] values = items.stream().mapToLong(Item::availableMinor).toArray();
        long tolerance = items.isEmpty() ? 0 : tolerance(line, items.getFirst());
        List<List<Item>> sets = new ArrayList<>();
        for (int[] subset : SubsetSearch.search(values, line.amountMinor(), tolerance, 3, Budget.unlimited(),
                s -> s.length <= 4).solutions()) {
            List<Item> set = new ArrayList<>();
            for (int index : subset) {
                set.add(items.get(index));
            }
            sets.add(set);
        }
        sets.sort(Comparator.comparing(s -> s.stream().map(Item::itemKey).toList().toString()));
        return sets;
    }

    // --- the candidate finder ---------------------------------------------------------------------------------------

    private record Scored(Item item, double amountFit, double score) {
    }

    /**
     * The best candidates of a line: 3 amountFit + 2 refMention + nameSim + 0.5 dateProximity. Items that neither fit
     * the amount (alone or in a combination) nor are named by the narration are left out: no suggestion with them could
     * balance and be proven, so they would only be tokens and distraction. A provider's name alone ranks, never admits.
     */
    private static List<Item> find(Line line, Universe universe, Limits limits) {
        List<Item> items = inWindow(line, universe);
        List<Scored> scored = new ArrayList<>();
        for (Item item : items) {
            double amountFit = amountFit(line, item, items, universe);
            double refMention = BatchNaming.names(line.narration(), line.valueDate(), item) ? 1 : 0;
            double nameSim = nameSimilarity(line.narration(), item);
            if (amountFit == 0 && refMention == 0) {
                continue;
            }
            double proximity = 1 - Math.min(1, Math.abs(distance(line, item, universe)) / 30.0);
            scored.add(new Scored(item, amountFit, 3 * amountFit + 2 * refMention + nameSim + 0.5 * proximity));
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparing(s -> s.item().statementDate()).thenComparing(s -> s.item().itemKey()));
        List<Item> best = new ArrayList<>();
        for (int i = 0; i < scored.size() && best.size() < limits.hardCap(); i++) {
            if (i < limits.perLine() || scored.get(i).amountFit() == 1) {
                best.add(scored.get(i).item());
            }
        }
        return best;
    }

    private static List<Item> inWindow(Line line, Universe universe) {
        return universe.items().stream()
                .filter(i -> Long.signum(i.availableMinor()) == Long.signum(line.amountMinor()))
                .filter(i -> {
                    int days = distance(line, i, universe);
                    return days <= WINDOW_BEFORE_BD && days >= -WINDOW_AFTER_BD;
                }).toList();
    }

    private static int distance(Line line, Item item, Universe universe) {
        return universe.calendar().businessDaysBetween(item.statementDate(), line.valueDate());
    }

    /** 1: balances alone; 0.5: in a balancing combination of at most three items of its provider. */
    private static double amountFit(Line line, Item item, List<Item> all, Universe universe) {
        long tolerance = universe.tolerances().tolerance(item.partyId(), line.valueDate(), line.amountMinor());
        long rest = line.amountMinor() - item.availableMinor();
        if (Math.abs(rest) <= tolerance) {
            return 1;
        }
        long[] others = all.stream().filter(i -> i != item && i.partyId().equals(item.partyId()))
                .sorted(Comparator.comparingInt((Item i) -> Math.abs(distance(line, i, universe)))
                        .thenComparing(Item::itemKey))
                .limit(SubsetSearch.MAX_ITEMS).mapToLong(Item::availableMinor).toArray();
        for (int a = 0; a < others.length; a++) {
            if (Math.abs(rest - others[a]) <= tolerance) {
                return 0.5;
            }
            for (int b = a + 1; b < others.length; b++) {
                if (Math.abs(rest - others[a] - others[b]) <= tolerance) {
                    return 0.5;
                }
            }
        }
        return 0;
    }

    static List<String> providerNames(Item item) {
        List<String> names = new ArrayList<>();
        for (String name : List.of(item.nameAr(), item.nameEn(), item.providerCode())) {
            if (!name.isBlank()) {
                names.add(name);
            }
        }
        names.addAll(item.aliases());
        return names;
    }

    private static double nameSimilarity(String narration, Item item) {
        return providerNames(item).stream().mapToDouble(n -> TrigramSimilarity.wordSimilarity(n, narration)).max()
                .orElse(0);
    }
}
