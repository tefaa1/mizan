package app.mizan.treasury;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.platform.calendar.CalendarRules;
import app.mizan.treasury.internal.ForecastEngine;
import app.mizan.treasury.internal.ForecastEngine.LagModel;
import app.mizan.treasury.internal.ForecastEngine.OpenItem;
import app.mizan.treasury.internal.ForecastEngine.Outflow;
import app.mizan.treasury.internal.ForecastJson;
import app.mizan.treasury.internal.ForecastService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** r2c 12.1/12.2: the pure forecast engine (no Spring, no database). */
class ForecastEngineTest {

    static final LocalDate AS_OF = LocalDate.of(2026, 12, 2); // a Wednesday
    static final CalendarRules EG = CalendarRules.of(UUID.randomUUID(), "EG", List.of(5, 6), Set.of()); // Fri, Sat
    static final UUID NILE = UUID.fromString("00000000-0000-0000-0000-00000000a001");
    static final UUID SWIFT = UUID.fromString("00000000-0000-0000-0000-00000000a002");

    static Map<String, LagModel> lags(int[] d2s, int[] s2b) {
        Map<String, LagModel> lags = new HashMap<>();
        for (UUID p : List.of(NILE, SWIFT)) {
            lags.put(ForecastEngine.lagKey(p, ForecastEngine.D2S), new LagModel(p, ForecastEngine.D2S, "HISTORY", d2s));
            lags.put(ForecastEngine.lagKey(p, ForecastEngine.S2B), new LagModel(p, ForecastEngine.S2B, "HISTORY", s2b));
        }
        return lags;
    }

    static ForecastEngine.Inputs inputs(List<OpenItem> items, List<Outflow> outflows, ForecastEngine.Scenario scenario,
            long seed) {
        return new ForecastEngine.Inputs(AS_OF, EG, seed, 2000, 1_000_000, items,
                lags(new int[] {2, 3, 4, 5, 6, 7}, new int[] {1, 2}), Map.of(), outflows, scenario);
    }

