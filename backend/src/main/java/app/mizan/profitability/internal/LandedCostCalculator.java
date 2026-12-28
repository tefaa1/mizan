package app.mizan.profitability.internal;

import app.mizan.platform.money.Allocation;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Landed cost of one consignment (docs/spec/r2c.md 5.3 steps 4-5, 3.2). Pure: allocates each cost component over the
 * goods lines by largest remainder (FREIGHT by quantity, CUSTOMS / CLEARANCE / OTHER by value) and averages the landed
 * unit cost with the on-hand stock at its previous cost.
 */
final class LandedCostCalculator {

    static final List<String> COST_COMPONENTS = List.of("FREIGHT", "CUSTOMS", "CLEARANCE", "OTHER");

    private LandedCostCalculator() {
    }

    record GoodsLine(UUID billId, String billNumber, int lineNo, String sku, long qty, long valueMinor) {
    }

    /** A cost line; a CREDIT_NOTE's net is already negative. */
    record CostLine(UUID billId, String billNumber, String kind, String component, long netMinor) {
    }

    record Base(long previousCostMinor, UUID previousCostRowId, long onHandQty, UUID snapshotStatementId,
            LocalDate snapshotDate) {

        static final Base NONE = new Base(0, null, 0, null, null);
    }

    record SkuResult(String sku, long newCostMinor, long previousCostMinor, UUID previousCostRowId, long onHandQty,
            long consignmentQty, long landedValueMinor, long landedUnitCostMinor, Map<String, Object> components) {
    }

    /** Either rows or a skip reason. */
    record Result(List<SkuResult> rows, String skipped) {
    }

    static long roundHalfUp(BigInteger numerator, BigInteger denominator) {
        BigInteger[] qr = numerator.abs().divideAndRemainder(denominator);
        BigInteger q = qr[0];
        if (qr[1].shiftLeft(1).compareTo(denominator) >= 0) {
            q = q.add(BigInteger.ONE);
        }
        return (numerator.signum() < 0 ? q.negate() : q).longValueExact();
    }

    static Result compute(String consignmentRef, List<GoodsLine> goods, List<CostLine> costs, Map<String, Base> bases) {
        if (goods.isEmpty()) {
            return new Result(List.of(), null);
        }
        Map<String, Long> totals = new LinkedHashMap<>();
        for (CostLine c : costs) {
            totals.merge(c.component(), c.netMinor(), Long::sum);
        }
        for (var e : totals.entrySet()) {
            if (e.getValue() < 0) {
                return new Result(List.of(), "negative_component_total:" + e.getKey());
            }
        }
        // allocations[component][goods line]
        Map<String, long[]> allocations = new LinkedHashMap<>();
        for (String component : COST_COMPONENTS) {
            long total = totals.getOrDefault(component, 0L);
            if (total == 0) {
                continue;
            }
            long[] weights = goods.stream()
                    .mapToLong(g -> "FREIGHT".equals(component) ? g.qty() : g.valueMinor()).toArray();
            long[] shares = Allocation.largestRemainder(total, weights);
            long sum = 0;
            for (long s : shares) {
                sum += s;
            }
            if (sum != total) {
                throw new IllegalStateException("landed cost allocation does not sum: " + component);
            }
            allocations.put(component, shares);
        }
        Map<String, List<Integer>> bySku = new LinkedHashMap<>();
        for (int i = 0; i < goods.size(); i++) {
            bySku.computeIfAbsent(goods.get(i).sku(), k -> new ArrayList<>()).add(i);
        }
        List<SkuResult> rows = new ArrayList<>();
        for (var entry : bySku.entrySet()) {
            String sku = entry.getKey();
            long qty = 0;
            long value = 0;
            for (int i : entry.getValue()) {
                qty += goods.get(i).qty();
                value += goods.get(i).valueMinor();
            }
            List<Map<String, Object>> allocationJson = new ArrayList<>();
            long landed = value;
            for (var a : allocations.entrySet()) {
                long allocated = 0;
                for (int i : entry.getValue()) {
                    allocated += a.getValue()[i];
                }
                landed += allocated;
                Map<String, Long> perBill = new LinkedHashMap<>();
                Map<String, Object[]> billInfo = new LinkedHashMap<>();
                for (CostLine c : costs) {
                    if (c.component().equals(a.getKey())) {
                        perBill.merge(c.billId().toString(), c.netMinor(), Long::sum);
                        billInfo.putIfAbsent(c.billId().toString(), new Object[] {c.billNumber(), c.kind()});
                    }
                }
                List<Map<String, Object>> bills = new ArrayList<>();
                perBill.forEach((id, net) -> {
                    Map<String, Object> bill = new LinkedHashMap<>();
                    bill.put("billId", id);
                    bill.put("billNumber", billInfo.get(id)[0]);
                    bill.put("kind", billInfo.get(id)[1]);
                    bill.put("netMinor", net);
                    bills.add(bill);
                });
                Map<String, Object> alloc = new LinkedHashMap<>();
                alloc.put("component", a.getKey());
                alloc.put("method", "FREIGHT".equals(a.getKey()) ? "QUANTITY" : "VALUE");
                alloc.put("componentNetMinor", totals.get(a.getKey()));
                alloc.put("allocatedMinor", allocated);
                alloc.put("bills", bills);
                allocationJson.add(alloc);
            }
            Base base = bases.getOrDefault(sku, Base.NONE);
            long onHand = base.previousCostRowId() == null ? 0 : Math.max(base.onHandQty(), 0);
            long previous = base.previousCostMinor();
            long newCost = roundHalfUp(BigInteger.valueOf(onHand).multiply(BigInteger.valueOf(previous))
                    .add(BigInteger.valueOf(landed)), BigInteger.valueOf(onHand + qty));
            long landedUnit = roundHalfUp(BigInteger.valueOf(landed), BigInteger.valueOf(qty));
            GoodsLine first = goods.get(entry.getValue().getFirst());
            Map<String, Object> goodsJson = new LinkedHashMap<>();
            goodsJson.put("billId", first.billId().toString());
            goodsJson.put("billNumber", first.billNumber());
            goodsJson.put("lineNo", first.lineNo());
            goodsJson.put("qty", qty);
            goodsJson.put("unitCostMinor", roundHalfUp(BigInteger.valueOf(value), BigInteger.valueOf(qty)));
            goodsJson.put("valueMinor", value);
            Map<String, Object> baseJson = new LinkedHashMap<>();
            baseJson.put("previousCostMinor", previous);
            baseJson.put("previousCostRowId", base.previousCostRowId() == null ? null : base.previousCostRowId().toString());
            baseJson.put("onHandQty", onHand);
            baseJson.put("snapshotStatementId",
                    base.snapshotStatementId() == null ? null : base.snapshotStatementId().toString());
            baseJson.put("snapshotDate", base.snapshotDate() == null ? null : base.snapshotDate().toString());
            Map<String, Object> components = new LinkedHashMap<>();
            components.put("consignmentRef", consignmentRef);
            components.put("goods", goodsJson);
            components.put("allocations", allocationJson);
            components.put("landedValueMinor", landed);
            components.put("base", baseJson);
            components.put("newCostMinor", newCost);
            components.put("rounding", "HALF_UP");
            rows.add(new SkuResult(sku, newCost, previous, base.previousCostRowId(), onHand, qty, landed, landedUnit,
                    components));
        }
        return new Result(rows, null);
    }
}
