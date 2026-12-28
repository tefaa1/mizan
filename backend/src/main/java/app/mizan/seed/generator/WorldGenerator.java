package app.mizan.seed.generator;

import app.mizan.seed.generator.Drafts.CodChangeDraft;
import app.mizan.seed.generator.Drafts.LineDraft;
import app.mizan.seed.generator.Drafts.OrderDraft;
import app.mizan.seed.generator.Drafts.ShipLineDraft;
import app.mizan.seed.generator.Drafts.ShipmentDraft;
import app.mizan.seed.generator.GeneratedWorld.BankBalanceItem;
import app.mizan.seed.generator.GeneratedWorld.BankLine;
import app.mizan.seed.generator.GeneratedWorld.BankStatement;
import app.mizan.seed.generator.GeneratedWorld.ClaimResponseLine;
import app.mizan.seed.generator.GeneratedWorld.CodChange;
import app.mizan.seed.generator.GeneratedWorld.Customer;
import app.mizan.seed.generator.GeneratedWorld.Fee;
import app.mizan.seed.generator.GeneratedWorld.GoLive;
import app.mizan.seed.generator.GeneratedWorld.Order;
import app.mizan.seed.generator.GeneratedWorld.OrderLine;
import app.mizan.seed.generator.GeneratedWorld.PendingCodItem;
import app.mizan.seed.generator.GeneratedWorld.PlantedCase;
import app.mizan.seed.generator.GeneratedWorld.Product;
import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import app.mizan.seed.generator.GeneratedWorld.RemittanceInTransitItem;
import app.mizan.seed.generator.GeneratedWorld.Shipment;
import app.mizan.seed.generator.GeneratedWorld.ShipmentLine;
import app.mizan.seed.generator.GeneratedWorld.StatementLine;
import app.mizan.seed.generator.GeneratedWorld.StatusChange;
import app.mizan.seed.generator.GeneratedWorld.TbLine;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Builds the deterministic Sahra Botanicals world (docs/spec/generator.md). Pure Java: no Spring, no database. The
 * same {@link GeneratorConfig} always yields the same world and byte-identical files.
 */
public final class WorldGenerator {

    static final LocalDate LAST_HISTORY_ORDER_DAY = LocalDate.of(2026, 10, 25);
    static final LocalDate LAST_OCTOBER_BUSINESS_DAY = LocalDate.of(2026, 10, 29);
    static final int FIRST_ORDER_NUMBER = 7001;

    /** Nile's November periods (twice weekly; S8 = 26-30 Nov is the month-end statement in the new hard layout). */
    static final List<LocalDate[]> NILE_PERIODS = List.of(
            period("2026-11-01", "2026-11-03"), period("2026-11-04", "2026-11-05"),
            period("2026-11-08", "2026-11-10"), period("2026-11-11", "2026-11-12"),
            period("2026-11-15", "2026-11-17"), period("2026-11-18", "2026-11-19"),
            period("2026-11-22", "2026-11-25"), period("2026-11-26", "2026-11-30"));
    /** ShipHub's weekly (Sunday-Saturday) November statements; 29-30 Nov falls in a December statement. */
    static final List<LocalDate[]> SHIPHUB_WEEKS = List.of(
            period("2026-11-01", "2026-11-07"), period("2026-11-08", "2026-11-14"),
            period("2026-11-15", "2026-11-21"), period("2026-11-22", "2026-11-28"));

    /** The PCB bank plan over the Nile statements (0-based): S2+S3+S4 in one credit, S5 = S6 ambiguous, ... */
    static final int[] NILE_TRIPLE = {1, 2, 3};
    static final int NILE_AMBIGUOUS_A = 4;
    static final int NILE_AMBIGUOUS_B = 5;
    static final int NILE_ONE_TO_ONE = 6;
    static final int NILE_LEFTOVER = 0;
    static final int NILE_HARD = 7;
    static final long BANK_TOLERANCE_MINOR = 100;

    static final LocalDate SWIFT_AUG_STATEMENT_DATE = LocalDate.of(2026, 9, 10);
    static final LocalDate SWIFT_SEP_STATEMENT_DATE = LocalDate.of(2026, 10, 22);
    static final LocalDate SWIFT_OCT_STATEMENT_DATE = LocalDate.of(2026, 11, 9);
    static final LocalDate SWIFT_OCT_REV2_DATE = LocalDate.of(2026, 11, 16);

    private static final String[] FIRST = {"Mariam", "Nour", "Salma", "Yasmin", "Farida", "Habiba", "Malak", "Jana",
            "Rana", "Dina", "Heba", "Mona", "Sara", "Aya", "Reem", "Laila", "Hana", "Nada", "Shahd", "Rawan", "Ahmed",
            "Omar", "Youssef", "Karim", "Mostafa", "Mahmoud", "Ali", "Hassan", "Tarek", "Amr"};
    private static final String[] LAST = {"Hassan", "Mohamed", "Ibrahim", "Mahmoud", "Ali", "Abdelrahman", "Saleh",
            "Fathy", "Mansour", "Shafik", "Kamal", "Naguib", "Zaki", "Farouk", "Helmy", "Gamal", "Sherif", "Soliman",
            "Abdallah", "Ezzat", "Fouad", "Rashed", "Badawi", "Hegazy", "Khalil", "Nassar", "Ragab", "Tawfik",
            "Yassin", "Lotfy"};
    private static final String[] AR_FIRST = {"مريم", "نور", "سلمى", "ياسمين", "فريدة", "حبيبة", "ملك", "هبة", "منى",
            "سارة", "أحمد", "عمر", "يوسف", "كريم"};
    private static final String[] AR_LAST = {"حسن", "محمد", "إبراهيم", "محمود", "علي", "صالح", "فتحي", "منصور",
            "كمال", "زكي"};
    private static final String[] STREETS = {"El Nasr", "El Tahrir", "Abbas El Akkad", "Gamal Abdel Nasser",
            "El Horreya", "Port Said", "El Geish", "Salah Salem", "El Thawra", "Mostafa El Nahas", "El Galaa",
            "Saad Zaghloul"};
    private static final String[][] GOVERNORATES = {
            {"Cairo", "33", "Nasr City", "Heliopolis", "Maadi", "New Cairo", "Shubra", "Zamalek", "Mokattam", "El Rehab"},
            {"Giza", "19", "Dokki", "Mohandessin", "Haram", "6th of October", "Sheikh Zayed", "Faisal"},
            {"Alexandria", "12", "Smouha", "Sidi Gaber", "Miami", "Gleem", "Agami", "Sporting"},
            {"Dakahlia", "5", "Mansoura", "Talkha"}, {"Gharbia", "4", "Tanta", "El Mahalla El Kubra"},
            {"Sharqia", "4", "Zagazig", "10th of Ramadan"}, {"Qalyubia", "4", "Banha", "Shubra El Kheima"},
            {"Monufia", "2", "Shebin El Kom", "Menouf"}, {"Beheira", "2", "Damanhour", "Kafr El Dawar"},
            {"Port Said", "2", "Port Fouad", "El Sharq"}, {"Ismailia", "2", "Ismailia", "Fayed"},
            {"Suez", "2", "Suez", "El Arbaeen"}, {"Minya", "2", "Minya", "Mallawi"}, {"Asyut", "2", "Asyut", "Manfalut"},
            {"Sohag", "1", "Sohag", "Akhmim"}, {"Qena", "1", "Qena", "Nag Hammadi"}, {"Luxor", "2", "Luxor", "Esna"},
            {"Aswan", "1", "Aswan", "Kom Ombo"}};

    private final GeneratorConfig cfg;
    private final long seed;
    private final int variant;
    private final EgCalendar cal = EgCalendar.INSTANCE;
    private final Catalog catalog;
    private final Map<String, Contract> contracts;
    private final FeeEngine fees;
    private final List<Customer> customers = new ArrayList<>();
    private final List<OrderDraft> orders = new ArrayList<>();
    private final List<ShipmentDraft> shipments = new ArrayList<>();
    private int orderCounter;
    private int shipmentCounter;
    private int firstOrderNumber = FIRST_ORDER_NUMBER;
    /** Added to every AWB counter: the rush numbers its parcels outside the demo world's ranges. */
    private long awbOffset;

    // planted references (docs/spec/generator.md section 7)
    final List<ShipmentDraft> dnr = new ArrayList<>();
    ShipmentDraft dnrCapped;
    ShipmentDraft rev2Added;
    ShipmentDraft rev1CodTypo;
    long rev1TypoCodMinor;
    final List<ShipmentDraft> rev1MissingCodFee = new ArrayList<>();
    ShipmentDraft expiringOvercharge;
    int expiringOverchargeStatement;
    ShipmentDraft s8Short;
    ShipmentDraft s8DeliveryOvercharge;
    ShipmentDraft s8CodFeeOvercharge;
    ShipmentDraft s8LegitCodEdit;
    ShipmentDraft s8Partial;
    ShipmentDraft s8RefusalFee;
    ShipmentDraft nileExchange;
    ShipmentDraft shipHubExchange;
    ShipmentDraft nileReturnPickup;
    ShipmentDraft shipHubReturnPickup;
    ShipmentDraft nileCashCollection;
    final List<ShipmentDraft> equalizerTopUps = new ArrayList<>();
    ShipmentDraft equalizer;

