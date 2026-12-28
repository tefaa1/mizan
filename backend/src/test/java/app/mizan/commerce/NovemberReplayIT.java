package app.mizan.commerce;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.webhooks.WebhookProcessor;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratedWorld.Shipment;
import app.mizan.seed.generator.GeneratedWorld.WebhookEvent;
import app.mizan.seed.generator.WorldFiles;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Replays every November webhook of the default generated world through the two commerce processors (SPEC 5.3,
 * docs/spec/commerce.md 15.2) and checks the result against the world: orders and shipments per kind and status, the
 * COD amounts, exactly one business event per final shipment with the right type and amount, and every planted case
 * of labels.json that concerns commerce. A second replay of the tour shipments' events in shuffled order changes
 * nothing.
 */
@PlatformDataTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NovemberReplayIT {

    /** The R1 tour's shipments (docs/spec/commerce.md 15.2, ShipmentStateMachineIT). */
    static final List<String> TOUR = List.of("NE7204109229", "NE7204109219", "NE7204109289", "NE7204109141",
            "NE7204107825", "NE7204107999", "NE7204108120", "LT513202651", "CP880418553");

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    List<WebhookProcessor> processors;

    @Autowired
    JsonMapper json;

    TransactionTemplate transactions;
    CommerceTestWorld t;
    GeneratedWorld world;
    List<RuntimeException> failures;
    Map<String, Shipment> worldShipments;

    @BeforeAll
    void replayNovember() {
        transactions = new TransactionTemplate(transactionManager);
        world = CommerceTestWorld.world();
        t = CommerceTestWorld.create("NOV1", transactions, processors);
        failures = t.replay(world.webhooks());
        worldShipments = world.shipments().stream().filter(s -> !s.referenceOnly())
                .collect(Collectors.toMap(Shipment::awb, Function.identity()));
    }

    @Test
    void everyWebhookApplies() {
        assertThat(world.webhooks()).hasSize(925 + 7 + 28 + 823 + 2472 + 20);
        assertThat(failures).as("failures").isEmpty();
    }

    @Test
    void ordersAndShipmentsMatchTheWorldPerKindAndStatus() {
        Map<String, Long> expected = new TreeMap<>(worldShipments.values().stream()
                .collect(Collectors.groupingBy(s -> s.kind() + "/" + s.status(), Collectors.counting())));
        Map<String, Long> actual = sql(status -> new TreeMap<>(jdbc.sql("""
                        select kind || '/' || status as k, count(*) as n from commerce.v_shipment
                        where entity_id = :entity group by 1
                        """)
                .param("entity", t.entity)
                .query((rs, n) -> Map.entry(rs.getString("k"), rs.getLong("n"))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue))));
        assertThat(actual).isEqualTo(expected);

        Map<String, Long> orders = sql(status -> jdbc.sql("""
                        select status, count(*) as n from commerce.v_order where entity_id = :entity group by 1
                        """)
                .param("entity", t.entity)
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getLong(2))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
        assertThat(orders.values().stream().mapToLong(Long::longValue).sum()).isEqualTo(925);
        assertThat(orders).containsEntry("CANCELLED", 28L);
        assertThat(orders).doesNotContainKey("SHIPPED");
        long open = world.orders().stream().filter(o -> !o.referenceOnly() && o.cancelledAt() == null)
                .filter(o -> worldShipments.values().stream().noneMatch(s -> s.orderId() == o.id()
                        && s.kind().equals("FORWARD")))
                .count();
        assertThat(orders.getOrDefault("OPEN", 0L)).isEqualTo(open);
        assertThat(this.<Long>sql(status -> jdbc.sql("select count(*) from commerce.v_order where reference_only")
                .query(Long.class).single())).as("November orders are live").isZero();
    }

    @Test
    void theCodAmountsMatchTheWorld() {
        Map<String, List<Object>> rows = sql(status -> jdbc.sql("""
                        select awb_normalized, expected_cod_minor, final_cod_minor, cod_due_minor, refusal_fee_minor,
                               money_state
                        from commerce.v_shipment where entity_id = :entity
                        """)
                .param("entity", t.entity)
                .query((rs, n) -> List.<Object>of(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                        rs.getLong(5), rs.getString(6)))
                .list().stream().collect(Collectors.toMap(r -> (String) r.get(0), r -> r)));
        assertThat(rows.keySet()).containsExactlyInAnyOrderElementsOf(worldShipments.keySet());
        for (Shipment s : worldShipments.values()) {
            List<Object> r = rows.get(s.awb());
            long codDue = switch (s.status()) {
                case "RETURNED" -> s.refusalFeeMinor();
                case "PARTIALLY_DELIVERED" -> s.collectedCodMinor();
                default -> s.expectedCodMinor();
            };
            assertThat(r).as(s.awb()).containsExactly(s.awb(), s.expectedCodMinor(), s.collectedCodMinor(), codDue,
                    s.refusalFeeMinor(), r.get(5));
            assertThat((String) r.get(5)).as(s.awb() + " money state").isNotIn("AWAITING_PICKUP", "IN_TRANSIT");
        }
    }

    @Test
    void eachFinalShipmentSubmitsExactlyItsBusinessEvent() {
        Map<String, String> expected = new TreeMap<>();
        for (Shipment s : worldShipments.values()) {
            CommerceEvents.eventTypeFor(ShipmentKind.valueOf(s.kind()), ShipmentStatus.valueOf(s.status()),
                    s.refusalFeeMinor(), false).ifPresent(type -> expected.put(s.awb(), type));
        }
        List<List<Object>> events = sql(status -> jdbc.sql("""
                        select s.awb_normalized, e.event_type, e.event_key, s.id::text, e.payload::text,
                               s.cod_due_minor, e.document_date, coalesce(s.delivered_on, s.returned_on)
                        from ledger.v_business_event e
                        join commerce.v_shipment s on s.id = e.source_id
                        where e.entity_id = :entity and e.source_module = 'commerce'
                        """)
                .param("entity", t.entity)
                .query((rs, n) -> List.<Object>of(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getLong(6), rs.getObject(7), rs.getObject(8)))
                .list());
        Map<String, String> actual = new TreeMap<>();
        for (List<Object> e : events) {
            assertThat(actual.put((String) e.get(0), (String) e.get(1))).as("one event for " + e.get(0)).isNull();
            assertThat(e.get(2)).isEqualTo(CommerceEvents.key((String) e.get(1),
                    java.util.UUID.fromString((String) e.get(3))));
            JsonNode payload = json.readTree((String) e.get(4));
            String amountField = switch ((String) e.get(1)) {
                case "RefusalFeeCollected" -> "feeGrossMinor";
                case "ExchangeDelivered" -> "codNetMinor";
                case "ReturnPickupRefundPaidByCourier" -> "refundGrossMinor";
                case "CashCollected" -> "amountMinor";
                default -> "codFinalMinor";
            };
            long amount = payload.path(amountField).asLong(Long.MIN_VALUE);
            assertThat(e.get(1).equals("ReturnPickupRefundPaidByCourier") ? -amount : amount)
                    .as(e.get(0) + " " + amountField).isEqualTo(e.get(5));
            assertThat(e.get(6)).as(e.get(0) + " document date").isEqualTo(e.get(7));
        }
        assertThat(actual).isEqualTo(expected);
        assertThat(this.<Long>sql(status -> jdbc.sql("""
                        select count(*) from commerce.v_shipment s
                        left join ledger.v_business_event e on e.event_key = s.business_event_key
                        where s.entity_id = :entity and s.business_event_key is not null and e.id is null
                        """)
                .param("entity", t.entity).query(Long.class).single()))
                .as("the view names the submitted event").isZero();
    }

    @Test
    void everyPlantedCommerceCaseOfTheLabelsIsDetected() {
        JsonNode labels = json.readTree(new String(WorldFiles.render(world).get(WorldFiles.LABELS),
                StandardCharsets.UTF_8));
        Map<String, JsonNode> cases = new HashMap<>();
        labels.path("plantedCases").forEach(c -> cases.put(c.path("id").asString(), c));

        JsonNode shortCase = cases.get("NILE_S8_SHORT_COLLECTION");
        assertThat(shortCase.path("awb").asString()).isEqualTo("NE7204109141");
        assertThat(shipment("NE7204109141")).containsEntry("status", "DELIVERED")
                .containsEntry("expected_cod_minor", shortCase.path("facts").path("expectedCodMinor").asLong())
                .containsEntry("cod_due_minor", 109_700L)
                .containsEntry("final_cod_minor", 89_700L);
        JsonNode after = shortCase.path("facts").path("codChangeAfterOutForDelivery");
        assertThat(codChanges("NE7204109141")).contains(tuple(after.path("sequence").asInt(),
                after.path("oldCodMinor").asLong(), after.path("newCodMinor").asLong(), false));

        JsonNode legit = cases.get("NILE_S8_LEGIT_COD_EDIT");
        JsonNode before = legit.path("facts").path("codChangeBeforeOutForDelivery");
        assertThat(legit.path("awb").asString()).isEqualTo("NE7204109229");
        assertThat(codChanges("NE7204109229")).contains(tuple(before.path("sequence").asInt(),
                before.path("oldCodMinor").asLong(), before.path("newCodMinor").asLong(), true));
        assertThat(shipment("NE7204109229"))
                .containsEntry("expected_cod_minor", legit.path("facts").path("expectedCodMinor").asLong())
                .containsEntry("cod_due_minor", legit.path("facts").path("expectedCodMinor").asLong())
                .containsEntry("business_event_type", "OrderDelivered");

        JsonNode partial = cases.get("NILE_S8_PARTIAL_DELIVERY");
        assertThat(shipment(partial.path("awb").asString())).containsEntry("status", "PARTIALLY_DELIVERED")
                .containsEntry("cod_due_minor", partial.path("facts").path("collectedMinor").asLong())
                .containsEntry("business_event_type", "PartialDelivery");
        Map<String, List<Long>> partialLines = sql(status -> jdbc.sql("""
                        select l.sku, l.qty, l.delivered_qty, l.delivered_gross_minor
                        from commerce.v_shipment_line l join commerce.v_shipment s on s.id = l.shipment_id
                        where s.awb_normalized = :awb and l.direction = 'OUT'
                        """)
                .param("awb", partial.path("awb").asString())
                .query((rs, n) -> Map.entry(rs.getString(1), List.of(rs.getLong(2), rs.getLong(3), rs.getLong(4))))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
        partial.path("facts").path("lines").forEach(l -> assertThat(partialLines.get(l.path("sku").asString()))
                .as(l.path("sku").asString()).containsExactly(l.path("quantity").asLong(),
                        l.path("deliveredQuantity").asLong(), l.path("deliveredGrossMinor").asLong()));

        JsonNode refusal = cases.get("NILE_S8_REFUSAL_FEE");
        assertThat(shipment(refusal.path("awb").asString())).containsEntry("status", "RETURNED")
                .containsEntry("refusal_fee_minor", refusal.path("facts").path("customerRefusalFeeMinor").asLong())
                .containsEntry("cod_due_minor", 5_000L)
                .containsEntry("business_event_type", "RefusalFeeCollected");

        for (String id : List.of("NILE_EXCHANGE", "SHIPHUB_EXCHANGE", "NILE_RETURN_PICKUP", "SHIPHUB_RETURN_PICKUP",
                "NILE_CASH_COLLECTION")) {
            JsonNode c = cases.get(id);
            String awb = c.path("awb").asString();
            assertThat(shipment(awb)).as(id)
                    .containsEntry("kind", c.path("facts").path("kind").asString())
                    .containsEntry("status", "DELIVERED")
                    .containsEntry("cod_due_minor", c.path("facts").path("statementCodMinor").asLong());
        }
        assertThat(shipment(cases.get("NILE_EXCHANGE").path("awb").asString()))
                .containsEntry("cod_due_minor", 16_000L).containsEntry("business_event_type", "ExchangeDelivered");
        assertThat(shipment("LT513202651")).containsEntry("cod_due_minor", 13_000L);
        assertThat(shipment("NE7204107999")).containsEntry("cod_due_minor", -27_900L)
                .containsEntry("business_event_type", "ReturnPickupRefundPaidByCourier");
        assertThat(shipment("CP880418553")).containsEntry("cod_due_minor", -37_900L);
        assertThat(shipment("NE7204108120")).containsEntry("cod_due_minor", 599_500L)
                .containsEntry("business_event_type", "CashCollected");

        // delivered-not-remitted and fee cases: the shipment exists, delivered, with its delivery event
        cases.values().stream()
                .filter(c -> c.path("awb").isString() && worldShipments.containsKey(c.path("awb").asString()))
                .forEach(c -> {
                    Shipment s = worldShipments.get(c.path("awb").asString());
                    assertThat(shipment(s.awb())).as(c.path("id").asString())
                            .containsEntry("status", s.status()).containsEntry("kind", s.kind());
                });
    }

    @Test
    void aSecondShuffledReplayOfTheTourChangesNothing() {
        List<Object> before = snapshot();
        long events = sql(status -> jdbc.sql("select count(*) from ledger.v_business_event where entity_id = :e")
                .param("e", t.entity).query(Long.class).single());
        List<WebhookEvent> again = new ArrayList<>(CommerceTestWorld.eventsOf(TOUR));
        Collections.shuffle(again, new Random(7));
        assertThat(t.replay(again)).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
        assertThat(this.<Long>sql(status -> jdbc.sql(
                        "select count(*) from ledger.v_business_event where entity_id = :e")
                .param("e", t.entity).query(Long.class).single())).isEqualTo(events);
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    private List<Object> snapshot() {
        return sql(status -> new ArrayList<>(jdbc.sql("""
                        select awb_normalized, status, money_state, expected_cod_minor, cod_due_minor,
                               final_cod_minor, last_sequence, final_sequence, business_event_key
                        from commerce.v_shipment where entity_id = :entity and awb_normalized in (:awbs)
                        order by awb_normalized
                        """)
                .param("entity", t.entity).param("awbs", TOUR)
                .query((rs, n) -> (Object) List.of(String.valueOf(rs.getString(1)), String.valueOf(rs.getString(2)),
                        String.valueOf(rs.getString(3)), String.valueOf(rs.getObject(4)),
                        String.valueOf(rs.getObject(5)), String.valueOf(rs.getObject(6)),
                        String.valueOf(rs.getObject(7)), String.valueOf(rs.getObject(8)),
                        String.valueOf(rs.getString(9))))
                .list()));
    }

    private Map<String, Object> shipment(String awb) {
        return sql(status -> jdbc.sql("""
                        select kind, status, money_state, expected_cod_minor, final_cod_minor, cod_due_minor,
                               refusal_fee_minor, business_event_type
                        from commerce.v_shipment where entity_id = :entity and awb_normalized = :awb
                        """)
                .param("entity", t.entity).param("awb", awb).query().singleRow());
    }

    private List<org.assertj.core.groups.Tuple> codChanges(String awb) {
        return sql(status -> jdbc.sql("""
                        select seq, old_minor, new_minor, before_out_for_delivery from commerce.v_cod_change
                        where entity_id = :entity and awb_normalized = :awb order by seq
                        """)
                .param("entity", t.entity).param("awb", awb)
                .query((rs, n) -> tuple(rs.getInt(1), rs.getLong(2), rs.getLong(3), rs.getBoolean(4))).list());
    }

    private <T> T sql(org.springframework.transaction.support.TransactionCallback<T> work) {
        return asSystem(transactions, t.tenant, work);
    }
}
