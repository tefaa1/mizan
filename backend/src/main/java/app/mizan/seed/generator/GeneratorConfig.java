package app.mizan.seed.generator;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

/**
 * Parameters of the generated Sahra Botanicals world (docs/spec/generator.md, section 1).
 *
 * <p>The default configuration is the R1 demo seed. {@link #heldOut()} is the frozen held-out configuration for
 * R3 evals: it derives a different random seed and moves every planted case to a different position (other AWBs,
 * other days, other statement for the expiring overcharge), while keeping every business-day fact the tests assert.
 *
 * @param seed                  base random seed (default 20261101)
 * @param heldOut               true for the held-out evaluation world
 * @param novemberOrders        background November orders before planting and equalization (about 900 in total)
 * @param historyOrdersByMonth  Swift-only order volume of the history months (August to October 2026)
 * @param novemberProviderShare November share of orders per provider code (SWIFT, NILE, SHIPHUB), in percent
 */
public record GeneratorConfig(
        long seed,
        boolean heldOut,
        int novemberOrders,
        Map<YearMonth, Integer> historyOrdersByMonth,
        Map<String, Integer> novemberProviderShare) {

    public static final long DEFAULT_SEED = 20261101L;
    /** Mixed into the seed of the held-out world so it never shares a random stream with the demo world. */
    static final long HELD_OUT_SALT = 0x6D697A616E48L; // "mizanH"

    public static final LocalDate HISTORY_START = LocalDate.of(2026, 8, 1);
    public static final LocalDate CUT_OVER = LocalDate.of(2026, 11, 1);
    public static final LocalDate MONTH_END = LocalDate.of(2026, 11, 30);
    /** Business date of the seed: two business days after the last seeded month (SPEC 6.1). */
    public static final LocalDate BUSINESS_DATE = LocalDate.of(2026, 12, 2);
    public static final String ENTITY_CODE = "EG01";
    public static final String CURRENCY = "EGP";

    public GeneratorConfig {
        historyOrdersByMonth = Map.copyOf(historyOrdersByMonth);
        novemberProviderShare = Map.copyOf(novemberProviderShare);
        int total = novemberProviderShare.values().stream().mapToInt(Integer::intValue).sum();
        if (total != 100) {
            throw new IllegalArgumentException("provider shares must sum to 100, got " + total);
        }
        if (novemberOrders < 300) {
            throw new IllegalArgumentException("novemberOrders must be at least 300 so every statement has lines");
        }
    }

    /** The R1 demo world (SPEC 6.1): seed 20261101, about 900 November orders, Swift 35 / Nile 40 / ShipHub 25. */
    public static GeneratorConfig defaults() {
        return new GeneratorConfig(DEFAULT_SEED, false, 880,
                Map.of(YearMonth.of(2026, 8), 160, YearMonth.of(2026, 9), 170, YearMonth.of(2026, 10), 175),
                Map.of("SWIFT", 35, "NILE", 40, "SHIPHUB", 25));
    }

    /** The frozen held-out world for R3 evals: same volumes and story, other seed, other planted positions. */
    public static GeneratorConfig heldOutDefaults() {
        GeneratorConfig d = defaults();
        return new GeneratorConfig(d.seed(), true, d.novemberOrders(), d.historyOrdersByMonth(), d.novemberProviderShare());
    }

    /** Seed of the detector evaluation world (r3.md 8.4), used by no other configuration. */
    public static final long DETECTOR_SEED = 20270117L;

    /**
     * The held-out world of the detector metrics (r3.md 8.4): its own seed and more November parcels than the demo;
     * {@link DetectorPack} plants its anomalies. Owned by the generator lane, never by the detector authors.
     */
    public static GeneratorConfig detectorHeldOut() {
        GeneratorConfig d = defaults();
        return new GeneratorConfig(DETECTOR_SEED, true, 1500, d.historyOrdersByMonth(), d.novemberProviderShare());
    }

    /** Orders of the month-end rush (r3.md 9.2). */
    public enum RushProfile {
        /** A demo sandbox. */
        TOUR(600),
        /** The benchmark tenant. */
        SCALE(20_000);

        private final int orders;

        RushProfile(int orders) {
            this.orders = orders;
        }

        public int orders() {
            return orders;
        }
    }

    /** The month-end rush pack: new orders of 1-2 December and Delta Trust Bank's statement of those days. */
    public static RushPack rush(RushProfile profile) {
        return RushPack.build(profile);
    }

    public GeneratorConfig withHeldOut(boolean value) {
        return new GeneratorConfig(seed, value, novemberOrders, historyOrdersByMonth, novemberProviderShare);
    }

    /** The seed the random streams actually use. */
    public long effectiveSeed() {
        return heldOut ? Long.reverse(seed) ^ HELD_OUT_SALT : seed;
    }

    /** 0 for the demo world, 1 for the held-out world: selects the planted-case positions. */
    public int variant() {
        return heldOut ? 1 : 0;
    }

    public List<YearMonth> historyMonths() {
        return historyOrdersByMonth.keySet().stream().sorted().toList();
    }
}
