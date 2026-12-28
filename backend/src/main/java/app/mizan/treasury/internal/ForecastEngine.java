package app.mizan.treasury.internal;

import app.mizan.platform.calendar.CalendarRules;
import app.mizan.treasury.internal.ForecastJson.Band;
import app.mizan.treasury.internal.ForecastJson.Inflows;
import app.mizan.treasury.internal.ForecastJson.OutflowCategory;
import app.mizan.treasury.internal.ForecastJson.Outflows;
import app.mizan.treasury.internal.ForecastJson.ProviderInflow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The 13-week forecast (r2c 5.5), pure Java: open items times empirical lag distributions (Monte Carlo with a seeded
 * {@link SplittableRandom}), deterministic outflows, P10/P50/P90 bands by nearest rank. Same inputs and seed give the
 * same result. Lags are business days of the entity calendar.
 */
public final class ForecastEngine {

    public static final String D2S = "DELIVERY_TO_STATEMENT";
    public static final String S2B = "STATEMENT_TO_BANK";
    public static final String P2B = "PAYOUT_TO_BANK";
    public static final int WEEKS = 13;
    public static final int MAX_ITEMS = 5000;

    /** One forecast week: week 1 = asOf .. the next Saturday, weeks 2..13 Sunday..Saturday (fn_forecast_weeks). */
    public record WeekSpan(int week, LocalDate start, LocalDate end) {
    }

    /**
     * An open item of the cash pipeline. {@code amountMinor} is signed (debit positive: cash to come; credit items such
     * as PROVIDER_AP reduce the provider's payout). {@code providerKind} is the contract kind (COURIER, PLATFORM_WALLET,
     * GATEWAY, MARKETPLACE, ...), null when unknown.
     */
    public record OpenItem(String key, String prefix, UUID providerPartyId, String providerCode, String providerKind,
            long amountMinor, LocalDate openedOn) {
    }

    /** Lag samples in business days (sorted ascending) of one provider and hop; source HISTORY, CONTRACT or DEFAULT. */
    public record LagModel(UUID providerPartyId, String hop, String source, int[] samples) {

        public int p(int tenths) {
            return samples[rank(tenths, samples.length)];
        }
    }

    /** Payout schedule of a provider (contract): payout weekdays (empty = every business day), reserve hold. */
    public record Schedule(UUID providerPartyId, String payoutCycle, Set<DayOfWeek> payoutDays, int reserveHoldWeeks) {
    }

    /** A scheduled outflow (deterministic). {@code source} EXPECTATION (published view row) or ESTIMATE (treasury). */
    public record Outflow(String key, String category, LocalDate dueDate, long amountMinor, String reference,
            String source) {
    }

    /** The PROVIDER_DELAY scenario: every cash date of the provider's items moves by {@code delayBusinessDays}. */
    public record Scenario(UUID providerPartyId, int delayBusinessDays) {
    }

    public record Inputs(LocalDate asOf, CalendarRules calendar, long seed, int simulations, long openingMinor,
            List<OpenItem> items, Map<String, LagModel> lags, Map<UUID, Schedule> schedules, List<Outflow> outflows,
            Scenario scenario) {
    }

    public record Result(List<ForecastJson.Week> weeks, List<ForecastJson.Item> items, int itemCount, int overdueCount,
            long overdueMinor, int beyondHorizonCount) {
    }

    private ForecastEngine() {
    }

    /** Key of {@link Inputs#lags()}. */
    public static String lagKey(UUID provider, String hop) {
        return provider + "|" + hop;
    }

    /** Java twin of {@code treasury.fn_forecast_weeks}. */
    public static List<WeekSpan> weeks(LocalDate asOf) {
        int toSaturday = (DayOfWeek.SATURDAY.getValue() - asOf.getDayOfWeek().getValue() + 7) % 7;
        LocalDate sat1 = asOf.plusDays(toSaturday);
        List<WeekSpan> weeks = new ArrayList<>(WEEKS);
        weeks.add(new WeekSpan(1, asOf, sat1));
        for (int w = 2; w <= WEEKS; w++) {
            weeks.add(new WeekSpan(w, sat1.plusDays(1 + (w - 2) * 7L), sat1.plusDays((w - 1) * 7L)));
        }
        return weeks;
    }

    /** Nearest rank, 1-based {@code ceil(p x n)}, returned 0-based; {@code tenths} = p x 10. */
    public static int rank(int tenths, int n) {
        int r = (tenths * n + 9) / 10;
        return Math.max(0, Math.min(n - 1, r - 1));
    }

