package app.mizan.profitability.internal;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.profitability.internal.MarginModel.AdShare;
import app.mizan.profitability.internal.MarginModel.Charge;
import app.mizan.profitability.internal.MarginModel.Event;
import app.mizan.profitability.internal.MarginModel.Fee;
import app.mizan.profitability.internal.MarginModel.Line;
import app.mizan.profitability.internal.MarginModel.OrderInput;
import app.mizan.profitability.internal.MarginModel.Payment;
import app.mizan.profitability.internal.MarginModel.Row;
import app.mizan.profitability.internal.MarginModel.Shipment;
import app.mizan.profitability.internal.MarginModel.Source;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** docs/spec/r2c.md 12.1 OrderMarginCalculatorTest and AdSpendAllocatorTest. */
class OrderMarginCalculatorTest {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final UUID ORDER = UUID.fromString("00000000-0000-0000-0000-00000000a001");
    static final UUID L1 = UUID.fromString("00000000-0000-0000-0000-00000000b001");
    static final UUID L2 = UUID.fromString("00000000-0000-0000-0000-00000000b002");
    static final UUID SHIP = UUID.fromString("00000000-0000-0000-0000-00000000c001");
    static final UUID NILE = UUID.fromString("00000000-0000-0000-0000-00000000d001");
    static final UUID KEMET = UUID.fromString("00000000-0000-0000-0000-00000000d002");
    static final LocalDate DAY = LocalDate.of(2026, 11, 26);

    static List<Line> lines() {
        return List.of(new Line(L1, 1, "SKU-A", 2, 1140, 1000, 300L), new Line(L2, 2, "SKU-B", 1, 570, 500, 200L));
    }

    static OrderInput order(String method, String instrument, String status, List<Shipment> shipments,
            List<Payment> payments, List<Event> events, List<Charge> charges) {
        return new OrderInput(ORDER, "#SB1", "SHOPIFY", method, instrument, "CAIRO", DAY, status, "EGP", 100, false,
                lines(), shipments, payments, events, charges, AdShare.NONE);
    }

    static Shipment ship(String status, List<Fee> estimates) {
        return new Shipment(SHIP, "AWB1", "FORWARD", status, NILE, null, DAY, "DELIVERED".equals(status) ? DAY : null,
                "RETURNED".equals(status) ? DAY : null, null, estimates);
    }

    static Event delivered() {
        String payload = """
                {"orderId": "%s", "shippingNetMinor": 100, "lines": [
                  {"orderLineId": "%s", "sku": "SKU-A", "qty": 2, "deliveredQty": 2, "netMinor": 1000, "costMinor": 600},
                  {"orderLineId": "%s", "sku": "SKU-B", "qty": 1, "deliveredQty": 1, "netMinor": 500, "costMinor": 200}]}
                """.formatted(ORDER, L1, L2);
        return new Event("OrderDelivered", "OrderDelivered:" + SHIP, JSON.readTree(payload));
    }

    static Charge fee(String awb, String ref, String feeType, String kind, long net) {
        return new Charge(UUID.randomUUID(), "ST-1", kind, "FEE", awb, ref, null, null, null, feeType, net, null, null);
    }

    static Map<String, Row> byLineAndComponent(List<Row> rows) {
        return rows.stream().collect(Collectors.toMap(r -> r.lineKey() + "|" + r.component(), r -> r));
    }

    static long total(List<Row> rows, String component) {
        return rows.stream().filter(r -> r.component().equals(component)).mapToLong(Row::amountMinor).sum();
    }

    static String provenance(List<Row> rows, String component) {
        return rows.stream().filter(r -> r.component().equals(component)).map(Row::provenance).distinct()
                .collect(Collectors.joining(","));
    }

    @Test
    void deliveredCodOrderHasActualRevenueCogsAndFees() {
        List<Row> rows = OrderMarginCalculator.compute(order("COD", null, "DELIVERED", List.of(ship("DELIVERED",
                        List.of(new Fee("DELIVERY", 40)))), List.of(), List.of(delivered()),
                List.of(fee("AWB1", null, "DELIVERY", "COURIER", 50), fee("AWB1", null, "COD", "COURIER", 11))));
        Map<String, Row> m = byLineAndComponent(rows);
        // shipping net 100 split by gross 1140:570 -> 67:33
        assertThat(m.get(L1 + "|REVENUE").amountMinor()).isEqualTo(1067);
        assertThat(m.get(L2 + "|REVENUE").amountMinor()).isEqualTo(533);
        assertThat(m.get(L1 + "|COGS").amountMinor()).isEqualTo(-600);
        assertThat(total(rows, "SHIPPING_FEE")).isEqualTo(-50);
        assertThat(total(rows, "COD_FEE")).isEqualTo(-11);
        assertThat(provenance(rows, "SHIPPING_FEE")).isEqualTo("ACTUAL");
        assertThat(provenance(rows, "REVENUE")).isEqualTo("ACTUAL");
        Row r = m.get(L1 + "|REVENUE");
        assertThat(r.outcome()).isEqualTo("DELIVERED");
        assertThat(r.paymentMethod()).isEqualTo("COD");
        assertThat(r.paymentClass()).isEqualTo("COD");
        assertThat(r.providerPartyId()).isEqualTo(NILE);
        assertThat(r.deliveredQty()).isEqualTo(2);
        assertThat(r.orderKey()).isEqualTo("ORDER:" + ORDER);
    }

