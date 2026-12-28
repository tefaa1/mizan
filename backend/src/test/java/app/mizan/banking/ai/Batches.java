package app.mizan.banking.ai;

import app.mizan.banking.internal.SuggestionPort.Item;
import app.mizan.banking.internal.SuggestionPort.Line;
import app.mizan.banking.internal.SuggestionPort.Universe;
import app.mizan.banking.matching.PartyTerms;
import app.mizan.banking.matching.Tolerances;
import app.mizan.banking.matching.TourWorld;
import app.mizan.platform.text.ArabicText;
import app.mizan.seed.generator.GeneratedWorld;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/** Suggestion batches without a database: the R3 tour's hero batch and the eval items. */
final class Batches {

    /** What the November auto-match pass clears before the batch is selected. */
    private static final Set<String> CLEARED = Set.of("NE-20261104", "NE-20261108", "NE-20261111", "NE-20261122");
    /** Provider names of the seed (V5), without the "(fictional)" note. */
    private static final Map<String, String[]> NAMES = Map.of("NILE", new String[] {"Nile Express", "نايل إكسبريس"},
            "SWIFT", new String[] {"Swift Courier", "سويفت للشحن"}, "SHIPHUB", new String[] {"ShipHub", "شيب هب"},
            "LOTUS", new String[] {"Lotus Riders", "لوتس رايدرز"}, "CANAL", new String[] {"Canal Post", "كانال بوست"});

    static final String DECEMBER_LINE_1 = "تحويل وارد - سداد كشفي نايل إكسبريس عن ١٨-١٩ نوفمبر و٢٦-٣٠ نوفمبر";
    static final String DECEMBER_LINE_2 = "إيداع نقدي - فرع المعادي";
    static final long DECEMBER_AMOUNT_1 = 58_692_73;

    private Batches() {
    }

    static Universe heroUniverse() {
        Map<String, GeneratedWorld.ProviderStatement> statements = TourWorld.world().statements().stream()
                .collect(Collectors.toMap(GeneratedWorld.ProviderStatement::statementKey, s -> s, (a, b) -> b));
        List<Item> items = new ArrayList<>();
        for (TourWorld.Item i : TourWorld.items()) {
            if (CLEARED.contains(i.statementRef())) {
                continue;
            }
            GeneratedWorld.ProviderStatement s = statements.get(i.providerCode() + ":" + i.statementRef());
            items.add(new Item(i.accountKey(), i.itemKey(), TourWorld.party(i.providerCode()), i.providerCode(),
                    NAMES.get(i.providerCode())[0], NAMES.get(i.providerCode())[1], List.of(), i.statementRef(),
                    s == null ? null : s.periodStart(), s == null ? null : s.periodEnd(), i.openedOn(),
                    i.balanceMinor(), i.balanceMinor()));
        }
        return new Universe(items, TourWorld.calendar(), TourWorld.tolerances());
    }

    /** November lines 7 and 9, December lines 1 and 2 (r3.md 5.8). */
    static Leftovers hero() {
        List<Line> lines = new ArrayList<>();
        for (GeneratedWorld.BankLine l : TourWorld.bank("PCB-EGP").lines()) {
            if (l.lineNo() == 7 || l.lineNo() == 9) {
                lines.add(line(l.bookingDate(), l.valueDate(), l.amountMinor(), l.narration()));
            }
        }
        lines.add(line(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 1), DECEMBER_AMOUNT_1, DECEMBER_LINE_1));
        lines.add(line(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 2), 1_250_00, DECEMBER_LINE_2));
        return Leftovers.of(lines, heroUniverse(), Leftovers.Limits.DEFAULT);
    }

    static Line line(LocalDate booking, LocalDate value, long amount, String narration) {
        return new Line(id(booking + ":" + amount + ":" + narration), "PCB-EGP", booking, value, amount, "EGP",
                ArabicText.canonicalize(narration));
    }

    static List<Item> evalUniverse(JsonNode item) {
        return universe(item).items();
    }

    /** One golden item in isolation, through the production finder. */
    static Leftovers evalItem(JsonNode item) {
        JsonNode l = item.get("bankLine");
        return Leftovers.of(List.of(line(date(l, "bookingDate"), date(l, "valueDate"), l.get("amountMinor").asLong(),
                l.get("narration").asString())), universe(item), Leftovers.Limits.DEFAULT);
    }

    private static Universe universe(JsonNode item) {
        List<PartyTerms> terms = new ArrayList<>();
        Map<String, JsonNode> providers = new java.util.HashMap<>();
        for (JsonNode p : item.get("providers")) {
            providers.put(p.get("code").asString(), p);
            terms.add(new PartyTerms(id(p.get("code").asString()), id("contract:" + p.get("code").asString()), 1,
                    LocalDate.of(2026, 1, 1), null, p.get("toleranceMinor").asLong(), 0, 4, 2));
        }
        List<Item> items = new ArrayList<>();
        for (JsonNode i : item.get("openItems")) {
            JsonNode p = providers.get(i.get("providerCode").asString());
            items.add(new Item(i.get("accountKey").asString(), i.get("itemKey").asString(),
                    id(p.get("code").asString()), p.get("code").asString(), p.get("nameEn").asString(),
                    p.get("nameAr").asString(), List.of(), i.get("statementRef").asString(), date(i, "periodStart"),
                    date(i, "periodEnd"), date(i, "statementDate"), i.get("availableMinor").asLong(),
                    i.get("availableMinor").asLong()));
        }
        return new Universe(items, TourWorld.calendar(), Tolerances.of(terms));
    }

    private static LocalDate date(JsonNode node, String field) {
        return LocalDate.parse(node.get(field).asString());
    }

    private static UUID id(String key) {
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }
}