    /** P10/P50/P90 of the values (sorted in place). */
    static Band band(long[] values) {
        Arrays.sort(values);
        int n = values.length;
        return new Band(values[rank(1, n)], values[rank(5, n)], values[rank(9, n)]);
    }

    static long mean(long[] values) {
        long sum = 0;
        for (long v : values) {
            sum += v;
        }
        return BigDecimal.valueOf(sum).divide(BigDecimal.valueOf(values.length), 0, RoundingMode.HALF_UP).longValue();
    }

    /** Inflow category of a provider kind (r2c 3.6). */
    public static String category(String providerKind) {
        if (providerKind == null) {
            return "COURIER_REMITTANCE";
        }
        return switch (providerKind) {
            case "PLATFORM_WALLET" -> "PLATFORM_PAYOUT";
            case "GATEWAY" -> "GATEWAY_PAYOUT";
            case "MARKETPLACE" -> "MARKETPLACE_PAYOUT";
            default -> "COURIER_REMITTANCE";
        };
    }

    public static Result run(Inputs in) {
        List<WeekSpan> spans = weeks(in.asOf());
        LocalDate horizonEnd = spans.getLast().end();
        int n = in.simulations();
        Days days = new Days(in.calendar(), in.asOf());
        SplittableRandom random = new SplittableRandom(in.seed());

        long[][] inflow = new long[WEEKS][n];
        Map<UUID, long[][]> byProvider = new LinkedHashMap<>();
        Map<UUID, OpenItem> providerOf = new LinkedHashMap<>();
        List<OpenItem> items = new ArrayList<>(in.items());
        items.sort(Comparator.comparing(OpenItem::key));

        List<ForecastJson.Item> lines = new ArrayList<>();
        int overdueCount = 0;
        long overdueMinor = 0;
        int beyond = 0;
        int[] offsets = new int[n];
        for (OpenItem item : items) {
            int age = item.openedOn() == null ? 0 : Math.max(0, days.between(item.openedOn(), in.asOf()));
            Plan plan = plan(in, item, age);
            String category = category(item.providerKind());
            if (plan == null) {
                overdueCount++;
                overdueMinor += item.amountMinor();
                lines.add(new ForecastJson.Item("OPEN_ITEM", item.key(), category, item.providerPartyId(),
                        item.providerCode(), item.amountMinor(), age, null, null, null, null, true, null));
                continue;
            }
            long[][] provider = item.providerPartyId() == null ? null
                    : byProvider.computeIfAbsent(item.providerPartyId(), k -> new long[WEEKS][n]);
            if (item.providerPartyId() != null) {
                providerOf.putIfAbsent(item.providerPartyId(), item);
            }
            int delay = in.scenario() != null && item.providerPartyId() != null
                    && item.providerPartyId().equals(in.scenario().providerPartyId())
                    ? in.scenario().delayBusinessDays() : 0;
            for (int s = 0; s < n; s++) {
                LocalDate cash = plan.draw(days, random);
                if (delay > 0) {
                    cash = days.add(cash, delay);
                }
                if (!cash.isAfter(in.asOf())) {
                    cash = in.asOf();
                }
                int offset = (int) ChronoUnit.DAYS.between(in.asOf(), cash);
                offsets[s] = offset;
                int week = weekOf(spans, cash);
                if (week > 0) {
                    inflow[week - 1][s] += item.amountMinor();
                    if (provider != null) {
                        provider[week - 1][s] += item.amountMinor();
                    }
                }
            }
            Arrays.sort(offsets);
            LocalDate p10 = in.asOf().plusDays(offsets[rank(1, n)]);
            LocalDate p50 = in.asOf().plusDays(offsets[rank(5, n)]);
            LocalDate p90 = in.asOf().plusDays(offsets[rank(9, n)]);
            int p50Week = weekOf(spans, p50);
            if (p50Week == 0) {
                beyond++;
            }
            lines.add(new ForecastJson.Item("OPEN_ITEM", item.key(), category, item.providerPartyId(),
                    item.providerCode(), item.amountMinor(), age, p10, p50, p90, p50Week == 0 ? null : p50Week, false,
                    null));
        }

        // outflows: deterministic, identical in every simulation
        long[] outTotal = new long[WEEKS];
        List<Map<String, long[]>> outByCategory = new ArrayList<>();
        for (int w = 0; w < WEEKS; w++) {
            outByCategory.add(new TreeMap<>());
        }
        List<Outflow> outflows = new ArrayList<>(in.outflows());
        outflows.sort(Comparator.comparing(Outflow::dueDate).thenComparing(Outflow::key));
        for (Outflow out : outflows) {
            if (out.amountMinor() <= 0 || out.dueDate().isAfter(horizonEnd)) {
                continue;
            }
            int week = out.dueDate().isBefore(in.asOf()) ? 1 : weekOf(spans, out.dueDate());
            outTotal[week - 1] += out.amountMinor();
            long[] c = outByCategory.get(week - 1).computeIfAbsent(out.category(), k -> new long[2]);
            c[0] += out.amountMinor();
            c[1]++;
            LocalDate date = out.dueDate().isBefore(in.asOf()) ? in.asOf() : out.dueDate();
            lines.add(new ForecastJson.Item(out.source(), out.key(), out.category(), null, null, -out.amountMinor(),
                    null, date, date, date, week, false, out.reference()));
        }

        // bands
        List<ForecastJson.Week> weeks = new ArrayList<>(WEEKS);
        long[] closing = new long[n];
        Arrays.fill(closing, in.openingMinor());
        for (int w = 0; w < WEEKS; w++) {
            long[] net = new long[n];
            for (int s = 0; s < n; s++) {
                net[s] = inflow[w][s] - outTotal[w];
                closing[s] += net[s];
            }
            List<ProviderInflow> providers = new ArrayList<>();
            for (Map.Entry<UUID, long[][]> e : byProvider.entrySet()) {
                long[] values = e.getValue()[w].clone();
                long mean = mean(values);
                Band b = band(values);
                OpenItem sample = providerOf.get(e.getKey());
                providers.add(new ProviderInflow(e.getKey(), sample.providerCode(), category(sample.providerKind()),
                        b.p10Minor(), b.p50Minor(), b.p90Minor(), mean));
            }
            providers.sort(Comparator.comparing(p -> p.providerCode() == null ? "" : p.providerCode()));
            long[] in0 = inflow[w].clone();
            long inMean = mean(in0);
            Band inBand = band(in0);
            List<OutflowCategory> categories = new ArrayList<>();
            outByCategory.get(w).forEach((k, v) -> categories.add(new OutflowCategory(k, v[0], (int) v[1])));
            WeekSpan span = spans.get(w);
            weeks.add(new ForecastJson.Week(span.week(), span.start(), span.end(),
                    new Inflows(inBand.p10Minor(), inBand.p50Minor(), inBand.p90Minor(), inMean, providers),
                    new Outflows(outTotal[w], categories), band(net), band(closing.clone())));
        }

        int itemCount = lines.size();
        lines.sort(Comparator.comparingLong((ForecastJson.Item i) -> -Math.abs(i.amountMinor()))
                .thenComparing(ForecastJson.Item::key));
        List<ForecastJson.Item> kept = lines.size() > MAX_ITEMS ? List.copyOf(lines.subList(0, MAX_ITEMS)) : lines;
        return new Result(weeks, kept, itemCount, overdueCount, overdueMinor, beyond);
    }

