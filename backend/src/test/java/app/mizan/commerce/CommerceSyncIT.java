package app.mizan.commerce;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.inScope;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.commerce.support.CommerceRejected;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.PrincipalKind;
import app.mizan.platform.webhooks.WebhookProcessor;
import app.mizan.seed.generator.GeneratedWorld.WebhookEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ObjectNode;

/**
 * The webhook processors one event at a time (docs/spec/commerce.md 8, 15.2 OrderWebhookIT, ShipmentWebhookIT and
 * ShipmentStateMachineIT): every intermediate state of a tour shipment, out-of-order and duplicate deliveries, a
 * contradiction, the store-order guard, cancellation, the cut-over boundary, rejections and retry-later, and RLS.
 */
@PlatformDataTest
class CommerceSyncIT {

    static final String LEGIT_EDIT = "NE7204109229";

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    List<WebhookProcessor> processors;

    @Autowired
    CommerceSeedHooks seedHooks;

    TransactionTemplate transactions;

    @BeforeEach
    void setUp() {
        transactions = new TransactionTemplate(transactionManager);
    }

    @Test
    void aTourShipmentWalksThroughEveryState() {
        CommerceTestWorld t = CommerceTestWorld.create("SM01", transactions, processors);
        List<String> seen = new ArrayList<>();
        for (WebhookEvent e : CommerceTestWorld.eventsOf(List.of(LEGIT_EDIT))) {
            assertThat(t.deliver(e)).as(e.topic()).isNull();
            Map<String, Object> s = shipment(t, LEGIT_EDIT);
            seen.add(e.topic() + " -> " + (s == null ? "-" : s.get("status") + "/" + s.get("money_state") + "/"
                    + s.get("order_status")));
        }
        assertThat(seen).containsExactly(
                "orders/create -> -",
                "fulfillments/create -> CREATED/AWAITING_PICKUP/SHIPPED",
                "shipments/status -> IN_TRANSIT/IN_TRANSIT/SHIPPED",
                "shipments/cod_changed -> IN_TRANSIT/IN_TRANSIT/SHIPPED",
                "shipments/status -> OUT_FOR_DELIVERY/IN_TRANSIT/SHIPPED",
                "shipments/status -> DELIVERED/DELIVERED/DELIVERED");
        assertThat(shipment(t, LEGIT_EDIT)).containsEntry("expected_cod_minor", 73_700L)
                .containsEntry("cod_due_minor", 73_700L)
                .containsEntry("initial_cod_minor", 78_700L);
        assertThat(events(t)).containsExactly("OrderDelivered");
        assertThat(audits(t)).contains("commerce.order_received", "commerce.shipment_created",
                "commerce.shipment_status_changed", "commerce.shipment_cod_changed", "commerce.order_status_changed",
                "commerce.business_event_submitted");
    }

    @Test
    void theFinalEventFirstWaitsForTheEarlierCodChangeThenPostsOnce() {
        CommerceTestWorld t = CommerceTestWorld.create("OO01", transactions, processors);
        List<WebhookEvent> events = CommerceTestWorld.eventsOf(List.of(LEGIT_EDIT));
        WebhookEvent create = events.getFirst();
        WebhookEvent fin = events.getLast();
        assertThat(t.deliver(create)).isNull();

        assertThat(t.deliver(fin)).as("the courier creates the shipment").isNull();
        assertThat(shipment(t, LEGIT_EDIT)).containsEntry("status", "DELIVERED").containsEntry("cod_due_minor", null);
        assertThat(events(t)).as("sequences 1-3 are missing").isEmpty();

        for (WebhookEvent e : events.reversed()) {
            assertThat(t.deliver(e)).as(e.topic()).isNull();
        }
        assertThat(t.deliver(fin)).isNull();
        assertThat(shipment(t, LEGIT_EDIT)).containsEntry("status", "DELIVERED")
                .containsEntry("expected_cod_minor", 73_700L).containsEntry("cod_due_minor", 73_700L)
                .doesNotContainEntry("out_for_delivery_on", null);
        assertThat(events(t)).containsExactly("OrderDelivered");
        assertThat(this.<Long>sql(t, s -> jdbc.sql("select count(*) from commerce.v_shipment")
                .query(Long.class).single())).isEqualTo(1L);
    }