    private WorldGenerator(GeneratorConfig cfg) {
        this.cfg = cfg;
        this.seed = cfg.effectiveSeed();
        this.variant = cfg.variant();
        this.catalog = Catalog.load();
        this.contracts = Contract.loadAll();
        this.fees = new FeeEngine(contracts);
    }

    public static GeneratedWorld generate(GeneratorConfig cfg) {
        return new WorldGenerator(cfg).run();
    }

    private GeneratedWorld run() {
        makeCustomers();
        makeHistory();
        plantHistory();
        makeNovember();
        plantNovember();
        equalizeNileAndCheckBankPlan();
        numberOrdersAndShipments();
        Map<ShipmentDraft, Shipment> frozenShipments = freezeShipments();
        List<Order> frozenOrders = freezeOrders();
        List<ProviderStatement> statements = buildStatements();
        GoLive goLive = buildGoLive(statements);
        List<BankStatement> banks = buildBanks(statements, goLive);
        List<ClaimResponseLine> claim = buildClaimResponse();
        List<Shipment> shipmentList = new ArrayList<>(frozenShipments.values());
        shipmentList.sort(Comparator.comparing(Shipment::pickedUpAt).thenComparing(Shipment::awb));
        GeneratedWorld partial = new GeneratedWorld(cfg, catalog.products(), customers, frozenOrders, shipmentList,
                List.of(), statements, banks, goLive, claim, List.of());
        List<GeneratedWorld.WebhookEvent> webhooks = WebhookBuilder.build(partial, seed);
        List<PlantedCase> planted = PlantedCases.build(this, partial, cal);
        return new GeneratedWorld(cfg, catalog.products(), customers, frozenOrders, shipmentList, webhooks,
                statements, banks, goLive, claim, planted);
    }

    /**
     * The month-end rush (r3.md 9.2): {@code count} orders of 1-2 December with their parcels up to 2 Dec 11:00. Orders
     * placed on 1 December ship the same day and reach the customer the next morning; the others only arrive.
     */
    static GeneratedWorld rush(int count, int firstOrderNumber) {
        GeneratorConfig cfg = GeneratorConfig.defaults();
        WorldGenerator g = new WorldGenerator(cfg);
        g.firstOrderNumber = firstOrderNumber;
        g.awbOffset = 500_000;
        g.makeCustomers();
        SplittableRandom r = g.rng("rush");
        LocalDate d1 = LocalDate.of(2026, 12, 1);
        LocalDate d2 = LocalDate.of(2026, 12, 2);
        for (int i = 0; i < count; i++) {
            boolean ships = r.nextInt(100) < 92;
            LocalDateTime at = (ships ? d1 : d2).atTime(8, 0).plusSeconds(r.nextInt(ships ? 4 * 3600 : 10_000));
            OrderDraft o = g.plainOrder(at, g.customerIn(r, "Cairo", "Giza", "Alexandria"), g.randomBasket(r), false);
            if (!ships) {
                continue;
            }
            o.providerCode = g.pickProvider(r);
            o.carrierCode = g.pickCarrier(o.providerCode, o.customer, r);
            ShipmentDraft s = g.scheduleForward(o, r, d1, 1);
            s.ofdAt = d2.atTime(7, 0).plusSeconds(r.nextInt(3600));
            s.finalAt = d2.atTime(8, 30).plusSeconds(r.nextInt(9000));
            int roll = r.nextInt(100);
            if (roll < 84) {
                deliver(s);
            } else if (roll < 96) {
                returnToOrigin(s, roll % 2 == 0 ? "REFUSED" : "UNREACHABLE", 0);
            } else if (!partiallyDeliver(s, r)) {
                deliver(s);
            }
        }
        g.numberOrdersAndShipments();
        List<Shipment> parcels = new ArrayList<>(g.freezeShipments().values());
        parcels.sort(Comparator.comparing(Shipment::pickedUpAt).thenComparing(Shipment::awb));
        GeneratedWorld w = new GeneratedWorld(cfg, g.catalog.products(), g.customers, g.freezeOrders(), parcels,
                List.of(), List.of(), List.of(), null, List.of(), List.of());
        return new GeneratedWorld(cfg, w.products(), w.customers(), w.orders(), w.shipments(),
                WebhookBuilder.build(w, g.seed ^ 0x72757368L), List.of(), List.of(), null, List.of(), List.of());
    }

    // =====================================================================================================
    // randomness helpers

    private SplittableRandom rng(String purpose) {
        return new SplittableRandom(seed * 1_000_003L + purpose.hashCode());
    }

    private static <T> T pick(SplittableRandom r, T[] items) {
        return items[r.nextInt(items.length)];
    }

    private static LocalDate[] period(String from, String to) {
        return new LocalDate[] {LocalDate.parse(from), LocalDate.parse(to)};
    }