    static int weekOf(List<WeekSpan> spans, LocalDate date) {
        if (date.isBefore(spans.getFirst().start()) || date.isAfter(spans.getLast().end())) {
            return 0;
        }
        for (WeekSpan span : spans) {
            if (!date.isAfter(span.end())) {
                return span.week();
            }
        }
        return 0;
    }

    /** How one item's cash date is drawn; null = OVERDUE (no lag sample longer than its age). */
    @FunctionalInterface
    interface Plan {
        LocalDate draw(Days days, SplittableRandom random);
    }

    static LagModel lag(Inputs in, UUID provider, String hop) {
        LagModel model = provider == null ? null : in.lags().get(lagKey(provider, hop));
        if (model != null && model.samples().length > 0) {
            return model;
        }
        return defaultLag(provider, hop);
    }

    /** Lags when neither history nor a contract exists: 3..5 BD to a statement, 1..2 BD to the bank. */
    public static LagModel defaultLag(UUID provider, String hop) {
        int[] samples = switch (hop) {
            case D2S -> new int[] {3, 4, 5};
            case S2B -> new int[] {1, 2};
            default -> new int[] {1};
        };
        return new LagModel(provider, hop, "DEFAULT", samples);
    }

    /** Index of the first sample greater than {@code age}, or -1 when none (conditional draw). */
    static int firstAbove(int[] samples, int age) {
        for (int i = 0; i < samples.length; i++) {
            if (samples[i] > age) {
                return i;
            }
        }
        return -1;
    }

    static int pick(int[] samples, int from, SplittableRandom random) {
        return samples[from + random.nextInt(samples.length - from)];
    }