    @Test
    void rtoHasTwoWayShippingAndNoRevenue() {
        List<Row> rows = OrderMarginCalculator.compute(order("COD", null, "RETURNED",
                List.of(ship("RETURNED", List.of(new Fee("DELIVERY", 40), new Fee("RETURN", 30)))), List.of(),
                List.of(), List.of()));
        assertThat(total(rows, "REVENUE")).isZero();
        assertThat(total(rows, "SHIPPING_FEE")).isEqualTo(-40);
        assertThat(total(rows, "RETURN_FEE")).isEqualTo(-30);
        assertThat(provenance(rows, "SHIPPING_FEE")).isEqualTo("ESTIMATED");
        assertThat(rows).allMatch(r -> r.outcome().equals("RTO"));
    }

    @Test
    void estimatedFeeIsReplacedByActualWhenTheChargePosts() {
        Shipment s = ship("DELIVERED", List.of(new Fee("DELIVERY", 40)));
        List<Row> before = OrderMarginCalculator.compute(order("COD", null, "DELIVERED", List.of(s), List.of(),
                List.of(delivered()), List.of()));
        assertThat(total(before, "SHIPPING_FEE")).isEqualTo(-40);
        assertThat(provenance(before, "SHIPPING_FEE")).isEqualTo("ESTIMATED");
        List<Row> after = OrderMarginCalculator.compute(order("COD", null, "DELIVERED", List.of(s), List.of(),
                List.of(delivered()), List.of(fee("AWB1", null, "DELIVERY", "COURIER", 45))));
        assertThat(total(after, "SHIPPING_FEE")).isEqualTo(-45);
        assertThat(provenance(after, "SHIPPING_FEE")).isEqualTo("ACTUAL");
    }

    @Test
    void pendingOrderIsEstimatedFromTheOrderAsPlaced() {
        List<Row> rows = OrderMarginCalculator.compute(order("COD", null, "OPEN", List.of(), List.of(), List.of(),
                List.of()));
        assertThat(total(rows, "REVENUE")).isEqualTo(1600);
        assertThat(total(rows, "COGS")).isEqualTo(-(2 * 300 + 200));
        assertThat(provenance(rows, "REVENUE")).isEqualTo("ESTIMATED");
        assertThat(provenance(rows, "COGS")).isEqualTo("ESTIMATED");
        assertThat(rows).allMatch(r -> r.outcome().equals("PENDING"));
    }

    @Test
    void prepaidCaptureFeeIsEstimatedUntilThePayoutLists_it() {
        Payment capture = new Payment("CAPTURE", "KP-TX-1", KEMET, 1710, DAY, List.of(new Fee("CAPTURE", 49)));
        List<Row> est = OrderMarginCalculator.compute(order("PREPAID", "CARD", "DELIVERED",
                List.of(ship("DELIVERED", List.of())), List.of(capture), List.of(delivered()), List.of()));
        assertThat(total(est, "PAYMENT_FEE")).isEqualTo(-49);
        assertThat(provenance(est, "PAYMENT_FEE")).isEqualTo("ESTIMATED");
        assertThat(est.getFirst().paymentMethod()).isEqualTo("CARD");
        assertThat(est.getFirst().paymentClass()).isEqualTo("PREPAID");
        List<Row> act = OrderMarginCalculator.compute(order("PREPAID", "CARD", "DELIVERED",
                List.of(ship("DELIVERED", List.of())), List.of(capture), List.of(delivered()),
                List.of(fee(null, "KP-TX-1", "PAYMENT_FEE", "GATEWAY", 61))));
        assertThat(total(act, "PAYMENT_FEE")).isEqualTo(-61);
        assertThat(provenance(act, "PAYMENT_FEE")).isEqualTo("ACTUAL");
    }

    @Test
    void chargebackNetsAmountFeeAndReversal() {
        Charge cb = new Charge(UUID.randomUUID(), "ST", "GATEWAY", "CHARGEBACK", null, "KP-TX-1", null, null, null,
                null, null, null, -899L);
        Charge cbFee = new Charge(UUID.randomUUID(), "ST", "GATEWAY", "CHARGEBACK_FEE", null, "KP-TX-1", null, null,
                null, null, 150L, null, -171L);
        List<Row> rows = OrderMarginCalculator.compute(order("PREPAID", "CARD", "DELIVERED",
                List.of(ship("DELIVERED", List.of())), List.of(), List.of(delivered()), List.of(cb, cbFee)));
        assertThat(total(rows, "CHARGEBACK")).isEqualTo(-1049);
    }

