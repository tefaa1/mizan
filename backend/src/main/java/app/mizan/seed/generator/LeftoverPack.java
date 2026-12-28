package app.mizan.seed.generator;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Golden set of feature B (docs/spec/r3.md 6.1): 120 bank lines the deterministic matcher leaves over, each with its
 * own universe of open remittances and its truth; 40 dev, 80 held out, in the same proportions. Two of the five
 * providers are look-alikes ({@code NVCARGO}, {@code SWLINE}) that exist only in this pack.
 */
public final class LeftoverPack {

    static final long DEV_SEED = 20261201L;
    static final long HELD_OUT_SEED = Long.reverse(DEV_SEED) ^ GeneratorConfig.HELD_OUT_SALT;
    public static final long TOLERANCE_MINOR = 100;
    static final int MAX_SUBSET = 4;
    /** The first aliases of a provider belong to the dev split, the others to the held-out one. */
    private static final int DEV_ALIASES = 2;
    private static final EgCalendar CAL = EgCalendar.INSTANCE;

    record Provider(String code, String prefix, int[] cadence, String nameEn, String nameAr, String[] aliases) {
    }

    /** aliases: how banks print the name (typos, transliteration, abbreviation, mixed script). */
    static final List<Provider> PROVIDERS = List.of(
            new Provider("NILE", "NE-", new int[] {3, 4}, "Nile Express", "نايل إكسبريس للشحن",
                    new String[] {"نيل اكسبرس", "نايل اكسبريس ش", "NILE EXPRES", "نايل Express", "NILE EXPRSS SHIPPING",
                            "نايل اكسبرس للشحن"}),
            new Provider("SWIFT", "SWF-", new int[] {7}, "Swift Courier", "سويفت كورير",
                    new String[] {"سويفت كوريير", "SWIFT COURER", "سويفت Courier", "سويفت كورير ش م م", "SWFT COURIER"}),
            new Provider("SHIPHUB", "SH-", new int[] {7}, "ShipHub Egypt", "شيب هب مصر",
                    new String[] {"شيب هاب مصر", "SHIP HUB EG", "شيبهب مصر", "ShipHub مصر", "SHIPHB EGYPT"}),
            new Provider("NVCARGO", "NV-", new int[] {7}, "Nile Valley Cargo", "نايل فالي كارجو",
                    new String[] {"نيل فالي كارجو", "NILE VALEY CARGO", "نايل فالى Cargo"}),
            new Provider("SWLINE", "SL-", new int[] {7}, "Swift Line Logistics", "سويفت لاين للخدمات اللوجستية",
                    new String[] {"سويفت لين لوجستيك", "SWIFT LINE LOGISTIC", "سويفت لاين Logistics"}));

    private static final String[] MONTHS_AR = {"يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو", "يوليو", "أغسطس",
            "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر"};
    private static final String[] MONTHS_EN = {"JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT",
            "NOV", "DEC"};

    /** Kinds with their held-out count (dev: half). */
    static final Map<String, Integer> MIX = new java.util.LinkedHashMap<>();

    static {
        MIX.put("REF_VARIANT", 20);
        MIX.put("PERIOD", 12);
        MIX.put("COUNTERPARTY_ALIAS", 16);
        MIX.put("MANY_TO_ONE", 12);
        MIX.put("UNSOLVABLE", 20);
    }

    static final class Item {
        Provider provider;
        String ref;
        LocalDate from;
        LocalDate to;
        LocalDate date;
        long net;

        String statementKey() {
            return provider.code() + ":" + ref;
        }
    }

    private LeftoverPack() {
    }

    public static List<ObjectNode> dev() {
        return build(LayoutPack.DEV, "B-D", DEV_SEED, 2);
    }

    public static List<ObjectNode> heldOut() {
        return build(LayoutPack.HELD_OUT, "B-H", HELD_OUT_SEED, 1);
    }