    static Plan plan(Inputs in, OpenItem item, int age) {
        UUID provider = item.providerPartyId();
        Schedule schedule = provider == null ? null : in.schedules().get(provider);
        LocalDate asOf = in.asOf();
        LocalDate opened = item.openedOn() == null ? asOf : item.openedOn();
        int[] bank = lag(in, provider, P2B).samples();
        switch (item.prefix()) {
            case "SHIPMENT" -> {
                int[] d1 = lag(in, provider, D2S).samples();
                int from = firstAbove(d1, age);
                if (from < 0) {
                    return null;
                }
                if ("PLATFORM_WALLET".equals(item.providerKind())) {
                    return (days, r) -> {
                        LocalDate credit = days.add(opened, pick(d1, from, r));
                        return days.add(nextPayout(days, schedule, credit), pick(bank, 0, r));
                    };
                }
                int[] d2 = lag(in, provider, S2B).samples();
                return (days, r) -> days.add(days.add(opened, pick(d1, from, r)), pick(d2, 0, r));
            }
            case "REMIT", "PAYOUT" -> {
                int[] d = lag(in, provider, item.prefix().equals("REMIT") ? S2B : P2B).samples();
                int from = firstAbove(d, age);
                if (from < 0) {
                    return null;
                }
                return (days, r) -> days.add(opened, pick(d, from, r));
            }
            case "WALLET", "PROVIDER_AP" -> {
                return (days, r) -> days.add(nextPayout(days, schedule, asOf), pick(bank, 0, r));
            }
            case "PSPTX" -> {
                LocalDate cycleEnd = opened.plusDays((DayOfWeek.SATURDAY.getValue() - opened.getDayOfWeek().getValue()
                        + 7) % 7);
                return (days, r) -> {
                    LocalDate payout = nextPayout(days, schedule, cycleEnd);
                    if (!payout.isAfter(asOf)) {
                        payout = days.add(asOf, 1);
                    }
                    return days.add(payout, pick(bank, 0, r));
                };
            }
            case "RESERVE" -> {
                int hold = schedule == null || schedule.reserveHoldWeeks() <= 0 ? 4 : schedule.reserveHoldWeeks();
                LocalDate release = opened.plusWeeks(hold);
                LocalDate base = release.isBefore(asOf) ? asOf : release;
                return (days, r) -> days.add(nextPayout(days, schedule, base), pick(bank, 0, r));
            }
            default -> {
                return (days, r) -> days.add(asOf, 1);
            }
        }
    }

    /** The first contract payout day after {@code date} that is a business day (no payout days: next business day). */
    static LocalDate nextPayout(Days days, Schedule schedule, LocalDate date) {
        if (schedule == null || schedule.payoutDays().isEmpty()) {
            return days.add(date, 1);
        }
        LocalDate d = date.plusDays(1);
        for (int i = 0; i < 14; i++) {
            if (schedule.payoutDays().contains(d.getDayOfWeek())) {
                return days.calendar.isBusinessDay(d) ? d : days.add(d, 1);
            }
            d = d.plusDays(1);
        }
        return days.add(date, 1);
    }

    /** Business-day arithmetic over a precomputed index around {@code asOf} (falls back to the calendar outside). */
    static final class Days {

        private static final int BEFORE = 800;
        private static final int AFTER = 400;
        final CalendarRules calendar;
        private final LocalDate origin;
        private final int[] cumulative; // business days in (origin, origin + i]
        private final int[] businessOffsets; // offsets of the business days, in order

        Days(CalendarRules calendar, LocalDate asOf) {
            this.calendar = calendar;
            this.origin = asOf.minusDays(BEFORE);
            int size = BEFORE + AFTER;
            cumulative = new int[size];
            int[] business = new int[size];
            int count = 0;
            for (int i = 1; i < size; i++) {
                if (calendar.isBusinessDay(origin.plusDays(i))) {
                    business[count++] = i;
                }
                cumulative[i] = count;
            }
            businessOffsets = Arrays.copyOf(business, count);
        }

        LocalDate add(LocalDate date, int n) {
            if (n == 0) {
                return date;
            }
            long offset = ChronoUnit.DAYS.between(origin, date);
            if (n > 0 && offset >= 0 && offset < cumulative.length) {
                int index = cumulative[(int) offset] + n - 1;
                if (index < businessOffsets.length) {
                    return origin.plusDays(businessOffsets[index]);
                }
            }
            return calendar.addBusinessDays(date, n);
        }

        int between(LocalDate from, LocalDate to) {
            long a = ChronoUnit.DAYS.between(origin, from);
            long b = ChronoUnit.DAYS.between(origin, to);
            if (a >= 0 && b >= 0 && a < cumulative.length && b < cumulative.length) {
                return cumulative[(int) b] - cumulative[(int) a];
            }
            return calendar.businessDaysBetween(from, to);
        }
    }
}