    @Test
    void theSweepPostsAGapAfterTheGracePeriod() {
        CommerceTestWorld t = CommerceTestWorld.create("SW01", transactions, processors);
        List<WebhookEvent> events = CommerceTestWorld.eventsOf(List.of(LEGIT_EDIT));
        assertThat(t.deliver(events.getFirst())).isNull();
        assertThat(t.deliver(events.getLast())).isNull();
        assertThat(shipment(t, LEGIT_EDIT)).containsEntry("cod_due_minor", null);

        // the business date (2026-12-02) is far beyond 2 business days after the November delivery
        int frozen = asSystem(transactions, t.tenant, s -> seedHooks.sweepShipments(t.entity));

        assertThat(frozen).isEqualTo(1);
        assertThat(shipment(t, LEGIT_EDIT).get("cod_due_minor")).isNotNull();
        assertThat(events(t)).containsExactly("OrderDelivered");
        assertThat(audits(t)).contains("commerce.posted_with_gap");
        assertThat((int) asSystem(transactions, t.tenant, s -> seedHooks.sweepShipments(t.entity))).isZero();
    }

    @Test
    void aContradictionIsRecordedAndAuditedButNotApplied() {
        CommerceTestWorld t = CommerceTestWorld.create("CT02", transactions, processors);
        List<WebhookEvent> events = CommerceTestWorld.eventsOf(List.of(LEGIT_EDIT));
        assertThat(t.replay(events)).isEmpty();
        ObjectNode returned = events.getLast().body().deepCopy();
        returned.put("sequence", 9);
        returned.put("status", "RETURNED");

        assertThat(t.deliver("COURIER_FEED_MOCK", LEGIT_EDIT + "#9", "shipments/status", returned)).isNull();

        assertThat(shipment(t, LEGIT_EDIT)).containsEntry("status", "DELIVERED").containsEntry("last_sequence", 4);
        assertThat(audits(t)).contains("commerce.shipment_event_rejected");
        assertThat(events(t)).containsExactly("OrderDelivered");
    }

    @Test
    void unknownPartiesAreRejectedAndUnknownOrdersRetriedLater() {
        CommerceTestWorld t = CommerceTestWorld.create("RJ01", transactions, processors);
        List<WebhookEvent> events = CommerceTestWorld.eventsOf(List.of(LEGIT_EDIT));
        WebhookEvent status = events.stream().filter(e -> e.topic().equals("shipments/status")).findFirst()
                .orElseThrow();

        RuntimeException early = t.deliver(status);
        assertThat(CommerceTestWorld.isRetryLater(early)).as(String.valueOf(early)).isTrue();

        assertThat(t.deliver(events.getFirst())).isNull();
        ObjectNode unknown = status.body().deepCopy();
        unknown.put("provider", "ACME");
        RuntimeException rejected = t.deliver("COURIER_FEED_MOCK", "x", "shipments/status", unknown);
        assertThat(rejected).isInstanceOf(CommerceRejected.class);
        assertThat(((CommerceRejected) rejected).code()).isEqualTo("unknown_party");
        assertThat(shipment(t, LEGIT_EDIT)).as("nothing of the rejected event is kept").isNull();
    }

    @Test
    void storeEventsAreGuardedByTheirUpdateTimeAndCancelCascades() {
        CommerceTestWorld t = CommerceTestWorld.create("OR01", transactions, processors);
        WebhookEvent create = CommerceTestWorld.eventsOf(List.of(LEGIT_EDIT)).getFirst();
        ObjectNode body = create.body().deepCopy();
        assertThat(t.deliver(create)).isNull();

        ObjectNode stale = body.deepCopy();
        stale.put("note", "stale");
        stale.put("updated_at", "2026-10-01T10:00:00+02:00");
        assertThat(t.deliver("SHOPIFY_MOCK", "u1", "orders/updated", stale)).isNull();
        assertThat(order(t, body.path("id").asString())).containsEntry("note", null);

        ObjectNode newer = body.deepCopy();
        newer.put("note", "gift wrap");
        newer.put("updated_at", "2026-12-01T10:00:00+02:00");
        assertThat(t.deliver("SHOPIFY_MOCK", "u2", "orders/updated", newer)).isNull();
        assertThat(order(t, body.path("id").asString())).containsEntry("note", "gift wrap");

        WebhookEvent fulfillment = CommerceTestWorld.eventsOf(List.of(LEGIT_EDIT)).get(1);
        assertThat(t.deliver(fulfillment)).isNull();
        ObjectNode cancel = body.deepCopy();
        cancel.put("updated_at", "2026-12-02T10:00:00+02:00");
        cancel.put("cancelled_at", "2026-12-02T10:00:00+02:00");
        cancel.put("cancel_reason", "customer");
        assertThat(t.deliver("SHOPIFY_MOCK", "c1", "orders/cancelled", cancel)).isNull();

        assertThat(order(t, body.path("id").asString())).containsEntry("status", "CANCELLED")
                .containsEntry("cancel_reason", "customer");
        assertThat(shipment(t, LEGIT_EDIT)).containsEntry("status", "CANCELLED")
                .containsEntry("money_state", "CANCELLED");
        assertThat(audits(t)).contains("commerce.order_cancelled", "commerce.order_updated");
    }