    private static List<ObjectNode> build(String split, String prefix, long seed, int divisor) {
        List<ObjectNode> out = new ArrayList<>();
        for (Map.Entry<String, Integer> kind : MIX.entrySet()) {
            for (int i = 0; i < kind.getValue() / divisor; i++) {
                String id = prefix + String.format("%03d", out.size() + 1);
                out.add(item(split, id, kind.getKey(), i, new SplittableRandom(seed * 1_000_003L + id.hashCode())));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- one item

    private static ObjectNode item(String split, String id, String kind, int index, SplittableRandom r) {
        for (int attempt = 0; attempt < 2_000; attempt++) {
            ObjectNode n = tryItem(split, id, kind, index, r);
            if (n != null) {
                return n;
            }
        }
        throw new IllegalStateException("no universe suits " + id + " " + kind);
    }

    private static ObjectNode tryItem(String split, String id, String kind, int index, SplittableRandom r) {
        LocalDate value = CAL.nextBusinessDay(LocalDate.of(2026, 4, 20).plusDays(r.nextInt(215)));
        List<Item> universe = universe(value, r);
        // the real couriers only: the look-alikes are distractors
        Provider p = PROVIDERS.get(index % 3);
        List<Item> own = universe.stream().filter(x -> x.provider == p
                && x.from.getMonth() == x.to.getMonth()).toList();
        List<Item> recent = own.subList(Math.max(0, own.size() - 5), own.size());
        if (recent.size() < 3) {
            return null;
        }
        Item truth = recent.get(r.nextInt(recent.size() - 1));
        List<Item> settles = new ArrayList<>(List.of(truth));
        String name = r.nextInt(3) == 0 ? p.nameEn() : p.nameAr();
        // the held-out spellings never occur in the dev split, so nothing tuned on dev has seen them
        String alias = split.equals(LayoutPack.DEV) ? p.aliases()[r.nextInt(DEV_ALIASES)]
                : p.aliases()[DEV_ALIASES + r.nextInt(p.aliases().length - DEV_ALIASES)];
        String detail = kind;
        String narration;
        long amount;
        switch (kind) {
            case "REF_VARIANT" -> {
                twin(universe, truth, index % 2 == 0 ? 0 : 150 + r.nextInt(2_000), r);
                narration = "تحويل وارد " + name + " " + refVariant(truth.ref, index);
                amount = truth.net;
            }
            case "PERIOD" -> {
                twin(universe, truth, 0, r);
                narration = "حوالة واردة - " + name + " عن " + period(truth, index);
                amount = truth.net;
            }
            case "COUNTERPARTY_ALIAS" -> {
                // the same amount is open at another courier; only the (misspelled) name tells them apart
                Item other = universe.stream().filter(x -> x.provider != p).skip(r.nextInt(10)).findFirst().orElseThrow();
                other.net = truth.net;
                narration = (index % 2 == 0 ? "حواله وارده - " : "INCOMING TRF ") + alias;
                amount = truth.net;
                if (solutions(universe, p, amount) != 1) {
                    return null;
                }
            }
            case "MANY_TO_ONE" -> {
                settles = new ArrayList<>(recent.subList(0, index % 3 == 2 && recent.size() > 3 ? 3 : 2));
                Item twinOf = settles.getLast();
                twin(universe, twinOf, 0, r);
                List<String> named = new ArrayList<>();
                for (Item s : settles) {
                    named.add(index % 2 == 0 ? refVariant(s.ref, index / 2) : period(s, index / 2));
                }
                narration = "سداد كشوف " + name + " " + String.join(" و", named);
                amount = settles.stream().mapToLong(x -> x.net).sum();
            }
            default -> {
                settles = List.of();
                switch (index % 5) {
                    case 0 -> {
                        detail = "CASH_DEPOSIT";
                        narration = "إيداع نقدي - فرع " + pick(r, "المعادي", "مدينة نصر", "الدقي", "سموحة");
                        amount = 50_000L + r.nextInt(300) * 5_000L;
                        if (PROVIDERS.stream().anyMatch(q -> solutions(universe, q, amount) != 0)) {
                            return null;
                        }
                    }
                    case 1 -> {
                        detail = "SUPPLIER_REFUND";
                        narration = "رد مبلغ من المورد " + pick(r, "القاهرة للتغليف", "النور للكرتون", "الدلتا للطباعة");
                        amount = 100_000L + r.nextInt(900_000);
                        if (PROVIDERS.stream().anyMatch(q -> solutions(universe, q, amount) != 0)) {
                            return null;
                        }
                    }
                    case 2 -> {
                        detail = "FITS_TWO_UNNAMED";
                        twin(universe, truth, 0, r);
                        narration = "حوالة واردة - " + name;
                        amount = truth.net;
                        if (solutions(universe, p, amount) < 2) {
                            return null;
                        }
                    }
                    case 3 -> {
                        detail = "NAMED_AMOUNT_MISMATCH";
                        narration = "تحويل وارد " + name + " " + refVariant(truth.ref, index / 5);
                        amount = truth.net - 25_000 - r.nextInt(150_000);
                        if (solutions(universe, p, amount) != 0) {
                            return null;
                        }
                    }
                    default -> {
                        detail = "ALIAS_NO_FIT";
                        narration = "حواله وارده - " + alias;
                        amount = 700_000L + r.nextInt(5_000_000);
                        if (solutions(universe, p, amount) != 0) {
                            return null;
                        }
                    }
                }
            }
        }
        if (amount <= 0) {
            return null;
        }
        if (index % 9 == 4) {
            narration += " ت " + "010" + String.format("%08d", r.nextInt(100_000_000));
        } else if (index % 9 == 8) {
            narration += " EG780092004520000000311300562";
        }
        return json(split, id, detail, value, narration, amount, universe, settles);
    }

    private static List<Item> universe(LocalDate value, SplittableRandom r) {
        List<Item> all = new ArrayList<>();
        for (Provider p : PROVIDERS) {
            List<Item> own = new ArrayList<>();
            LocalDate end = value.minusDays(1 + r.nextInt(3));
            int n = 0;
            while (ChronoUnit.DAYS.between(end, value) <= 43) {
                Item i = new Item();
                i.provider = p;
                i.to = end;
                i.from = end.minusDays(p.cadence()[n++ % p.cadence().length] - 1L);
                LocalDate next = CAL.nextBusinessDay(end);
                i.date = next.isAfter(value) ? value : next;
                i.ref = p.prefix() + i.from.toString().replace("-", "");
                i.net = 800_000L + r.nextInt(8_200_000);
                own.addFirst(i);
                end = i.from.minusDays(1);
            }
            all.addAll(own);
        }
        return all;
    }

    /** Gives the truth's neighbour statement of the same courier an equal or nearly equal amount. */
    private static void twin(List<Item> universe, Item truth, long off, SplittableRandom r) {
        List<Item> others = universe.stream().filter(x -> x.provider == truth.provider && x != truth).toList();
        Item t = others.get(Math.min(others.size() - 1, others.size() / 2 + r.nextInt(others.size() / 2)));
        t.net = truth.net + off;
    }

    static int solutions(List<Item> universe, Provider p, long amount) {
        long[] nets = universe.stream().filter(x -> x.provider == p).mapToLong(x -> x.net).toArray();
        return count(nets, 0, 0, amount, 0);
    }

    private static int count(long[] nets, int from, int size, long amount, long sum) {
        int found = size > 0 && Math.abs(amount - sum) <= TOLERANCE_MINOR ? 1 : 0;
        if (size < MAX_SUBSET) {
            for (int i = from; i < nets.length; i++) {
                found += count(nets, i + 1, size + 1, amount, sum + nets[i]);
            }
        }
        return found;
    }

    // ---------------------------------------------------------------- narration

    private static String refVariant(String ref, int variant) {
        String prefix = ref.substring(0, ref.indexOf('-'));
        String digits = ref.substring(ref.indexOf('-') + 1);
        return switch (variant % 5) {
            case 0 -> prefix + "-" + arabic(digits);
            case 1 -> prefix + digits;
            case 2 -> prefix + " " + digits.substring(0, 4) + " " + digits.substring(4);
            case 3 -> prefix.charAt(0) + "-" + digits;
            default -> "كشف " + digits;
        };
    }

    private static String period(Item i, int variant) {
        int a = i.from.getDayOfMonth();
        int b = i.to.getDayOfMonth();
        int m = i.from.getMonthValue() - 1;
        return switch (variant % 4) {
            case 0 -> arabic(a + "-" + b) + " " + MONTHS_AR[m];
            case 1 -> "من " + a + " إلى " + b + " " + MONTHS_AR[m];
            case 2 -> a + "-" + b + " " + MONTHS_EN[m];
            default -> a + " الى " + b + " " + MONTHS_AR[m] + " " + i.from.getYear();
        };
    }

    private static String arabic(String text) {
        StringBuilder sb = new StringBuilder();
        for (char c : text.toCharArray()) {
            sb.append(c >= '0' && c <= '9' ? (char) (0x0660 + c - '0') : c);
        }
        return sb.toString();
    }

    private static String pick(SplittableRandom r, String... options) {
        return options[r.nextInt(options.length)];
    }

    // ---------------------------------------------------------------- JSON

    private static ObjectNode json(String split, String id, String kind, LocalDate value, String narration,
                                   long amount, List<Item> universe, List<Item> settles) {
        ObjectNode n = WorldFiles.JSON.createObjectNode();
        n.put("itemId", id).put("split", split).put("kind", kind);
        n.putObject("bankLine").put("bookingDate", value.toString()).put("valueDate", value.toString())
                .put("narration", narration).put("amountMinor", amount).put("currency", "EGP");
        ArrayNode providers = n.putArray("providers");
        for (Provider p : PROVIDERS) {
            providers.addObject().put("code", p.code()).put("nameEn", p.nameEn()).put("nameAr", p.nameAr())
                    .put("toleranceMinor", TOLERANCE_MINOR);
        }
        ArrayNode items = n.putArray("openItems");
        for (Item i : universe) {
            items.addObject().put("accountKey", "REMITTANCE_IN_TRANSIT").put("itemKey", "REMIT:" + i.statementKey())
                    .put("providerCode", i.provider.code()).put("statementKey", i.statementKey())
                    .put("statementRef", i.ref).put("periodStart", i.from.toString())
                    .put("periodEnd", i.to.toString()).put("statementDate", i.date.toString())
                    .put("availableMinor", i.net);
        }
        ObjectNode truth = n.putObject("truth");
        truth.put("outcome", settles.isEmpty() ? "UNSOLVABLE" : "SETTLES");
        ArrayNode keys = truth.putArray("settlesStatementKeys");
        settles.forEach(s -> keys.add(s.statementKey()));
        return n;
    }
}
