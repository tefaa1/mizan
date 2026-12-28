package app.mizan.banking.matching;

import app.mizan.platform.calendar.CalendarRules;
import app.mizan.platform.text.ArabicText;
import app.mizan.seed.generator.EgCalendar;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.WorldGenerator;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The generator's November world as the matching engine sees it after go-live: the remittance open items (go-live
 * Swift September plus every non-history statement, latest revision), the providers' terms from the seed contracts and
 * the bank statements. Shared by the engine tests (and the ITs, which insert the same items into the ledger).
 */
public final class TourWorld {

    /** One remittance open item as the ledger would hold it. */
    public record Item(String providerCode, String statementRef, String itemKey, String accountKey, String accountCode,
            LocalDate openedOn, long balanceMinor) {
    }

    /** Lag and grace of the seed contracts (src/main/resources/seed/contracts), tolerance 1.00 for all. */
    public static final Map<String, int[]> LAG_GRACE = Map.of("NILE", new int[] {4, 2}, "SWIFT", new int[] {25, 3},
            "SHIPHUB", new int[] {5, 2}, "LOTUS", new int[] {4, 2}, "CANAL", new int[] {4, 2});

    private static GeneratedWorld world;

    private TourWorld() {
    }

    public static synchronized GeneratedWorld world() {
        if (world == null) {
            world = WorldGenerator.generate(GeneratorConfig.defaults());
        }
        return world;
    }

    public static UUID party(String code) {
        return UUID.nameUUIDFromBytes(("party:" + code).getBytes(StandardCharsets.UTF_8));
    }

    public static CalendarRules calendar() {
        return CalendarRules.of(UUID.nameUUIDFromBytes("EG".getBytes(StandardCharsets.UTF_8)), "EG", List.of(5, 6),
                EgCalendar.INSTANCE.holidays());
    }

    /** Remittance items open at go-live plus one per non-history statement (latest revision). */
    public static List<Item> items() {
        GeneratedWorld w = world();
        List<Item> items = new ArrayList<>();
        for (GeneratedWorld.RemittanceInTransitItem r : w.goLive().remittancesInTransit()) {
            items.add(new Item(r.providerCode(), r.statementRef(), r.openItemKey(), "REMITTANCE_IN_TRANSIT", "1210",
                    r.statementDate(), r.netMinor()));
        }
        Map<String, GeneratedWorld.ProviderStatement> latest = new LinkedHashMap<>();
        for (GeneratedWorld.ProviderStatement s : w.statements()) {
            if ("HISTORY".equals(s.role())) {
                continue;
            }
            latest.merge(s.statementKey(), s, (a, b) -> a.revision() >= b.revision() ? a : b);
        }
        for (GeneratedWorld.ProviderStatement s : latest.values()) {
            long net = s.netMinor();
            if (net > 0) {
                items.add(new Item(s.providerCode(), s.statementRef(), "REMIT:" + s.statementKey(),
                        "REMITTANCE_IN_TRANSIT", "1210", openedOn(s), net));
            } else if (net < 0) {
                items.add(new Item(s.providerCode(), s.statementRef(), "PROVIDER_AP:" + s.statementKey(),
                        "PROVIDER_PAYABLE", "2100", openedOn(s), net));
            }
        }
        return items;
    }

    /** Nile's layouts print no statement date, so intake takes the period's end and the ledger opens the item on it. */
    private static LocalDate openedOn(GeneratedWorld.ProviderStatement s) {
        return s.providerCode().equals("NILE") ? s.periodEnd() : s.statementDate();
    }

    public static Tolerances tolerances() {
        List<PartyTerms> terms = new ArrayList<>();
        LAG_GRACE.forEach((code, lg) -> terms.add(new PartyTerms(party(code), UUID.nameUUIDFromBytes(
                ("contract:" + code).getBytes(StandardCharsets.UTF_8)), 1, LocalDate.of(2026, 1, 1), null, 100, 0,
                lg[0], lg[1])));
        return Tolerances.of(terms);
    }

    public static CandidatePool pool() {
        CalendarRules calendar = calendar();
        Tolerances tolerances = tolerances();
        List<CandidateItem> candidates = new ArrayList<>();
        Map<UUID, List<String>> names = new LinkedHashMap<>();
        for (Item item : items()) {
            UUID party = party(item.providerCode());
            int window = tolerances.windowDays(party, item.openedOn());
            candidates.add(new CandidateItem(UUID.nameUUIDFromBytes(item.itemKey().getBytes(StandardCharsets.UTF_8)),
                    item.accountKey(), item.accountCode(), item.itemKey(), party, item.providerCode(),
                    item.openedOn(), item.balanceMinor(), item.balanceMinor(),
                    calendar.addBusinessDays(item.openedOn(), -Tolerances.EARLY_BD),
                    calendar.addBusinessDays(item.openedOn(), window)));
        }
        names.put(party("NILE"), List.of("Nile Express", "نايل إكسبريس للشحن (شركة وهمية)", "NILE"));
        names.put(party("SWIFT"), List.of("Swift Courier", "سويفت كورير (شركة وهمية)", "SWIFT"));
        names.put(party("SHIPHUB"), List.of("ShipHub", "شيب هب (شركة وهمية)", "SHIPHUB"));
        return CandidatePool.of(candidates, calendar, tolerances, names);
    }

    public static GeneratedWorld.BankStatement bank(String moneyAccountCode) {
        return world().bankStatements().stream().filter(b -> b.moneyAccountCode().equals(moneyAccountCode))
                .findFirst().orElseThrow();
    }

    /** The statement's lines as the engine sees them (PCB has no reference column: reference null). */
    public static List<LineView> lines(GeneratedWorld.BankStatement statement, boolean withReferences) {
        List<LineView> lines = new ArrayList<>();
        for (GeneratedWorld.BankLine l : statement.lines()) {
            String narration = ArabicText.canonicalize(l.narration());
            String reference = withReferences ? l.reference() : null;
            lines.add(new LineView(UUID.nameUUIDFromBytes((statement.moneyAccountCode() + ":" + l.lineNo())
                    .getBytes(StandardCharsets.UTF_8)), null, l.lineNo(), l.bookingDate(), l.valueDate(),
                    l.amountMinor(), "EGP", narration, ArabicText.normalizeForMatch(narration), reference,
                    reference == null ? null : ArabicText.normalizeForMatch(reference)));
        }
        return lines;
    }
}