    @Test
    void lineSplitAlwaysSumsToTheOrderAmount() {
        Random random = new Random(42);
        for (int i = 0; i < 200; i++) {
            long spend = random.nextInt(100_000) + 1;
            OrderInput o = new OrderInput(ORDER, "#SB1", "SHOPIFY", "COD", null, null, DAY, "DELIVERED", "EGP",
                    random.nextInt(5000), false, lines(), List.of(ship("DELIVERED", List.of())), List.of(),
                    List.of(delivered()), List.of(fee("AWB1", null, "DELIVERY", "COURIER", random.nextInt(9999))),
                    new AdShare(-spend, List.of(new Source("AD_SPEND_LINE", "x", -spend))));
            List<Row> rows = OrderMarginCalculator.compute(o);
            assertThat(total(rows, "AD_SPEND")).as("seed 42 iteration %d", i).isEqualTo(-spend);
            assertThat(provenance(rows, "AD_SPEND")).isEqualTo("ALLOCATED");
        }
    }

    @Test
    void referenceOnlyOrdersGetNoRows() {
        OrderInput o = new OrderInput(ORDER, "#SB1", "SHOPIFY", "COD", null, null, DAY, "OPEN", "EGP", 0, true,
                lines(), List.of(), List.of(), List.of(), List.of(), AdShare.NONE);
        assertThat(OrderMarginCalculator.compute(o)).isEmpty();
    }

    @Test
    void marketplaceKeysComeFromTheChargesOnly() {
        UUID souqly = UUID.randomUUID();
        List<Charge> charges = List.of(
                new Charge(UUID.randomUUID(), "SQ-1", "MARKETPLACE", "SALE", null, null, "R-1", "SKU-A", 2, null,
                        2000L, 700L, 2280L),
                new Charge(UUID.randomUUID(), "SQ-1", "MARKETPLACE", "FEE", null, null, "R-1", null, null, "REFERRAL",
                        300L, null, -345L));
        List<Row> rows = OrderMarginCalculator.computeMarketplace("SOUQLY", souqly, "R-1", "EGP", DAY, charges);
        assertThat(rows).allMatch(r -> r.orderKey().equals("MKT:SOUQLY:R-1") && r.provenance().equals("ACTUAL")
                && r.channel().equals("SOUQLY") && r.paymentMethod().equals("MARKETPLACE"));
        assertThat(total(rows, "REVENUE")).isEqualTo(2000);
        assertThat(total(rows, "COGS")).isEqualTo(-700);
        assertThat(total(rows, "MARKETPLACE_FEE")).isEqualTo(-300);
        assertThat(rows.getFirst().lineKey()).isEqualTo("R-1:SKU-A");
    }

    @Test
    void adSpendEqualSharesByLargestRemainderInOrderNumberOrder() {
        assertThat(AdSpendAllocator.shares(100, 3)).containsExactly(-34, -33, -33);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<Source> spend = List.of(new Source("AD_SPEND_LINE", "l1", 60), new Source("AD_SPEND_LINE", "l2", 41));
        AdShare first = AdSpendAllocator.shareOf(a, 101, List.of(a, b), spend);
        AdShare second = AdSpendAllocator.shareOf(b, 101, List.of(a, b), spend);
        assertThat(first.amountMinor()).isEqualTo(-51);
        assertThat(second.amountMinor()).isEqualTo(-50);
        assertThat(first.sources().stream().mapToLong(Source::amountMinor).sum()).isEqualTo(-51);
        // a late order re-splits the day
        UUID c = UUID.randomUUID();
        assertThat(AdSpendAllocator.shareOf(a, 101, List.of(a, b, c), spend).amountMinor()).isEqualTo(-34);
        assertThat(AdSpendAllocator.shareOf(UUID.randomUUID(), 101, List.of(a, b), spend)).isEqualTo(AdShare.NONE);
    }

    @Test
    void cubeParametersAreValidated() {
        var ok = new MarginQueries.CubeRequest(DAY, DAY, "ORDER", List.of("provider", "paymentMethod"), "CUBE",
                List.of(), List.of(), null, null, null, null);
        MarginQueries.validate(ok);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> MarginQueries.validate(
                        new MarginQueries.CubeRequest(DAY, DAY, "ORDER", List.of("x; drop table"), "GROUP", List.of(),
                                List.of(), null, null, null, null)))
                .hasMessageContaining("dims");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> MarginQueries.validate(
                        new MarginQueries.CubeRequest(DAY, DAY.plusDays(400), "ORDER", List.of("sku"), "GROUP",
                                List.of(), List.of(), null, null, null, null)))
                .hasMessageContaining("366");
        assertThat(MarginQueries.marginBp(1, 3)).isEqualTo(3333L);
        assertThat(MarginQueries.marginBp(1, 0)).isNull();
        assertThat(MarginQueries.marginBp(-5, 10_000)).isEqualTo(-5L);
    }
}
