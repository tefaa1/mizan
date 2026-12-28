package app.mizan.profitability.internal;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.profitability.internal.LandedCostCalculator.Base;
import app.mizan.profitability.internal.LandedCostCalculator.CostLine;
import app.mizan.profitability.internal.LandedCostCalculator.GoodsLine;
import app.mizan.profitability.internal.LandedCostCalculator.Result;
import app.mizan.profitability.internal.LandedCostCalculator.SkuResult;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** docs/spec/r2c.md 12.1 LandedCostCalculatorTest: the 9.4 consignment CN-SA-2026-007 stage by stage. */
class LandedCostCalculatorTest {

    static final String CN = "CN-SA-2026-007";
    static final UUID GOODS = UUID.randomUUID();
    static final UUID CUSTOMS = UUID.randomUUID();
    static final UUID CLEAR = UUID.randomUUID();
    static final UUID FREIGHT = UUID.randomUUID();

    static final List<GoodsLine> LINES = List.of(
            new GoodsLine(GOODS, "SBE-EXP-2026-031", 1, "SB-SRM-001", 240, 720_000),
            new GoodsLine(GOODS, "SBE-EXP-2026-031", 2, "SB-SRM-002", 180, 468_000),
            new GoodsLine(GOODS, "SBE-EXP-2026-031", 3, "SB-MST-002", 120, 276_000),
            new GoodsLine(GOODS, "SBE-EXP-2026-031", 4, "SB-SUN-001", 60, 150_000));

    static final Map<String, Base> BASES = Map.of(
            "SB-SRM-001", base(3840, 85), "SB-SRM-002", base(3310, 64), "SB-MST-002", base(2980, 40),
            "SB-SUN-001", base(3160, 22));

    static Base base(long cost, long onHand) {
        return new Base(cost, UUID.randomUUID(), onHand, UUID.randomUUID(), LocalDate.of(2026, 11, 21));
    }

    static long[] costs(Result r) {
        assertThat(r.skipped()).isNull();
        return r.rows().stream().mapToLong(SkuResult::newCostMinor).toArray();
    }

    static List<CostLine> stage(int n) {
        List<CostLine> lines = new ArrayList<>();
        if (n >= 1) {
            lines.add(new CostLine(CUSTOMS, "CUS-SA-2026-4471", "INVOICE", "CUSTOMS", 231_000));
        }
        if (n >= 2) {
            lines.add(new CostLine(CLEAR, "JCC-5521", "INVOICE", "CLEARANCE", 120_000));
        }
        if (n >= 3) {
            lines.add(new CostLine(FREIGHT, "RSF-INV-2026-1187", "INVOICE", "FREIGHT", 480_000));
            lines.add(new CostLine(FREIGHT, "RSF-INV-2026-1187", "INVOICE", "FREIGHT", 65_000));
        }
        return lines;
    }

    @Test
    void consignmentStagesMatchThePlantedCosts() {
        assertThat(costs(LandedCostCalculator.compute(CN, LINES, stage(0), BASES))).containsExactly(3220, 2786, 2470, 2677);
        assertThat(costs(LandedCostCalculator.compute(CN, LINES, stage(1), BASES))).containsExactly(3537, 3061, 2717, 2939);
        assertThat(costs(LandedCostCalculator.compute(CN, LINES, stage(2), BASES))).containsExactly(3701, 3203, 2845, 3075);
        Result last = LandedCostCalculator.compute(CN, LINES, stage(3), BASES);
        assertThat(costs(last)).containsExactly(4372, 3873, 3526, 3740);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> allocations = (List<Map<String, Object>>) last.rows().getFirst().components()
                .get("allocations");
        assertThat(allocations).extracting(a -> a.get("allocatedMinor")).containsExactly(218_000L, 103_048L, 53_532L);
        assertThat(last.rows().getFirst().components().get("landedValueMinor")).isEqualTo(1_094_580L);
    }

    @Test
    void zeroOnHandGivesTheLandedUnitCost() {
        Result r = LandedCostCalculator.compute(CN, List.of(LINES.getFirst()), stage(0), Map.of());
        assertThat(costs(r)).containsExactly(3000);
    }

    @Test
    void twoGoodsLinesOfOneSkuAreSummed() {
        List<GoodsLine> lines = List.of(new GoodsLine(GOODS, "G", 1, "X", 10, 1000),
                new GoodsLine(GOODS, "G", 2, "X", 10, 3000));
        Result r = LandedCostCalculator.compute(CN, lines, List.of(), Map.of());
        assertThat(r.rows()).hasSize(1);
        assertThat(r.rows().getFirst().consignmentQty()).isEqualTo(20);
        assertThat(r.rows().getFirst().newCostMinor()).isEqualTo(200);
    }

    @Test
    void costBillBeforeGoodsGivesNothingAndNegativeTotalsSkip() {
        assertThat(LandedCostCalculator.compute(CN, List.of(), stage(3), BASES).rows()).isEmpty();
        List<CostLine> credit = new ArrayList<>(stage(3));
        credit.add(new CostLine(UUID.randomUUID(), "CN-1", "CREDIT_NOTE", "FREIGHT", -545_000));
        assertThat(costs(LandedCostCalculator.compute(CN, LINES, credit, BASES))).containsExactly(3701, 3203, 2845, 3075);
        credit.add(new CostLine(UUID.randomUUID(), "CN-2", "CREDIT_NOTE", "FREIGHT", -1));
        assertThat(LandedCostCalculator.compute(CN, LINES, credit, BASES).skipped()).startsWith("negative_component_total");
    }

    @Test
    void freightCreditNoteLowersTheFreightTotal() {
        List<CostLine> credit = new ArrayList<>(stage(3));
        credit.add(new CostLine(UUID.randomUUID(), "CN-1", "CREDIT_NOTE", "FREIGHT", -65_000));
        long[] lowered = costs(LandedCostCalculator.compute(CN, LINES, credit, BASES));
        assertThat(lowered[0]).isLessThan(4372).isGreaterThan(3701);
    }
}