    static List<OpenItem> shipments(int count) {
        List<OpenItem> items = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            UUID provider = i % 2 == 0 ? NILE : SWIFT;
            items.add(new OpenItem("SHIPMENT:AWB%04d".formatted(i), "SHIPMENT", provider, i % 2 == 0 ? "NILE" : "SWIFT",
                    "COURIER", 10_000 + i * 100L, AS_OF.minusDays(i % 4)));
        }
        return items;
    }

    @Test
    void weeksAreTheJavaTwinOfFnForecastWeeks() {
        List<ForecastEngine.WeekSpan> weeks = ForecastEngine.weeks(AS_OF);
        assertThat(weeks).hasSize(13);
        assertThat(weeks.get(0)).isEqualTo(new ForecastEngine.WeekSpan(1, AS_OF, LocalDate.of(2026, 12, 5)));
        assertThat(weeks.get(1)).isEqualTo(new ForecastEngine.WeekSpan(2, LocalDate.of(2026, 12, 6),
                LocalDate.of(2026, 12, 12)));
        assertThat(weeks.get(12).end()).isEqualTo(LocalDate.of(2027, 2, 27));
        LocalDate saturday = LocalDate.of(2026, 12, 5);
        assertThat(ForecastEngine.weeks(saturday).getFirst()).isEqualTo(new ForecastEngine.WeekSpan(1, saturday, saturday));
        assertThat(ForecastEngine.weeks(saturday).get(1).start()).isEqualTo(LocalDate.of(2026, 12, 6));
    }

    @Test
    void nearestRankPercentiles() {
        assertThat(ForecastEngine.rank(1, 10)).isEqualTo(0);
        assertThat(ForecastEngine.rank(5, 10)).isEqualTo(4);
        assertThat(ForecastEngine.rank(9, 10)).isEqualTo(8);
        assertThat(ForecastEngine.rank(1, 2000)).isEqualTo(199);
        assertThat(ForecastEngine.rank(5, 2000)).isEqualTo(999);
        assertThat(ForecastEngine.rank(5, 1)).isEqualTo(0);
        LagModel model = new LagModel(NILE, ForecastEngine.D2S, "HISTORY", new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10});
        assertThat(List.of(model.p(1), model.p(5), model.p(9))).containsExactly(1, 5, 9);
    }

    @Test
    void sameInputsAndSeedGiveTheSameResult() {
        ForecastEngine.Result a = ForecastEngine.run(inputs(shipments(40), List.of(), null, 42));
        ForecastEngine.Result b = ForecastEngine.run(inputs(shipments(40), List.of(), null, 42));
        assertThat(a).isEqualTo(b);
        ForecastEngine.Result c = ForecastEngine.run(inputs(shipments(40), List.of(), null, 43));
        assertThat(c.weeks()).isNotEqualTo(a.weeks());
    }

    @Test
    void conditionalDrawsNeverLandOnOrBeforeAsOfAndOldItemsAreOverdue() {
        List<OpenItem> items = new ArrayList<>(shipments(10));
        items.add(new OpenItem("SHIPMENT:OLD", "SHIPMENT", NILE, "NILE", "COURIER", 99_999, AS_OF.minusDays(30)));
        ForecastEngine.Result result = ForecastEngine.run(inputs(items, List.of(), null, 7));
        assertThat(result.overdueCount()).isEqualTo(1);
        assertThat(result.overdueMinor()).isEqualTo(99_999);
        for (ForecastJson.Item item : result.items()) {
            if (item.overdue()) {
                assertThat(item.key()).isEqualTo("SHIPMENT:OLD");
                continue;
            }
            assertThat(item.p10Date()).isAfter(AS_OF);
            assertThat(item.p10Date()).isBeforeOrEqualTo(item.p50Date());
            assertThat(item.p50Date()).isBeforeOrEqualTo(item.p90Date());
        }
        long inflow = result.weeks().stream().mapToLong(w -> w.inflows().meanMinor()).sum();
        long open = shipments(10).stream().mapToLong(OpenItem::amountMinor).sum();
        assertThat(Math.abs(inflow - open)).isLessThanOrEqualTo(13);
    }

    @Test
    void outflowsAreBucketedByDueDate() {
        List<Outflow> outflows = List.of(
                new Outflow("PAYROLL:EG01:2026-11", "PAYROLL", LocalDate.of(2026, 12, 3), 500_000, "PAYROLL:2026-11",
                        "EXPECTATION"),
                new Outflow("BILL:x", "SUPPLIER_BILL", LocalDate.of(2026, 11, 20), 70_000, "BILL:x", "EXPECTATION"),
                new Outflow("VAT:EG01:2026-11", "VAT", LocalDate.of(2026, 12, 31), 120_000, "TAX:2026-11", "ESTIMATE"),
                new Outflow("BILL:late", "SUPPLIER_BILL", LocalDate.of(2027, 6, 1), 1, "BILL:late", "EXPECTATION"));
        ForecastEngine.Result result = ForecastEngine.run(inputs(List.of(), outflows, null, 1));
        ForecastJson.Week week1 = result.weeks().getFirst();
        assertThat(week1.outflows().totalMinor()).isEqualTo(570_000);
        assertThat(week1.outflows().byCategory()).extracting(ForecastJson.OutflowCategory::category)
                .containsExactly("PAYROLL", "SUPPLIER_BILL");
        assertThat(result.weeks().get(4).outflows().byCategory()).extracting(ForecastJson.OutflowCategory::category)
                .containsExactly("VAT");
        assertThat(result.weeks().get(12).closing().p50Minor()).isEqualTo(1_000_000 - 690_000);
    }

    @Test
    void providerDelayMovesInflowsLater() {
        List<OpenItem> items = shipments(60);
        long seed = ForecastService.seed(UUID.randomUUID(), AS_OF, "LIVE", ForecastService.scenarioJson(NILE, 5));
        ForecastEngine.Result base = ForecastEngine.run(inputs(items, List.of(), null, seed));
        ForecastEngine.Result varied = ForecastEngine.run(inputs(items, List.of(),
                new ForecastEngine.Scenario(NILE, 5), seed));
        assertThat(nile(varied, 2)).isLessThan(nile(base, 2));
        assertThat(nile(varied, 3)).isGreaterThan(nile(base, 3));
        assertThat(swift(varied, 2)).isEqualTo(swift(base, 2));
    }

    static long nile(ForecastEngine.Result r, int week) {
        return provider(r, week, "NILE");
    }

    static long swift(ForecastEngine.Result r, int week) {
        return provider(r, week, "SWIFT");
    }

    static long provider(ForecastEngine.Result r, int week, String code) {
        return r.weeks().get(week - 1).inflows().byProvider().stream().filter(p -> code.equals(p.providerCode()))
                .mapToLong(ForecastJson.ProviderInflow::p50Minor).findFirst().orElse(0);
    }

    @Test
    void bandsAreOrderedForRandomInputs() {
        Random random = new Random(20261202L);
        for (int run = 0; run < 25; run++) {
            long seed = random.nextLong();
            List<OpenItem> items = new ArrayList<>();
            int n = 1 + random.nextInt(30);
            for (int i = 0; i < n; i++) {
                items.add(new OpenItem("SHIPMENT:R%03d".formatted(i), random.nextBoolean() ? "SHIPMENT" : "REMIT",
                        random.nextBoolean() ? NILE : SWIFT, "P", "COURIER", 1 + random.nextInt(1_000_000),
                        AS_OF.minusDays(random.nextInt(6))));
            }
            ForecastEngine.Result result = ForecastEngine.run(inputs(items, List.of(), null, seed));
            for (ForecastJson.Week w : result.weeks()) {
                assertThat(w.inflows().p10Minor()).as("seed %d", seed).isLessThanOrEqualTo(w.inflows().p50Minor());
                assertThat(w.inflows().p50Minor()).as("seed %d", seed).isLessThanOrEqualTo(w.inflows().p90Minor());
                assertThat(w.net().p10Minor()).isLessThanOrEqualTo(w.net().p50Minor());
                assertThat(w.net().p50Minor()).isLessThanOrEqualTo(w.net().p90Minor());
                assertThat(w.closing().p10Minor()).isLessThanOrEqualTo(w.closing().p50Minor());
                assertThat(w.closing().p50Minor()).isLessThanOrEqualTo(w.closing().p90Minor());
            }
        }
    }

    @Test
    void wapeAndCoverageOnAHandComputedExample() {
        List<ForecastJson.AccuracyWeek> weeks = List.of(
                new ForecastJson.AccuracyWeek("2026-11-01", 1, 1000, 800, 900, 1100, 100, true),
                new ForecastJson.AccuracyWeek("2026-11-08", 2, 2000, 2100, 2500, 2900, 500, false),
                new ForecastJson.AccuracyWeek("2026-11-15", 3, 1000, 500, 1000, 1500, 0, true));
        ForecastJson.Accuracy accuracy = ForecastService.accuracy(weeks, LocalDate.of(2026, 11, 21));
        assertThat(accuracy.wapeBp()).isEqualTo(1500); // 600 / 4000
        assertThat(accuracy.coverageBp()).isEqualTo(6667);
        assertThat(accuracy.weeksScored()).isEqualTo(3);
        assertThat(accuracy.label()).isEqualTo("SIMULATED_HISTORY");
    }

    @Test
    void seedIsStableAndScenarioSensitive() {
        UUID entity = UUID.fromString("00000000-0000-0000-0004-000000000001");
        long a = ForecastService.seed(entity, AS_OF, "SNAPSHOT", null);
        assertThat(ForecastService.seed(entity, AS_OF, "SNAPSHOT", null)).isEqualTo(a);
        assertThat(ForecastService.seed(entity, AS_OF, "BACKTEST", null)).isNotEqualTo(a);
        assertThat(ForecastService.seed(entity, AS_OF, "LIVE", ForecastService.scenarioJson(NILE, 5)))
                .isNotEqualTo(ForecastService.seed(entity, AS_OF, "LIVE", ForecastService.scenarioJson(NILE, 6)));
    }
}