    private static int[] allocate(int total, double[] weights) {
        double sum = 0;
        for (double w : weights) {
            sum += w;
        }
        long[] scaled = new long[weights.length];
        for (int i = 0; i < weights.length; i++) {
            scaled[i] = Math.round(weights[i] / sum * 1_000_000);
        }
        long[] parts = Drafts.largestRemainder(total, scaled);
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            out[i] = (int) parts[i];
        }
        return out;
    }

    private static double dayWeight(LocalDate d) {
        return switch (d.getDayOfWeek()) {
            case THURSDAY -> 1.25;
            case FRIDAY -> 1.10;
            case MONDAY, TUESDAY -> 0.95;
            default -> 1.0;
        };
    }

    // =====================================================================================================
    // customers

    private void makeCustomers() {
        SplittableRandom r = rng("customers");
        int totalWeight = 0;
        for (String[] g : GOVERNORATES) {
            totalWeight += Integer.parseInt(g[1]);
        }
        for (int i = 1; i <= 1400; i++) {
            boolean arabic = r.nextInt(100) < 15;
            String first = arabic ? pick(r, AR_FIRST) : pick(r, FIRST);
            String last = arabic ? pick(r, AR_LAST) : pick(r, LAST);
            int roll = r.nextInt(totalWeight);
            String[] gov = GOVERNORATES[0];
            for (String[] g : GOVERNORATES) {
                roll -= Integer.parseInt(g[1]);
                if (roll < 0) {
                    gov = g;
                    break;
                }
            }
            String city = gov[2 + r.nextInt(gov.length - 2)];
            String email = arabic ? "customer" + i + "@example.com"
                    : (first + "." + last + "." + i).toLowerCase(Locale.ROOT) + "@example.com";
            String address = (1 + r.nextInt(180)) + " " + pick(r, STREETS) + " St., Apt " + (1 + r.nextInt(24));
            customers.add(new Customer(7_300_000_000_000L + i * 271L, first, last, String.format("+201000%06d", i),
                    email, gov[0], city, address));
        }
    }

    private Customer anyCustomer(SplittableRandom r) {
        return customers.get(r.nextInt(customers.size()));
    }

    private Customer customerIn(SplittableRandom r, String... governorates) {
        while (true) {
            Customer c = anyCustomer(r);
            for (String g : governorates) {
                if (c.governorate().equals(g)) {
                    return c;
                }
            }
        }
    }

    // =====================================================================================================
    // orders

    private List<LineDraft> randomBasket(SplittableRandom r) {
        int roll = r.nextInt(100);
        int n = roll < 55 ? 1 : roll < 85 ? 2 : roll < 97 ? 3 : 4;
        List<Product> pool = new ArrayList<>(catalog.products());
        List<LineDraft> lines = new ArrayList<>();
        while (lines.size() < n) {
            Product p = pool.remove(r.nextInt(pool.size()));
            boolean set = p.category().equals("SET");
            if (set && r.nextInt(100) < 55) {
                continue;
            }
            lines.add(new LineDraft(p, !set && r.nextInt(100) < 15 ? 2 : 1));
        }
        return lines;
    }

    /** A basket of single units whose list total lies in [min, max] and whose weight stays within maxGrams. */
    private List<LineDraft> basketInRange(SplittableRandom r, long minMinor, long maxMinor, int maxGrams) {
        for (int attempt = 0; attempt < 10_000; attempt++) {
            List<Product> pool = new ArrayList<>(catalog.products());
            List<LineDraft> lines = new ArrayList<>();
            long total = 0;
            int grams = catalog.packagingGrams();
            while (total < minMinor && !pool.isEmpty()) {
                Product p = pool.remove(r.nextInt(pool.size()));
                if (grams + p.grams() > maxGrams) {
                    continue;
                }
                lines.add(new LineDraft(p, 1));
                total += p.priceMinor();
                grams += p.grams();
            }
            if (total >= minMinor && total <= maxMinor) {
                return lines;
            }
        }
        throw new IllegalStateException("no basket in range " + minMinor + ".." + maxMinor);
    }

    private OrderDraft newOrder(LocalDateTime at, Customer customer, List<LineDraft> lines, String discountType,
                                String discountCode, int percent, long fixedMinor, boolean reference) {
        OrderDraft o = new OrderDraft(orderCounter++);
        o.orderedAt = at;
        o.customer = customer;
        o.discountType = discountType;
        o.discountCode = discountCode;
        o.discountPercent = percent;
        o.fixedDiscountMinor = fixedMinor;
        OrderDraft.price(lines, discountType, percent, fixedMinor);
        o.initialLines = lines;
        o.lines = new ArrayList<>();
        for (LineDraft l : lines) {
            o.lines.add(l.copy());
        }
        o.referenceOnly = reference;
        orders.add(o);
        return o;
    }

    private OrderDraft plainOrder(LocalDateTime at, Customer c, List<LineDraft> lines, boolean reference) {
        return newOrder(at, c, lines, null, null, 0, 0, reference);
    }

    private OrderDraft randomOrder(SplittableRandom r, LocalDateTime at, boolean reference) {
        LocalDate d = at.toLocalDate();
        boolean whiteFriday = !d.isBefore(LocalDate.of(2026, 11, 19)) && !d.isAfter(LocalDate.of(2026, 11, 29));
        int roll = r.nextInt(100);
        if (whiteFriday && roll < 55) {
            return newOrder(at, anyCustomer(r), randomBasket(r), "percentage", "WHITEFRIDAY20", 20, 0, reference);
        }
        if (roll >= 92) {
            return newOrder(at, anyCustomer(r), randomBasket(r), "percentage", "SAHRA10", 10, 0, reference);
        }
        return plainOrder(at, anyCustomer(r), randomBasket(r), reference);
    }

    private static LocalDateTime randomTime(SplittableRandom r, LocalDate d) {
        return d.atTime(8, 0).plusMinutes(r.nextInt(16 * 60));
    }

    // =====================================================================================================
    // shipments

    private LocalDate pickupDayFor(LocalDateTime orderedAt) {
        LocalDate d = orderedAt.toLocalDate();
        return cal.isBusinessDay(d) && orderedAt.getHour() < 12 ? d : cal.nextBusinessDay(d);
    }

    private static int transitDays(String zone, SplittableRandom r) {
        return switch (zone) {
            case "CAIRO" -> 1;
            case "ALEX", "DELTA" -> 1 + r.nextInt(2);
            case "CANAL" -> 2;
            default -> 2 + r.nextInt(2);
        };
    }

    private String zoneOf(String carrier, Customer c) {
        return contracts.get(carrier).zoneOf(c.governorate());
    }

    private ShipmentDraft scheduleForward(OrderDraft o, SplittableRandom r, LocalDate pickupDay, int transitBd) {
        ShipmentDraft s = new ShipmentDraft(shipmentCounter++, o, o.providerCode, o.carrierCode, "FORWARD");
        s.zone = zoneOf(o.carrierCode, o.customer);
        s.weightGrams = o.weightGrams(catalog.packagingGrams());
        s.initialCodMinor = o.totalMinor();
        s.pickupAt = pickupDay.atTime(13, 0).plusMinutes(r.nextInt(240));
        LocalDate attempt = cal.addBusinessDays(pickupDay, transitBd);
        s.ofdAt = attempt.atTime(8, 30).plusMinutes(r.nextInt(120));
        s.finalAt = attempt.atTime(11, 0).plusMinutes(r.nextInt(540));
        for (LineDraft l : o.lines) {
            s.lines.add(new ShipLineDraft(l.product, l.qty, l.grossMinor()));
        }
        o.forward = s;
        shipments.add(s);
        return s;
    }

    private static void deliver(ShipmentDraft s) {
        s.status = "DELIVERED";
        s.collectedMinor = s.expectedCodMinor();
    }

    private static void returnToOrigin(ShipmentDraft s, String reason, long refusalFeeMinor) {
        s.status = "RETURNED";
        s.returnReason = reason;
        s.refusalFeeMinor = refusalFeeMinor;
        s.collectedMinor = 0;
    }

    /** Partial delivery: one line refused (or one unit of a two-unit line); the customer pays delivered lines + shipping. */
    private static boolean partiallyDeliver(ShipmentDraft s, SplittableRandom r) {
        if (s.lines.size() >= 2) {
            s.lines.get(r.nextInt(s.lines.size())).deliveredQty = 0;
        } else if (s.lines.get(0).qty >= 2) {
            s.lines.get(0).deliveredQty = s.lines.get(0).qty - 1;
        } else {
            return false;
        }
        s.status = "PARTIALLY_DELIVERED";
        long collected = s.order.shippingMinor();
        for (ShipLineDraft l : s.lines) {
            collected += l.deliveredGrossMinor();
        }
        s.collectedMinor = collected;
        return true;
    }

    private static void codChangeBeforeOfd(ShipmentDraft s, long newMinor, LocalDateTime at, String reason) {
        s.codChanges.add(new CodChangeDraft("COURIER_DASHBOARD", s.currentCodMinor(), newMinor, at, true, reason));
    }

    private static LocalDateTime beforeOfd(ShipmentDraft s, SplittableRandom r) {
        LocalDateTime evening = s.pickupAt.toLocalDate().atTime(19, 0).plusMinutes(r.nextInt(150));
        LocalDateTime latest = s.ofdAt.minusMinutes(40);
        return evening.isBefore(latest) && evening.isAfter(s.pickupAt) ? evening : latest;
    }

    // =====================================================================================================
    // history (Swift only, reference orders)

    private void makeHistory() {
        SplittableRandom r = rng("history");
        for (YearMonth m : cfg.historyMonths()) {
            LocalDate first = m.atDay(1).isBefore(GeneratorConfig.HISTORY_START) ? GeneratorConfig.HISTORY_START
                    : m.atDay(1);
            LocalDate last = m.atEndOfMonth().isAfter(LAST_HISTORY_ORDER_DAY) ? LAST_HISTORY_ORDER_DAY
                    : m.atEndOfMonth();
            List<LocalDate> days = first.datesUntil(last.plusDays(1)).toList();
            double[] w = days.stream().mapToDouble(WorldGenerator::dayWeight).toArray();
            int[] counts = allocate(cfg.historyOrdersByMonth().get(m), w);
            for (int i = 0; i < days.size(); i++) {
                for (int k = 0; k < counts[i]; k++) {
                    OrderDraft o = randomOrder(r, randomTime(r, days.get(i)), true);
                    o.providerCode = "SWIFT";
                    o.carrierCode = "SWIFT";
                    if (r.nextInt(100) < 3) {
                        o.cancelledAt = o.orderedAt.plusMinutes(60 + r.nextInt(540));
                        o.providerCode = null;
                        continue;
                    }
                    String zone = zoneOf("SWIFT", o.customer);
                    LocalDate pickup = pickupDayFor(o.orderedAt);
                    ShipmentDraft s = scheduleForward(o, r, pickup, transitDays(zone, r));
                    if (s.finalOn().isAfter(LAST_OCTOBER_BUSINESS_DAY)) {
                        throw new IllegalStateException("history parcel in transit at cut-over");
                    }
                    if (r.nextInt(100) < 88) {
                        deliver(s);
                    } else {
                        returnToOrigin(s, r.nextInt(100) < 65 ? "REFUSED" : "UNREACHABLE", 0);
                    }
                }
            }
        }
    }

    private void plantHistory() {
        SplittableRandom r = rng("planted-history");
        LocalDate[] dnrDays = variant == 0
                ? new LocalDate[] {LocalDate.of(2026, 10, 4), LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 7)}
                : new LocalDate[] {LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 7), LocalDate.of(2026, 10, 8)};
        int cappedIndex = variant == 0 ? 2 : 0;
        for (int i = 0; i < 3; i++) {
            List<LineDraft> basket = i == cappedIndex
                    ? basketInRange(r, 230_000, 320_000, 3000)
                    : basketInRange(r, 60_000, 150_000, 2000);
            ShipmentDraft s = plantForward(r, "SWIFT", "SWIFT", dnrDays[i], basket, true, "Cairo", "Giza", "Alexandria");
            deliver(s);
            s.plantedRole = "SWIFT_DELIVERED_NOT_REMITTED";
            dnr.add(s);
            if (i == cappedIndex) {
                dnrCapped = s;
            }
        }
        LocalDate addedDay = variant == 0 ? LocalDate.of(2026, 10, 29) : LocalDate.of(2026, 10, 28);
        rev2Added = plantForward(r, "SWIFT", "SWIFT", addedDay, basketInRange(r, 40_000, 120_000, 2000), true,
                "Cairo", "Giza");
        deliver(rev2Added);
        rev2Added.plantedRole = "SWIFT_OCT_REV2_ADDED_AWB";

        // rev1 deviations on background October deliveries (corrected by the re-issue)
        List<ShipmentDraft> october = shipments.stream()
                .filter(s -> s.providerCode.equals("SWIFT") && s.plantedRole == null && s.status.equals("DELIVERED")
                        && s.finalOn().getMonthValue() == 10)
                .toList();
        for (ShipmentDraft s : october) {
            long pounds = s.collectedMinor / 100;
            int hundreds = (int) (pounds / 100 % 10);
            int tens = (int) (pounds / 10 % 10);
            if (pounds >= 500 && tens > hundreds && s.collectedMinor % 100 == 0) {
                rev1CodTypo = s;
                long swapped = pounds - hundreds * 100L - tens * 10L + tens * 100L + hundreds * 10L;
                rev1TypoCodMinor = swapped * 100;
                s.plantedRole = "SWIFT_OCT_REV1_COD_TYPO";
                break;
            }
        }
        if (rev1CodTypo == null) {
            throw new IllegalStateException("no October parcel suits the COD typo");
        }
        while (rev1MissingCodFee.size() < 2) {
            ShipmentDraft s = october.get(r.nextInt(october.size()));
            if (s.plantedRole == null) {
                s.plantedRole = "SWIFT_OCT_REV1_MISSING_COD_FEE";
                rev1MissingCodFee.add(s);
            }
        }
    }

    /**
     * A planted FORWARD parcel whose delivery attempt falls on {@code attemptDay}: picked up the business day before,
     * ordered that morning.
     */
    private ShipmentDraft plantForward(SplittableRandom r, String provider, String carrier, LocalDate attemptDay,
                                       List<LineDraft> basket, boolean reference, String... governorates) {
        LocalDate pickup = cal.addBusinessDays(attemptDay, -1);
        OrderDraft o = plainOrder(pickup.atTime(7, 0).plusMinutes(r.nextInt(240)), customerIn(r, governorates),
                basket, reference);
        o.providerCode = provider;
        o.carrierCode = carrier;
        return scheduleForward(o, r, pickup, 1);
    }

    // =====================================================================================================
    // November

    private String pickProvider(SplittableRandom r) {
        int roll = r.nextInt(100);
        for (String p : List.of("SWIFT", "NILE", "SHIPHUB")) {
            roll -= cfg.novemberProviderShare().get(p);
            if (roll < 0) {
                return p;
            }
        }
        return "SHIPHUB";
    }

    private String pickCarrier(String provider, Customer c, SplittableRandom r) {
        if (!provider.equals("SHIPHUB")) {
            return provider;
        }
        String zone = contracts.get("LOTUS").zoneOf(c.governorate());
        if (zone.equals("CANAL")) {
            return r.nextInt(100) < 80 ? "CANAL" : "LOTUS";
        }
        return r.nextInt(100) < 65 ? "LOTUS" : "CANAL";
    }

    private void makeNovember() {
        SplittableRandom r = rng("november");
        List<LocalDate> days = GeneratorConfig.CUT_OVER.datesUntil(GeneratorConfig.MONTH_END.plusDays(1)).toList();
        double[] w = new double[days.size()];
        for (int i = 0; i < days.size(); i++) {
            LocalDate d = days.get(i);
            int dom = d.getDayOfMonth();
            double boost = dom == 27 ? 2.6 : dom >= 19 && dom <= 26 ? 1.8 : dom == 28 || dom == 29 ? 1.5 : 1.0;
            w[i] = dayWeight(d) * boost;
        }
        int[] counts = allocate(cfg.novemberOrders(), w);
        for (int i = 0; i < days.size(); i++) {
            for (int k = 0; k < counts[i]; k++) {
                OrderDraft o = randomOrder(r, randomTime(r, days.get(i)), false);
                o.providerCode = pickProvider(r);
                o.carrierCode = pickCarrier(o.providerCode, o.customer, r);
                if (r.nextInt(100) < 3) {
                    o.cancelledAt = o.orderedAt.plusMinutes(60 + r.nextInt(540));
                    o.providerCode = null;
                    continue;
                }
                String zone = zoneOf(o.carrierCode, o.customer);
                LocalDate pickup = pickupDayFor(o.orderedAt);
                int transit = transitDays(zone, r);
                if (cal.addBusinessDays(pickup, transit).isAfter(GeneratorConfig.MONTH_END)) {
                    o.providerCode = null; // not fulfilled before the business date
                    continue;
                }
                if (r.nextInt(100) < 2) {
                    storeEdit(o, r, pickup);
                }
                ShipmentDraft s = scheduleForward(o, r, pickup, transit);
                int roll = r.nextInt(100);
                if (roll < 84) {
                    if (r.nextInt(100) < 3) {
                        long old = s.initialCodMinor;
                        long cut = Math.max(1000, Amounts.divideHalfUp(old * (5 + r.nextInt(11)), 100) / 100 * 100);
                        codChangeBeforeOfd(s, old - cut, beforeOfd(s, r), "Discount agreed with the customer by phone");
                    }
                    deliver(s);
                } else if (roll < 95) {
                    String reason = r.nextInt(100) < 65 ? "REFUSED" : "UNREACHABLE";
                    long refusal = reason.equals("REFUSED") && r.nextInt(100) < 40
                            ? contracts.get(o.carrierCode).refusalCustomerMinor() : 0;
                    returnToOrigin(s, reason, refusal);
                } else if (!partiallyDeliver(s, r)) {
                    deliver(s);
                }
            }
        }
    }

    /** A store edit before fulfillment (orders/updated): one unit removed, discounts re-applied. */
    private void storeEdit(OrderDraft o, SplittableRandom r, LocalDate pickupDay) {
        List<LineDraft> edited = new ArrayList<>();
        for (LineDraft l : o.lines) {
            edited.add(l.copy());
        }
        LineDraft twoUnits = edited.stream().filter(l -> l.qty >= 2).findFirst().orElse(null);
        if (twoUnits != null) {
            twoUnits.qty--;
        } else if (edited.size() >= 2) {
            edited.remove(edited.size() - 1);
        } else {
            return;
        }
        OrderDraft.price(edited, o.discountType, o.discountPercent, o.fixedDiscountMinor);
        LocalDateTime pickupAt = pickupDay.atTime(13, 0);
        long minutes = java.time.Duration.between(o.orderedAt, pickupAt).toMinutes();
        if (minutes < 90) {
            return;
        }
        o.editedAt = o.orderedAt.plusMinutes(20 + r.nextInt((int) Math.min(minutes - 60, 2000)));
        o.lines = edited;
    }

    private void plantNovember() {
        SplittableRandom r = rng("planted-november");
        // the expiring Nile FEE_OVERCHARGE (pre-posted statement S2, or S3 in the held-out world)
        expiringOverchargeStatement = variant == 0 ? 1 : 2;
        LocalDate expDay = variant == 0 ? LocalDate.of(2026, 11, 5) : LocalDate.of(2026, 11, 10);
        expiringOvercharge = plantForward(r, "NILE", "NILE", expDay, basketInRange(r, 30_000, 90_000, 1000), false,
                "Cairo", "Giza");
        deliver(expiringOvercharge);
        expiringOvercharge.feeOverrides.put("DELIVERY", 5500L);
        expiringOvercharge.plantedRole = "NILE_EXPIRING_FEE_OVERCHARGE";

        // S8 (26-30 Nov, the hard layout): three legitimate variants and three anomalies
        LocalDate d26 = LocalDate.of(2026, 11, 26);
        LocalDate d29 = LocalDate.of(2026, 11, 29);
        LocalDate d30 = LocalDate.of(2026, 11, 30);
        LocalDate[] s8Days = variant == 0
                ? new LocalDate[] {d26, d26, d29, d29, d30, d30}
                : new LocalDate[] {d29, d30, d26, d30, d26, d29};

        s8Short = plantForward(r, "NILE", "NILE", s8Days[0], basketInRange(r, 90_000, 200_000, 2000), false,
                "Cairo", "Giza", "Alexandria");
        s8Short.codChanges.add(new CodChangeDraft("COURIER_DASHBOARD", s8Short.initialCodMinor,
                s8Short.initialCodMinor - 20_000, s8Short.ofdAt.plusMinutes(20), false,
                "COD lowered by the rider after out-for-delivery"));
        s8Short.status = "DELIVERED";
        s8Short.collectedMinor = s8Short.initialCodMinor - 20_000;
        s8Short.plantedRole = "NILE_S8_SHORT_COLLECTION";

        s8CodFeeOvercharge = plantForward(r, "NILE", "NILE", s8Days[1], basketInRange(r, 100_000, 250_000, 2000),
                false, "Cairo", "Giza", "Dakahlia", "Gharbia");
        deliver(s8CodFeeOvercharge);
        s8CodFeeOvercharge.feeOverrides.put("COD_COLLECTION",
                2 * contracts.get("NILE").codFee(s8CodFeeOvercharge.collectedMinor));
        s8CodFeeOvercharge.plantedRole = "NILE_S8_FEE_OVERCHARGE_COD";

        s8LegitCodEdit = plantForward(r, "NILE", "NILE", s8Days[2], basketInRange(r, 70_000, 150_000, 2000), false,
                "Cairo", "Giza", "Qalyubia");
        codChangeBeforeOfd(s8LegitCodEdit, s8LegitCodEdit.initialCodMinor - 5_000, beforeOfd(s8LegitCodEdit, r),
                "Discount agreed with the customer by phone");
        deliver(s8LegitCodEdit);
        s8LegitCodEdit.plantedRole = "NILE_S8_LEGIT_COD_EDIT";

        List<LineDraft> threeLines;
        do {
            threeLines = basketInRange(r, 60_000, 160_000, 2000);
        } while (threeLines.size() != 3);
        s8Partial = plantForward(r, "NILE", "NILE", s8Days[3], threeLines, false, "Cairo", "Giza", "Alexandria");
        int refused = 0;
        for (int i = 1; i < s8Partial.lines.size(); i++) {
            if (s8Partial.lines.get(i).grossMinor < s8Partial.lines.get(refused).grossMinor) {
                refused = i;
            }
        }
        s8Partial.lines.get(refused).deliveredQty = 0;
        s8Partial.status = "PARTIALLY_DELIVERED";
        long partialCollected = s8Partial.order.shippingMinor();
        for (ShipLineDraft l : s8Partial.lines) {
            partialCollected += l.deliveredGrossMinor();
        }
        s8Partial.collectedMinor = partialCollected;
        s8Partial.plantedRole = "NILE_S8_PARTIAL_DELIVERY";

        s8RefusalFee = plantForward(r, "NILE", "NILE", s8Days[4], basketInRange(r, 40_000, 120_000, 2000), false,
                "Cairo", "Giza", "Sharqia");
        returnToOrigin(s8RefusalFee, "REFUSED", contracts.get("NILE").refusalCustomerMinor());
        s8RefusalFee.plantedRole = "NILE_S8_REFUSAL_FEE";

        s8DeliveryOvercharge = plantForward(r, "NILE", "NILE", s8Days[5], basketInRange(r, 30_000, 90_000, 1000),
                false, "Cairo", "Giza");
        deliver(s8DeliveryOvercharge);
        s8DeliveryOvercharge.feeOverrides.put("DELIVERY", 6500L);
        s8DeliveryOvercharge.plantedRole = "NILE_S8_FEE_OVERCHARGE_DELIVERY";

        // exchanges, return pickups and the cash collection on pre-posted statements
        nileExchange = plantExchange(r, "NILE", "NILE", variant == 0 ? LocalDate.of(2026, 11, 9)
                : LocalDate.of(2026, 11, 10));
        shipHubExchange = plantExchange(r, "SHIPHUB", "LOTUS", variant == 0 ? LocalDate.of(2026, 11, 10)
                : LocalDate.of(2026, 11, 9));
        nileReturnPickup = plantReturnPickup(r, "NILE", "NILE", variant == 0 ? LocalDate.of(2026, 11, 11)
                : LocalDate.of(2026, 11, 12));
        shipHubReturnPickup = plantReturnPickup(r, "SHIPHUB", "CANAL", variant == 0 ? LocalDate.of(2026, 11, 16)
                : LocalDate.of(2026, 11, 17));
        nileCashCollection = plantCashCollection(r, variant == 0 ? LocalDate.of(2026, 11, 16)
                : LocalDate.of(2026, 11, 17));
    }

    private Product pricierAlternative(Product p, SplittableRandom r) {
        List<Product> same = catalog.products().stream()
                .filter(q -> !q.sku().equals(p.sku()) && q.category().equals(p.category())
                        && q.priceMinor() >= p.priceMinor())
                .toList();
        if (!same.isEmpty()) {
            return same.get(r.nextInt(same.size()));
        }
        List<Product> any = catalog.products().stream()
                .filter(q -> !q.sku().equals(p.sku()) && q.priceMinor() > p.priceMinor()
                        && !q.category().equals("SET"))
                .toList();
        return any.get(r.nextInt(any.size()));
    }

    /** A delivered single-item forward order and, on exchangeDay, its EXCHANGE shipment (new item out, old back). */
    private ShipmentDraft plantExchange(SplittableRandom r, String provider, String carrier, LocalDate exchangeDay) {
        Product original;
        do {
            original = catalog.products().get(r.nextInt(catalog.products().size()));
        } while (original.category().equals("SET") || original.priceMinor() > 40_000);
        LocalDate originalAttempt = cal.addBusinessDays(exchangeDay, -4);
        ShipmentDraft fwd = plantForward(r, provider, carrier, originalAttempt, new ArrayList<>(List.of(
                new LineDraft(original, 1))), false, "Cairo", "Giza", "Alexandria");
        deliver(fwd);
        Product replacement = pricierAlternative(original, r);
        ShipmentDraft ex = new ShipmentDraft(shipmentCounter++, fwd.order, provider, carrier, "EXCHANGE");
        ex.zone = fwd.zone;
        ex.weightGrams = replacement.grams() + catalog.packagingGrams();
        ex.lines.add(new ShipLineDraft(replacement, 1, replacement.priceMinor()));
        ex.returnedLines.add(new ShipLineDraft(original, 1, fwd.lines.get(0).grossMinor));
        ex.initialCodMinor = replacement.priceMinor() - fwd.lines.get(0).grossMinor;
        scheduleService(ex, r, exchangeDay);
        deliver(ex);
        ex.related = fwd;
        ex.plantedRole = provider + "_EXCHANGE";
        shipments.add(ex);
        return ex;
    }

    /** A delivered forward order and, on pickupDay, its RETURN_PICKUP: the courier collects the item and refunds it. */
    private ShipmentDraft plantReturnPickup(SplittableRandom r, String provider, String carrier, LocalDate pickupDay) {
        Product original;
        do {
            original = catalog.products().get(r.nextInt(catalog.products().size()));
        } while (original.category().equals("SET"));
        LocalDate originalAttempt = cal.addBusinessDays(pickupDay, -5);
        ShipmentDraft fwd = plantForward(r, provider, carrier, originalAttempt, new ArrayList<>(List.of(
                new LineDraft(original, 1))), false, "Cairo", "Giza", "Port Said", "Ismailia", "Suez");
        deliver(fwd);
        ShipmentDraft rp = new ShipmentDraft(shipmentCounter++, fwd.order, provider, carrier, "RETURN_PICKUP");
        rp.zone = fwd.zone;
        rp.weightGrams = original.grams() + catalog.packagingGrams();
        rp.returnedLines.add(new ShipLineDraft(original, 1, fwd.lines.get(0).grossMinor));
        rp.initialCodMinor = -fwd.lines.get(0).grossMinor;
        scheduleService(rp, r, pickupDay);
        rp.status = "DELIVERED";
        rp.collectedMinor = rp.initialCodMinor;
        rp.related = fwd;
        rp.plantedRole = provider + "_RETURN_PICKUP";
        shipments.add(rp);
        return rp;
    }

    /** A corporate pre-order whose 50% deposit Nile collects in cash (CASH_COLLECTION); goods ship in December. */
    private ShipmentDraft plantCashCollection(SplittableRandom r, LocalDate collectionDay) {
        Product box = catalog.bySku("SB-SET-003");
        LocalDate orderDay = cal.addBusinessDays(collectionDay, -2);
        OrderDraft o = plainOrder(orderDay.atTime(11, 0).plusMinutes(r.nextInt(120)), customerIn(r, "Cairo"),
                new ArrayList<>(List.of(new LineDraft(box, 10))), false);
        o.providerCode = "NILE";
        o.carrierCode = "NILE";
        o.tags = "corporate,deposit-via-courier";
        o.note = "Corporate gift order: 50% deposit collected in cash by Nile Express; goods ship in December.";
        ShipmentDraft cc = new ShipmentDraft(shipmentCounter++, o, "NILE", "NILE", "CASH_COLLECTION");
        cc.zone = zoneOf("NILE", o.customer);
        cc.weightGrams = catalog.packagingGrams();
        cc.initialCodMinor = o.totalMinor() / 2;
        scheduleService(cc, r, collectionDay);
        deliver(cc);
        cc.plantedRole = "NILE_CASH_COLLECTION";
        shipments.add(cc);
        return cc;
    }

    /** Dispatch the business day before, out for delivery and done on the service day. */
    private void scheduleService(ShipmentDraft s, SplittableRandom r, LocalDate day) {
        s.pickupAt = cal.addBusinessDays(day, -1).atTime(11, 0).plusMinutes(r.nextInt(180));
        s.ofdAt = day.atTime(8, 30).plusMinutes(r.nextInt(120));
        s.finalAt = day.atTime(11, 0).plusMinutes(r.nextInt(420));
    }

    // =====================================================================================================
    // Nile equalization and the bank plan

    private long nileNet(int periodIndex) {
        LocalDate[] p = NILE_PERIODS.get(periodIndex);
        return shipments.stream()
                .filter(s -> s.providerCode.equals("NILE") && !s.finalOn().isBefore(p[0]) && !s.finalOn().isAfter(p[1]))
                .mapToLong(fees::lineNet).sum();
    }

    private long periodNet(String provider, LocalDate from, LocalDate to) {
        return shipments.stream()
                .filter(s -> s.providerCode.equals(provider) && !s.finalOn().isBefore(from) && !s.finalOn().isAfter(to))
                .mapToLong(fees::lineNet).sum();
    }

    /** A plain delivered Nile parcel in the period (net <= maxNet) to tune a statement's net. */
    private ShipmentDraft nileTopUp(SplittableRandom r, int periodIndex, long maxNet) {
        LocalDate[] p = NILE_PERIODS.get(periodIndex);
        List<LocalDate> businessDays = p[0].datesUntil(p[1].plusDays(1)).filter(cal::isBusinessDay).toList();
        for (int attempt = 0; attempt < 500; attempt++) {
            List<LineDraft> basket = attempt < 400 ? randomBasket(r)
                    : new ArrayList<>(List.of(new LineDraft(catalog.bySku("SB-LIP-001"), 1)));
            LocalDate day = businessDays.get(r.nextInt(businessDays.size()));
            ShipmentDraft s = plantForward(r, "NILE", "NILE", day, basket, false, "Cairo", "Giza", "Alexandria",
                    "Dakahlia", "Gharbia", "Qalyubia");
            deliver(s);
            if (fees.lineNet(s) <= maxNet) {
                s.plantedRole = "NILE_NET_TOP_UP";
                equalizerTopUps.add(s);
                return s;
            }
            shipments.remove(s);
            orders.remove(s.order);
        }
        throw new IllegalStateException("no top-up parcel fits " + maxNet);
    }

    /** The delivered Cairo parcel (fixed-amount discount) whose net is exactly targetNet. */
    private ShipmentDraft nileEqualizer(SplittableRandom r, int periodIndex, long targetNet) {
        Contract nile = contracts.get("NILE");
        long delivery = nile.deliveryFee("CAIRO", 1000);
        long cod = -1;
        for (long c = targetNet + delivery + nile.vat(delivery); c < targetNet + delivery + 20_000; c++) {
            long codFee = nile.codFee(c);
            if (c - delivery - nile.vat(delivery) - codFee - nile.vat(codFee) == targetNet) {
                cod = c;
                break;
            }
        }
        if (cod < 0) {
            throw new IllegalStateException("no COD gives net " + targetNet);
        }
        long shipping = cod >= Drafts.FREE_SHIPPING_FROM_MINOR ? 0 : Drafts.SHIPPING_MINOR;
        LocalDate[] p = NILE_PERIODS.get(periodIndex);
        List<LocalDate> businessDays = p[0].datesUntil(p[1].plusDays(1)).filter(cal::isBusinessDay).toList();
        for (int attempt = 0; attempt < 20_000; attempt++) {
            List<Product> pool = new ArrayList<>(catalog.products());
            List<LineDraft> lines = new ArrayList<>();
            long list = 0;
            int grams = catalog.packagingGrams();
            while (list + shipping < cod && !pool.isEmpty() && lines.size() < 6) {
                Product q = pool.remove(r.nextInt(pool.size()));
                if (grams + q.grams() <= 1000) {
                    lines.add(new LineDraft(q, 1));
                    list += q.priceMinor();
                    grams += q.grams();
                }
            }
            long discount = list + shipping - cod;
            if (discount < 0 || discount * 100 > list * 35) {
                continue;
            }
            LocalDate day = businessDays.get(r.nextInt(businessDays.size()));
            LocalDate pickup = cal.addBusinessDays(day, -1);
            OrderDraft o = newOrder(pickup.atTime(7, 0).plusMinutes(r.nextInt(240)), customerIn(r, "Cairo", "Giza"),
                    lines, discount == 0 ? null : "fixed_amount", discount == 0 ? null : "CARE-GOODWILL", 0, discount,
                    false);
            o.providerCode = "NILE";
            o.carrierCode = "NILE";
            if (o.totalMinor() != cod) {
                orders.remove(o);
                continue;
            }
            ShipmentDraft s = scheduleForward(o, r, pickup, 1);
            deliver(s);
            if (fees.lineNet(s) != targetNet) {
                throw new IllegalStateException("equalizer net mismatch");
            }
            s.plantedRole = "NILE_NET_EQUALIZER";
            return s;
        }
        throw new IllegalStateException("no basket for equalizer COD " + cod);
    }

    private void equalizeNileAndCheckBankPlan() {
        SplittableRandom r = rng("equalize");
        for (int guard = 0; guard < 80; guard++) {
            long na = nileNet(NILE_AMBIGUOUS_A);
            long nb = nileNet(NILE_AMBIGUOUS_B);
            int small = na <= nb ? NILE_AMBIGUOUS_A : NILE_AMBIGUOUS_B;
            int large = small == NILE_AMBIGUOUS_A ? NILE_AMBIGUOUS_B : NILE_AMBIGUOUS_A;
            long gap = Math.abs(na - nb);
            if (gap == 0) {
                if (bankPlanHolds()) {
                    return;
                }
                nileTopUp(r, NILE_TRIPLE[1], Long.MAX_VALUE); // break an accidental subset coincidence
                continue;
            }
            if (gap > 200_000) {
                nileTopUp(r, small, gap - 30_000);
            } else if (gap < 30_000) {
                nileTopUp(r, large, Long.MAX_VALUE);
            } else {
                equalizer = nileEqualizer(r, small, gap);
            }
        }
        throw new IllegalStateException("could not satisfy the Nile bank plan");
    }

    long[] nileNets() {
        long[] n = new long[NILE_PERIODS.size()];
        for (int i = 0; i < n.length; i++) {
            n[i] = nileNet(i);
        }
        return n;
    }

    /** The other remittances a PCB/DTB credit could be matched against (Swift Sep and Oct rev2, ShipHub weeks). */
    long[] otherRemittanceNets() {
        List<Long> nets = new ArrayList<>();
        nets.add(periodNet("SWIFT", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30)));
        nets.add(shipments.stream()
                .filter(s -> s.providerCode.equals("SWIFT") && s.finalOn().getMonthValue() == 10 && !dnr.contains(s))
                .mapToLong(fees::lineNet).sum());
        for (LocalDate[] w : SHIPHUB_WEEKS) {
            nets.add(periodNet("SHIPHUB", w[0], w[1]));
        }
        return nets.stream().mapToLong(Long::longValue).toArray();
    }

    static int countSubsets(long[] values, long target, long tolerance) {
        int count = 0;
        for (int mask = 1; mask < (1 << values.length); mask++) {
            long sum = 0;
            for (int i = 0; i < values.length; i++) {
                if ((mask & (1 << i)) != 0) {
                    sum += values[i];
                }
            }
            if (Math.abs(sum - target) <= tolerance) {
                count++;
            }
        }
        return count;
    }

    private boolean bankPlanHolds() {
        long[] nile = nileNets();
        long[] all = new long[nile.length + otherRemittanceNets().length];
        System.arraycopy(nile, 0, all, 0, nile.length);
        System.arraycopy(otherRemittanceNets(), 0, all, nile.length, all.length - nile.length);
        long triple = 0;
        for (int i : NILE_TRIPLE) {
            triple += nile[i];
        }
        long[][] expectations = {
                {triple, 1}, {nile[NILE_AMBIGUOUS_A], 2}, {nile[NILE_ONE_TO_ONE], 1}, {nile[NILE_LEFTOVER], 1}};
        for (long[] e : expectations) {
            if (countSubsets(nile, e[0], 0) != e[1] || countSubsets(nile, e[0], BANK_TOLERANCE_MINOR) != e[1]
                    || countSubsets(all, e[0], 0) != e[1]) {
                return false;
            }
        }
        return nile[NILE_AMBIGUOUS_A] == nile[NILE_AMBIGUOUS_B];
    }

    // =====================================================================================================
    // numbering and freezing

    private void numberOrdersAndShipments() {
        List<OrderDraft> sorted = new ArrayList<>(orders);
        sorted.sort(Comparator.comparing((OrderDraft o) -> o.orderedAt).thenComparingInt(o -> o.creationIndex));
        for (int i = 0; i < sorted.size(); i++) {
            OrderDraft o = sorted.get(i);
            o.number = firstOrderNumber + i;
            o.id = 6_512_340_000_000L + o.number * 3571L;
            o.backfilled = o.referenceOnly && o.forward != null && o.forward.finalOn().getMonthValue() == 10;
        }
        SplittableRandom r = rng("awb");
        Map<String, long[]> counters = new LinkedHashMap<>();
        counters.put("SWIFT", new long[] {40_318_000L + awbOffset + r.nextInt(900), 6});
        counters.put("NILE", new long[] {7_204_100_000L + awbOffset + r.nextInt(9000), 9});
        counters.put("LOTUS", new long[] {513_200_000L + awbOffset + r.nextInt(9000), 4});
        counters.put("CANAL", new long[] {880_410_000L + awbOffset + r.nextInt(9000), 5});
        Map<String, String> prefix = Map.of("SWIFT", "SW", "NILE", "NE", "LOTUS", "LT", "CANAL", "CP");
        List<ShipmentDraft> byPickup = new ArrayList<>(shipments);
        byPickup.sort(Comparator.comparing((ShipmentDraft s) -> s.pickupAt).thenComparingInt(s -> s.creationIndex));
        for (ShipmentDraft s : byPickup) {
            long[] c = counters.get(s.carrierCode);
            c[0] += 1 + r.nextInt((int) c[1]);
            s.awb = prefix.get(s.carrierCode) + c[0];
        }
    }

    private List<Order> freezeOrders() {
        List<OrderDraft> sorted = new ArrayList<>(orders);
        sorted.sort(Comparator.comparingInt(o -> o.number));
        List<Order> out = new ArrayList<>();
        for (OrderDraft o : sorted) {
            long shipping = o.shippingMinor();
            out.add(new Order(o.id, o.number, "#SB" + o.number, o.orderedAt, o.customer.id(),
                    orderLines(o, o.initialLines), o.initialTotalMinor(), orderLines(o, o.lines), o.totalMinor(),
                    o.editedAt, shipping, Amounts.vatInGross(shipping, Drafts.VAT_BP), o.discountCode, o.discountType,
                    o.cancelledAt, o.providerCode, o.referenceOnly, o.backfilled, o.tags, o.note));
        }
        return out;
    }

    private static List<OrderLine> orderLines(OrderDraft o, List<LineDraft> lines) {
        List<OrderLine> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            LineDraft l = lines.get(i);
            Product p = l.product;
            out.add(new OrderLine(15_840_000_000_000L + o.number * 16L + i, p.sku(), p.nameEn(), l.qty, p.priceMinor(),
                    l.discountMinor, l.grossMinor(), l.vatMinor(), p.unitCostMinor(), p.grams()));
        }
        return out;
    }

    private Map<ShipmentDraft, Shipment> freezeShipments() {
        Map<ShipmentDraft, Shipment> out = new IdentityHashMap<>();
        for (ShipmentDraft s : shipments) {
            record Ev(LocalDateTime at, int order, Object payload) {
            }
            List<Ev> events = new ArrayList<>();
            events.add(new Ev(s.pickupAt, 0, "IN_TRANSIT"));
            for (CodChangeDraft c : s.codChanges) {
                events.add(new Ev(c.at, 1, c));
            }
            events.add(new Ev(s.ofdAt, 2, "OUT_FOR_DELIVERY"));
            events.add(new Ev(s.finalAt, 3, s.status));
            events.sort(Comparator.comparing(Ev::at).thenComparingInt(Ev::order));
            List<StatusChange> timeline = new ArrayList<>();
            List<CodChange> changes = new ArrayList<>();
            int seq = 1;
            for (Ev e : events) {
                if (e.payload() instanceof CodChangeDraft c) {
                    changes.add(new CodChange(seq++, c.source, c.oldMinor, c.newMinor, c.at, c.beforeOutForDelivery,
                            c.reason));
                } else {
                    timeline.add(new StatusChange(seq++, (String) e.payload(), e.at()));
                }
            }
            List<ShipmentLine> lines = s.lines.stream().map(l -> new ShipmentLine(l.product.sku(), l.qty,
                    l.deliveredQty, l.grossMinor, l.deliveredGrossMinor(), l.product.unitCostMinor())).toList();
            List<ShipmentLine> returned = s.returnedLines.stream().map(l -> new ShipmentLine(l.product.sku(), l.qty,
                    l.qty, l.grossMinor, l.grossMinor, l.product.unitCostMinor())).toList();
            out.put(s, new Shipment(s.awb, s.order.id, "#SB" + s.order.number, s.providerCode, s.carrierCode, s.kind,
                    s.order.customer.governorate(), s.order.customer.city(), s.zone, s.weightGrams, s.initialCodMinor,
                    s.expectedCodMinor(), changes, s.status, s.returnReason, s.collectedMinor, s.refusalFeeMinor,
                    s.pickupAt, s.ofdAt, s.finalAt, timeline, lines, returned,
                    s.related == null ? null : s.related.awb, s.order.referenceOnly, s.plantedRole));
        }
        return out;
    }

    // =====================================================================================================
    // statements

    private static Comparator<ShipmentDraft> statementOrder() {
        return Comparator.comparing(ShipmentDraft::finalOn).thenComparing(s -> s.awb);
    }

    private List<StatementLine> lines(List<ShipmentDraft> parcels) {
        List<ShipmentDraft> sorted = new ArrayList<>(parcels);
        sorted.sort(statementOrder());
        List<StatementLine> out = new ArrayList<>();
        for (ShipmentDraft s : sorted) {
            out.add(fees.line(s, out.size() + 1));
        }
        return out;
    }

    private List<ShipmentDraft> parcels(String provider, LocalDate from, LocalDate to) {
        return shipments.stream()
                .filter(s -> s.providerCode.equals(provider) && !s.finalOn().isBefore(from) && !s.finalOn().isAfter(to))
                .toList();
    }

    private List<ProviderStatement> buildStatements() {
        List<ProviderStatement> out = new ArrayList<>();
        // Swift monthly CSV: August and September are history files, October and its re-issue are tour samples.
        for (YearMonth m : List.of(YearMonth.of(2026, 8), YearMonth.of(2026, 9))) {
            LocalDate date = m.getMonthValue() == 8 ? SWIFT_AUG_STATEMENT_DATE : SWIFT_SEP_STATEMENT_DATE;
            out.add(new ProviderStatement("SWIFT", swiftRef(m), 1, "SWIFT_CSV",
                    "history/swift-statement-" + m + ".csv", "HISTORY", m.atDay(1), m.atEndOfMonth(), date,
                    lines(parcels("SWIFT", m.atDay(1), m.atEndOfMonth()))));
        }
        YearMonth oct = YearMonth.of(2026, 10);
        List<ShipmentDraft> octParcels = parcels("SWIFT", oct.atDay(1), oct.atEndOfMonth()).stream()
                .filter(s -> !dnr.contains(s)).toList();
        List<StatementLine> rev2 = lines(octParcels);
        List<StatementLine> rev1 = new ArrayList<>();
        Contract swift = contracts.get("SWIFT");
        for (StatementLine l : rev2) {
            if (l.awb().equals(rev2Added.awb)) {
                continue;
            }
            List<Fee> f = new ArrayList<>(l.fees());
            long cod = l.codMinor();
            String role = l.plantedRole();
            if (rev1MissingCodFee.stream().anyMatch(s -> s.awb.equals(l.awb()))) {
                f.removeIf(x -> x.type().equals("COD_COLLECTION"));
            } else if (l.awb().equals(rev1CodTypo.awb)) {
                cod = rev1TypoCodMinor;
                long codFee = swift.codFee(cod);
                f.replaceAll(x -> x.type().equals("COD_COLLECTION") ? new Fee(x.type(), codFee, swift.vat(codFee)) : x);
            }
            rev1.add(new StatementLine(rev1.size() + 1, l.awb(), l.orderRef(), l.carrierCode(), l.kind(), l.status(),
                    l.returnReason(), l.eventDate(), l.zone(), l.weightGrams(), cod, f, role));
        }
        out.add(new ProviderStatement("SWIFT", swiftRef(oct), 1, "SWIFT_CSV", "swift-statement-2026-10.csv",
                "TOUR_SAMPLE", oct.atDay(1), oct.atEndOfMonth(), SWIFT_OCT_STATEMENT_DATE, rev1));
        out.add(new ProviderStatement("SWIFT", swiftRef(oct), 2, "SWIFT_CSV", "swift-statement-2026-10-rev2.csv",
                "TOUR_SAMPLE", oct.atDay(1), oct.atEndOfMonth(), SWIFT_OCT_REV2_DATE, rev2));
        // Nile twice-weekly XLSX
        for (int i = 0; i < NILE_PERIODS.size(); i++) {
            LocalDate[] p = NILE_PERIODS.get(i);
            boolean hard = i == NILE_HARD;
            out.add(new ProviderStatement("NILE", nileRef(p[0]), 1, hard ? "NILE_XLSX_V2" : "NILE_XLSX_V1",
                    "nile-statement-" + p[0] + ".xlsx", hard ? "TOUR_SAMPLE" : "SEED_UPLOAD", p[0], p[1],
                    cal.nextBusinessDay(p[1]), lines(parcels("NILE", p[0], p[1]))));
        }
        // ShipHub weekly XLSX
        for (LocalDate[] w : SHIPHUB_WEEKS) {
            out.add(new ProviderStatement("SHIPHUB", shipHubRef(w[0]), 1, "SHIPHUB_XLSX",
                    "shiphub-statement-" + w[0] + ".xlsx", "SEED_UPLOAD", w[0], w[1], w[1].plusDays(1),
                    lines(parcels("SHIPHUB", w[0], w[1]))));
        }
        return out;
    }

    static String swiftRef(YearMonth m) {
        return "SWF-" + m;
    }

    static String nileRef(LocalDate periodStart) {
        return "NE-" + periodStart.toString().replace("-", "");
    }

    static String shipHubRef(LocalDate weekStart) {
        return "SH-" + weekStart.toString().replace("-", "");
    }

    // =====================================================================================================
    // go-live

    private GoLive buildGoLive(List<ProviderStatement> statements) {
        SplittableRandom r = rng("banks");
        long pcb = 35_000_000L + r.nextLong(30_000_000L);
        long dtb = 6_000_000L + r.nextLong(8_000_000L);
        LocalDate balanceDate = GeneratorConfig.CUT_OVER.minusDays(1);
        List<PendingCodItem> pending = shipments.stream()
                .filter(s -> s.providerCode.equals("SWIFT") && s.finalOn().getMonthValue() == 10
                        && s.finalOn().getYear() == 2026 && s.collectedMinor > 0)
                .sorted(statementOrder())
                .map(s -> new PendingCodItem("1200", "SWIFT", s.awb, "SB" + s.order.number, s.finalOn(),
                        s.collectedMinor))
                .toList();
        ProviderStatement sep = statements.stream()
                .filter(s -> s.statementRef().equals(swiftRef(YearMonth.of(2026, 9)))).findFirst().orElseThrow();
        List<RemittanceInTransitItem> inTransit = List.of(new RemittanceInTransitItem("1210", "SWIFT",
                sep.statementRef(), sep.periodStart(), sep.periodEnd(), sep.statementDate(), sep.netMinor()));
        List<BankBalanceItem> balances = List.of(
                new BankBalanceItem("1110", "PCB-EGP", "Pyramid Commercial Bank (fictional)", balanceDate, pcb),
                new BankBalanceItem("1120", "DTB-EGP", "Delta Trust Bank (fictional)", balanceDate, dtb));
        long cashAtCourier = pending.stream().mapToLong(PendingCodItem::codMinor).sum();
        long remitInTransit = sep.netMinor();
        long totalDebit = pcb + dtb + cashAtCourier + remitInTransit;
        List<TbLine> tb = List.of(
                new TbLine("1110", "PCB current account", pcb, 0),
                new TbLine("1120", "DTB current account", dtb, 0),
                new TbLine("1200", "Cash at courier", cashAtCourier, 0),
                new TbLine("1210", "Remittance in transit", remitInTransit, 0),
                new TbLine("2100", "Provider payable", 0, 0),
                new TbLine("3900", "Opening balance clearing", 0, totalDebit));
        return new GoLive(GeneratorConfig.CUT_OVER, tb, pending, inTransit, balances);
    }

    // =====================================================================================================
    // banks

    private record PlannedLine(LocalDate date, String narration, String reference, long amountMinor, String category,
                               List<String> settles, String role) {
    }

    private List<BankStatement> buildBanks(List<ProviderStatement> statements, GoLive goLive) {
        Map<String, ProviderStatement> byKey = new HashMap<>();
        for (ProviderStatement s : statements) {
            if (s.revision() == (s.statementRef().equals("SWF-2026-10") ? 2 : 1)) {
                byKey.put(s.statementKey(), s);
            }
        }
        List<ProviderStatement> nile = statements.stream().filter(s -> s.providerCode().equals("NILE")).toList();
        long triple = 0;
        List<String> tripleKeys = new ArrayList<>();
        for (int i : NILE_TRIPLE) {
            triple += nile.get(i).netMinor();
            tripleKeys.add(nile.get(i).statementKey());
        }
        ProviderStatement sep = byKey.get("SWIFT:SWF-2026-09");
        ProviderStatement oct = byKey.get("SWIFT:SWF-2026-10");
        String nileNarration = "حوالة واردة - نايل إكسبريس للشحن";
        List<PlannedLine> pcb = List.of(
                new PlannedLine(LocalDate.of(2026, 11, 2), "تحويل وارد من سويفت كورير - تسوية SWF-2026-09",
                        "SWF-2026-09", sep.netMinor(), "REMITTANCE", List.of(sep.statementKey()),
                        "PCB_SWIFT_SEP_EXACT_REF"),
                new PlannedLine(LocalDate.of(2026, 11, 3), "خصم إيجار مخزن العبور عن شهر نوفمبر 2026", null,
                        -4_500_000L, "SYSTEM_OF_RECORD", List.of(), "PCB_RENT_SYSTEM_OF_RECORD"),
                new PlannedLine(LocalDate.of(2026, 11, 12), "تحويل إلى حساب الشركة لدى بنك دلتا ترست XFER-20261112",
                        "XFER-20261112", -15_000_000L, "OWN_TRANSFER", List.of(), "PCB_OWN_TRANSFER_TO_DTB"),
                new PlannedLine(LocalDate.of(2026, 11, 12), "عمولة تحويل XFER-20261112", null, -2_500L,
                        "BANK_CHARGES", List.of(), "PCB_TRANSFER_COMMISSION"),
                new PlannedLine(LocalDate.of(2026, 11, 16), nileNarration, null, triple, "REMITTANCE", tripleKeys,
                        "PCB_NILE_UNIQUE_SUBSET"),
                new PlannedLine(LocalDate.of(2026, 11, 19), "تحويل وارد من سويفت كورير - تسوية SWF-2026-10",
                        "SWF-2026-10", oct.netMinor(), "REMITTANCE", List.of(oct.statementKey()),
                        "PCB_SWIFT_OCT_EXACT_REF"),
                new PlannedLine(LocalDate.of(2026, 11, 24), nileNarration, null,
                        nile.get(NILE_AMBIGUOUS_A).netMinor(), "REMITTANCE",
                        List.of(nile.get(NILE_AMBIGUOUS_A).statementKey(), nile.get(NILE_AMBIGUOUS_B).statementKey()),
                        "PCB_NILE_AMBIGUOUS"),
                new PlannedLine(LocalDate.of(2026, 11, 29), nileNarration, null,
                        nile.get(NILE_ONE_TO_ONE).netMinor(), "REMITTANCE",
                        List.of(nile.get(NILE_ONE_TO_ONE).statementKey()), "PCB_NILE_AMOUNT_AND_DATE"),
                new PlannedLine(LocalDate.of(2026, 11, 30), "حواله وارده - نيل اكسبرس للشحن", null,
                        nile.get(NILE_LEFTOVER).netMinor(), "REMITTANCE",
                        List.of(nile.get(NILE_LEFTOVER).statementKey()), "PCB_NILE_LEFTOVER"),
                new PlannedLine(LocalDate.of(2026, 11, 30), "مصاريف إدارة حساب عن شهر نوفمبر 2026", null, -15_000L,
                        "BANK_CHARGES", List.of(), "PCB_ACCOUNT_FEE"));
        List<ProviderStatement> shipHub = statements.stream().filter(s -> s.providerCode().equals("SHIPHUB")).toList();
        List<PlannedLine> dtb = new ArrayList<>();
        dtb.add(dtbShipHub(shipHub.get(0), LocalDate.of(2026, 11, 10)));
        dtb.add(new PlannedLine(LocalDate.of(2026, 11, 12), "OWN TRANSFER FROM PCB XFER-20261112", "XFER-20261112",
                15_000_000L, "OWN_TRANSFER", List.of(), "DTB_OWN_TRANSFER_FROM_PCB"));
        dtb.add(dtbShipHub(shipHub.get(1), LocalDate.of(2026, 11, 17)));
        dtb.add(dtbShipHub(shipHub.get(2), LocalDate.of(2026, 11, 24)));
        dtb.add(new PlannedLine(LocalDate.of(2026, 11, 30), "ACCOUNT MAINTENANCE FEE NOV 2026", null, -5_000L,
                "BANK_CHARGES", List.of(), "DTB_ACCOUNT_FEE"));
        LocalDate from = GeneratorConfig.CUT_OVER;
        LocalDate to = GeneratorConfig.MONTH_END;
        LocalDate balanceDate = from.minusDays(1);
        return List.of(
                bankStatement("PCB-EGP", "1110", "Pyramid Commercial Bank (fictional)", "بنك الهرم التجاري (بنك وهمي)",
                        "1002-3344-5566-01", "PCB-2026-11", "PCB_XLSX", "pcb-statement-2026-11.xlsx", "TOUR_SAMPLE",
                        from, to, balanceDate, goLive.bankBalances().get(0).balanceMinor(), pcb),
                bankStatement("DTB-EGP", "1120", "Delta Trust Bank (fictional)", "بنك دلتا ترست (بنك وهمي)",
                        "1002003004", "DTB-2026-11", "MT940", "dtb-statement-2026-11.mt940", "SEED_UPLOAD", from, to,
                        balanceDate, goLive.bankBalances().get(1).balanceMinor(), dtb));
    }

    private static PlannedLine dtbShipHub(ProviderStatement s, LocalDate date) {
        return new PlannedLine(date, "SHIPHUB EGYPT SETTLEMENT " + s.statementRef(), s.statementRef(), s.netMinor(),
                "REMITTANCE", List.of(s.statementKey()), "DTB_SHIPHUB_EXACT_REF");
    }

    private static BankStatement bankStatement(String account, String ledger, String nameEn, String nameAr,
                                               String number, String ref, String format, String file, String role,
                                               LocalDate from, LocalDate to, LocalDate openingDate, long opening,
                                               List<PlannedLine> planned) {
        List<BankLine> lines = new ArrayList<>();
        long balance = opening;
        for (PlannedLine p : planned) {
            balance += p.amountMinor();
            lines.add(new BankLine(lines.size() + 1, p.date(), p.date(), p.narration(), p.reference(), p.amountMinor(),
                    balance, p.category(), p.settles(), p.role()));
        }
        return new BankStatement(account, ledger, nameEn, nameAr, number, ref, format, file, role, from, to,
                openingDate, opening, balance, lines);
    }

    // =====================================================================================================
    // claim response

    private List<ClaimResponseLine> buildClaimResponse() {
        Contract swift = contracts.get("SWIFT");
        List<ShipmentDraft> sorted = new ArrayList<>(dnr);
        sorted.sort(Comparator.comparing(s -> s.awb));
        List<ClaimResponseLine> out = new ArrayList<>();
        for (ShipmentDraft s : sorted) {
            long claimable = swift.claimable("DELIVERED_NOT_REMITTED", s.collectedMinor);
            boolean rejected = s == dnrCapped;
            out.add(new ClaimResponseLine("SWC-2026-1187", s.awb, rejected ? "REJECTED" : "ACCEPTED",
                    rejected ? "RTS-CONFIRMED" : "REMITTANCE-MISSED", claimable, rejected ? 0 : s.collectedMinor,
                    GeneratorConfig.BUSINESS_DATE));
        }
        return out;
    }

    // =====================================================================================================
    // accessors for PlantedCases

    FeeEngine fees() {
        return fees;
    }

    Map<String, Contract> contracts() {
        return contracts;
    }

    List<ShipmentDraft> shipmentDrafts() {
        return shipments;
    }

    int variant() {
        return variant;
    }
}
