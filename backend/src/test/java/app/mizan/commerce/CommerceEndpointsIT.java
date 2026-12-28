package app.mizan.commerce;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.session;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.webhooks.WebhookProcessor;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.WorldFiles;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The cut-over backfill (docs/spec/commerce.md 9, 15.2 BackfillIT) and the five REST endpoints (11, 15.2
 * CommerceEndpointsIT) on a tenant holding the R1 tour's November shipments and the 176 reference-only backfill orders:
 * keyset cursors without gaps or duplicates, the filters, 404 across entities, {@code X-Mizan-Entity}, the products'
 * effective cost and the money journey.
 */
@PlatformDataTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CommerceEndpointsIT {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    List<WebhookProcessor> processors;

    @Autowired
    ReferenceOrderBackfill backfill;

    @Autowired
    ProductCatalog catalog;

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    TransactionTemplate transactions;
    CommerceTestWorld t;
    UUID user;
    UUID otherEntity;
    List<BackfillRecord> records;
    BackfillResult first;
    BackfillResult second;

    @BeforeAll
    void build() {
        transactions = new TransactionTemplate(transactionManager);
        t = CommerceTestWorld.create("EP01", transactions, processors);
        GeneratedWorld world = CommerceTestWorld.world();
        String jsonl = new String(WorldFiles.render(world).get(WorldFiles.BACKFILL), StandardCharsets.UTF_8);
        records = new ArrayList<>();
        for (String line : jsonl.split("\n")) {
            if (!line.isBlank()) {
                JsonNode n = json.readTree(line);
                records.add(new BackfillRecord(n.get("order"), n.get("shipment")));
            }
        }
        first = asSystem(transactions, t.tenant, s -> backfill.importReferenceOrders(t.entity, records));
        second = asSystem(transactions, t.tenant, s -> backfill.importReferenceOrders(t.entity, records));
        assertThat(t.replay(CommerceTestWorld.eventsOf(NovemberReplayIT.TOUR))).isEmpty();
        asSystem(transactions, t.tenant, s -> {
            catalog.upsertProducts(world.products().stream().map(p -> new ProductUpsert(p.sku(), p.nameEn(),
                    p.nameAr(), null, p.grams(), null, p.priceMinor(), "EGP")).toList());
            catalog.recordCosts(t.entity, world.products().stream().map(p -> new ProductCostEntry(p.sku(),
                    LocalDate.of(2026, 1, 1), p.unitCostMinor(), "EGP", ProductCostSource.SEED, "test")).toList());
            return null;
        });
        user = createUser(t.tenant, "analyst", "Endpoint Analyst");
        otherEntity = createEntity(t.tenant, "EP02");
    }

    // --- backfill ------------------------------------------------------------------------------------------------------

    @Test
    void theBackfillImportsEveryReferenceOrderOnceAndPostsNothing() {
        assertThat(records).hasSize(176);
        assertThat(first.ordersImported()).isEqualTo(176);
        assertThat(first.shipmentsImported()).isEqualTo(176);
        assertThat(first.rejected()).isEmpty();
        assertThat(second.alreadyPresent()).isEqualTo(176);
        assertThat(second.ordersImported()).isZero();

        Map<String, Object> facts = asSystem(transactions, t.tenant, s -> jdbc.sql("""
                        select count(*) filter (where o.reference_only) as reference_orders,
                               (select count(*) from commerce.v_shipment v where v.reference_only) as reference_shipments,
                               (select count(*) from commerce.v_shipment v where v.reference_only
                                  and (v.cod_due_minor is null or v.business_event_key is not null)) as unpriced,
                               (select count(*) from ledger.v_business_event e join commerce.v_shipment v
                                  on v.id = e.source_id where v.reference_only) as events
                        from commerce.v_order o
                        """)
                .query().singleRow());
        assertThat(facts).containsEntry("reference_orders", 176L).containsEntry("reference_shipments", 176L)
                .containsEntry("unpriced", 0L).containsEntry("events", 0L);
        for (BackfillRecord r : records) {
            String awb = r.shipment().path("awb").asString();
            assertThat((Long) asSystem(transactions, t.tenant, s -> jdbc.sql(
                            "select count(*) from commerce.v_shipment where awb_normalized = :awb")
                    .param("awb", Awb.normalize(awb)).query(Long.class).single())).as(awb).isEqualTo(1L);
        }
    }

    @Test
    void aBackfillRecordOnOrAfterTheCutOverIsRejected() {
        ObjectNode late = (ObjectNode) records.getFirst().order().deepCopy();
        late.put("id", 8_800_001L);
        late.put("name", "#8800001");
        late.put("created_at", "2026-11-01T09:00:00+02:00");
        late.put("processed_at", "2026-11-01T09:00:00+02:00");
        BackfillResult result = asSystem(transactions, t.tenant,
                s -> backfill.importReferenceOrders(t.entity, List.of(new BackfillRecord(late, null))));
        assertThat(result.ordersImported()).isZero();
        assertThat(result.rejected()).singleElement().asString().contains("on_or_after_cut_over");
    }

    // --- endpoints -----------------------------------------------------------------------------------------------------

    @Test
    void orderPagesNeitherRepeatNorSkipAndFiltersApply() throws Exception {
        long total = asSystem(transactions, t.tenant,
                s -> jdbc.sql("select count(*) from commerce.v_order").query(Long.class).single());
        List<String> ids = pageThrough("/api/orders", 17, Map.of());
        assertThat(ids).hasSize((int) total).doesNotHaveDuplicates();

        assertThat(pageThrough("/api/orders", 200, Map.of("referenceOnly", "true"))).hasSize(176);
        assertThat(pageThrough("/api/orders", 200, Map.of("status", "CANCELLED"))).isEmpty();
        assertThat(pageThrough("/api/orders", 200, Map.of("from", "2026-11-01", "to", "2026-11-30")))
                .hasSize((int) total - 176);

        JsonNode byAwb = read(get("/api/orders").param("q", "ne-7204109229"));
        assertThat(byAwb.path("items")).hasSize(1);
        JsonNode summary = byAwb.path("items").get(0);
        assertThat(summary.path("forwardShipment").path("awb").asString()).isEqualTo("NE7204109229");
        assertThat(summary.path("customerLabel").asString()).contains("···");

        JsonNode detail = read(get("/api/orders/" + summary.path("id").asString()));
        assertThat(detail.path("lines")).isNotEmpty();
        assertThat(detail.path("shipments")).hasSize(1);
        assertThat(detail.path("lines").get(0).path("deliveredQty").asInt()).isPositive();
        assertThat(detail.path("version").isInt()).isTrue();
    }

    @Test
    void shipmentPagesAndFilters() throws Exception {
        List<String> ids = pageThrough("/api/shipments", 13, Map.of());
        assertThat(ids).hasSize(176 + NovemberReplayIT.TOUR.size()).doesNotHaveDuplicates();
        assertThat(pageThrough("/api/shipments", 50, Map.of("kind", "RETURN_PICKUP"))).hasSize(2);
        assertThat(pageThrough("/api/shipments", 50, Map.of("referenceOnly", "false")))
                .hasSize(NovemberReplayIT.TOUR.size());
        assertThat(pageThrough("/api/shipments", 50,
                Map.of("status", "PARTIALLY_DELIVERED", "referenceOnly", "false"))).hasSize(1);
        assertThat(pageThrough("/api/shipments", 50, Map.of("awb", "NE 7204109289"))).hasSize(1);
        assertThat(pageThrough("/api/shipments", 50, Map.of("q", "NE7204109141"))).hasSize(1);
        assertThat(pageThrough("/api/shipments", 200, Map.of("moneyState", "AWAITING_PICKUP"))).isEmpty();
        assertThat(pageThrough("/api/shipments", 200, Map.of("from", "2026-11-01")))
                .hasSize(NovemberReplayIT.TOUR.size());
    }

    @Test
    void theMoneyJourneyOfADeliveredOrder() throws Exception {
        String id = read(get("/api/shipments").param("awb", "NE7204109229")).path("items").get(0).path("id")
                .asString();

        JsonNode journey = read(get("/api/shipments/" + id + "/money-journey"));

        assertThat(journey.path("openItemKey").asString()).isEqualTo("SHIPMENT:NE7204109229");
        assertThat(journey.path("shipment").path("codDueMinor").asLong()).isEqualTo(73_700L);
        assertThat(journey.path("businessEvent").path("eventType").asString()).isEqualTo("OrderDelivered");
        assertThat(journey.path("businessEvent").path("status").asString()).isEqualTo("PENDING");
        assertThat(journey.path("codChanges")).hasSize(1);
        assertThat(journey.path("codChanges").get(0).path("beforeOutForDelivery").asBoolean()).isTrue();
        assertThat(journey.path("timeline")).hasSize(3);
        assertThat(journey.path("lines")).isNotEmpty();
        List<String> steps = new ArrayList<>();
        journey.path("steps").forEach(s -> steps.add(s.path("stage").asString() + ":" + s.path("state").asString()));
        assertThat(steps).containsExactly("ORDERED:DONE", "PICKED_UP:DONE", "OUT_FOR_DELIVERY:DONE", "DELIVERED:DONE",
                "POSTED:CURRENT", "REMITTED:PENDING", "BANKED:PENDING");

        String reference = read(get("/api/shipments").param("referenceOnly", "true").param("limit", "1"))
                .path("items").get(0).path("id").asString();
        JsonNode old = read(get("/api/shipments/" + reference + "/money-journey"));
        assertThat(old.path("businessEvent").isNull() || old.path("businessEvent").isMissingNode()).isTrue();
        assertThat(old.path("steps").get(4).path("state").asString()).isEqualTo("SKIPPED");
    }

    @Test
    void anotherEntitysIdsAreNotFound() throws Exception {
        String orderId = read(get("/api/orders").param("limit", "1")).path("items").get(0).path("id").asString();
        String shipmentId = read(get("/api/shipments").param("limit", "1")).path("items").get(0).path("id")
                .asString();
        RequestPostProcessor both = session(t.tenant, user, List.of(t.entity, otherEntity), "commerce:read");

        mvc.perform(get("/api/orders/" + orderId).with(both).header("X-Mizan-Entity", otherEntity.toString()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("order_not_found"));
        mvc.perform(get("/api/shipments/" + shipmentId + "/money-journey").with(both)
                        .header("X-Mizan-Entity", otherEntity.toString()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("shipment_not_found"));
        mvc.perform(get("/api/orders").with(both).header("X-Mizan-Entity", otherEntity.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/orders/" + orderId).with(both).header("X-Mizan-Entity", t.entity.toString()))
                .andExpect(status().isOk());
    }

    @Test
    void productsCarryTheEntitysCurrentCost() throws Exception {
        GeneratedWorld.Product p = CommerceTestWorld.world().products().getFirst();
        JsonNode page = read(get("/api/products").param("q", p.sku().toLowerCase()));
        assertThat(page.path("total").asLong()).isPositive();
        JsonNode item = page.path("items").get(0);
        assertThat(item.path("sku").asString()).isEqualTo(p.sku());
        assertThat(item.path("unitCostMinor").asLong()).isEqualTo(p.unitCostMinor());
        assertThat(item.path("costEffectiveFrom").asString()).isEqualTo("2026-01-01");

        JsonNode other = read(get("/api/products").param("q", p.sku()), otherEntity);
        assertThat(other.path("items").get(0).path("unitCostMinor").asLong(-1)).isEqualTo(-1L);

        JsonNode all = read(get("/api/products").param("size", "3").param("page", "1"));
        assertThat(all.path("items")).hasSize(3);
        assertThat(all.path("total").asLong()).isGreaterThanOrEqualTo(CommerceTestWorld.world().products().size());
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    private List<String> pageThrough(String path, int limit, Map<String, String> params) throws Exception {
        List<String> ids = new ArrayList<>();
        Set<String> cursors = new HashSet<>();
        String cursor = null;
        do {
            MockHttpServletRequestBuilder request = get(path).param("limit", String.valueOf(limit));
            params.forEach(request::param);
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            JsonNode page = read(request);
            page.path("items").forEach(i -> ids.add(i.path("id").asString()));
            assertThat(page.path("items").size()).isLessThanOrEqualTo(limit);
            cursor = page.path("nextCursor").isNull() || page.path("nextCursor").isMissingNode() ? null
                    : page.path("nextCursor").asString();
            assertThat(cursor == null || cursors.add(cursor)).isTrue();
        } while (cursor != null);
        return ids;
    }

    private JsonNode read(MockHttpServletRequestBuilder request) throws Exception {
        return read(request, t.entity);
    }

    private JsonNode read(MockHttpServletRequestBuilder request, UUID entity) throws Exception {
        String body = mvc.perform(request.with(session(t.tenant, user, List.of(t.entity, otherEntity),
                                "commerce:read"))
                        .header("X-Mizan-Entity", entity.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body);
    }
}