    @Test
    void ordersBeforeTheCutOverAreReferenceOnly() {
        CommerceTestWorld t = CommerceTestWorld.create("CO01", transactions, processors);
        ObjectNode body = CommerceTestWorld.eventsOf(List.of(LEGIT_EDIT)).getFirst().body().deepCopy();
        for (String[] variant : List.of(new String[] {"9000001", "2026-10-31T23:59:00+02:00"},
                new String[] {"9000002", "2026-11-01T00:01:00+02:00"})) {
            ObjectNode o = body.deepCopy();
            o.put("id", Long.parseLong(variant[0]));
            o.put("name", "#" + variant[0]);
            o.put("order_number", Integer.parseInt(variant[0]));
            o.put("created_at", variant[1]);
            o.put("processed_at", variant[1]);
            o.put("updated_at", variant[1]);
            assertThat(t.deliver("SHOPIFY_MOCK", variant[0], "orders/create", o)).isNull();
        }
        assertThat(order(t, "9000001")).containsEntry("reference_only", true);
        assertThat(order(t, "9000002")).containsEntry("reference_only", false);
    }

    @Test
    void anotherEntityAndAnotherTenantSeeNothing() {
        CommerceTestWorld t = CommerceTestWorld.create("RL01", transactions, processors);
        assertThat(t.replay(CommerceTestWorld.eventsOf(List.of(LEGIT_EDIT)))).isEmpty();
        java.util.UUID other = app.mizan.platform.tenancy.TestTenants.createEntity(t.tenant, "RL02");
        CommerceTestWorld stranger = CommerceTestWorld.create("RL03", transactions, processors);

        for (String view : List.of("v_order", "v_order_line", "v_shipment", "v_shipment_line", "v_cod_change")) {
            assertThat((Long) inScope(transactions, t.tenant, PrincipalKind.STAFF, List.of(other), s -> jdbc
                    .sql("select count(*) from commerce." + view).query(Long.class).single())).as(view).isZero();
            assertThat((Long) inScope(transactions, t.tenant, PrincipalKind.STAFF, List.of(t.entity), s -> jdbc
                    .sql("select count(*) from commerce." + view).query(Long.class).single())).as(view).isPositive();
            assertThat((Long) asSystem(transactions, stranger.tenant, s -> jdbc
                    .sql("select count(*) from commerce." + view).query(Long.class).single())).as(view).isZero();
        }
        assertThat(this.<Boolean>sql(t, s -> jdbc.sql(
                        "select customer_name_enc is not null and customer_phone_bidx is not null"
                                + " and customer_label not like '%@%' from commerce.sales_order limit 1")
                .query(Boolean.class).single())).isTrue();
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    private Map<String, Object> shipment(CommerceTestWorld t, String awb) {
        return sql(t, s -> jdbc.sql("""
                        select v.status, v.money_state, v.expected_cod_minor, v.cod_due_minor, v.initial_cod_minor,
                               v.last_sequence, v.delivered_on, v.out_for_delivery_on, o.status as order_status
                        from commerce.v_shipment v join commerce.v_order o on o.id = v.order_id
                        where v.awb_normalized = :awb
                        """)
                .param("awb", awb).query().listOfRows().stream().findFirst().orElse(null));
    }

    private Map<String, Object> order(CommerceTestWorld t, String externalId) {
        return sql(t, s -> jdbc.sql("""
                        select o.status, o.reference_only, o.cancel_reason, b.note
                        from commerce.v_order o join commerce.sales_order b on b.id = o.id
                        where o.external_id = :id
                        """)
                .param("id", externalId).query().singleRow());
    }

    private List<String> events(CommerceTestWorld t) {
        return sql(t, s -> jdbc.sql("select event_type from ledger.v_business_event where entity_id = :e")
                .param("e", t.entity).query(String.class).list());
    }

    private List<String> audits(CommerceTestWorld t) {
        return sql(t, s -> jdbc.sql("select action from audit_event where tenant_id = :t")
                .param("t", t.tenant).query(String.class).list());
    }

    private <T> T sql(CommerceTestWorld t, TransactionCallback<T> work) {
        return asSystem(transactions, t.tenant, work);
    }
}
