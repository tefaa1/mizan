package app.mizan.profitability;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.session;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.profitability.internal.MarginService;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Order margins end to end over upstream rows inserted directly (SPEC 4.1; docs/spec/r2c.md 12.2 item 1, 12.3
 * MarginApiIT): the jobs write {@code profit.order_margin}, an incremental run equals a rebuild, E3 GROUP / ROLLUP /
 * CUBE equal a Java aggregation of the same rows, E4 and its problems, entity isolation.
 */
@PlatformDataTest
class MarginFlowIT {

    static final LocalDate DAY = LocalDate.of(2026, 11, 26);

    @Autowired
    MockMvc mvc;
    @Autowired
    JsonMapper json;
    @Autowired
    TransactionTemplate transactions;
    @Autowired
    MarginService margins;

    final JdbcClient owner = TestcontainersConfiguration.ownerJdbc();
    UUID tenant;
    UUID entity;
    UUID user;
    UUID nile;
    UUID delivered;
    UUID pending;

    @BeforeEach
    void setUp() {
        tenant = createTenant("REAL");
        user = createUser(tenant, "owner", "Laila Owner");
        entity = createEntity(tenant, "EG01");
        nile = Ids.newId();
        owner.sql("insert into party (id, tenant_id, kind, code, name_en, name_ar) values (:id, :t, 'PROVIDER', 'NILE', 'Nile', 'Nile')")
                .param("id", nile).param("t", tenant).update();
        delivered = order("#SB9001", "COD", "DELIVERED");
        UUID l1 = line(delivered, 1, "SKU-A", 2, 570);
        UUID l2 = line(delivered, 2, "SKU-B", 1, 570);
        UUID shipment = shipment(delivered, "NL-1001", "DELIVERED");
        String payload = """
                {"orderId": "%s", "shipmentId": "%s", "awb": "NL-1001", "shippingNetMinor": 0, "lines": [
                 {"orderLineId": "%s", "sku": "SKU-A", "qty": 2, "deliveredQty": 2, "netMinor": 1000, "costMinor": 640},
                 {"orderLineId": "%s", "sku": "SKU-B", "qty": 1, "deliveredQty": 1, "netMinor": 500, "costMinor": 210}]}
                """.formatted(delivered, shipment, l1, l2);
        owner.sql("""
                        insert into ledger.business_event (id, tenant_id, entity_id, event_type, event_key, document_date,
                            source_module, source_type, source_id, payload, status, posted_at, created_at)
                        values (:id, :t, :e, 'OrderDelivered', :k, :d, 'commerce', 'shipment', :s, cast(:p as jsonb),
                                'POSTED', now(), now())
                        """)
                .param("id", Ids.newId()).param("t", tenant).param("e", entity).param("k", "OrderDelivered:" + shipment)
                .param("d", DAY).param("s", shipment).param("p", payload).update();
        pending = order("#SB9002", "PREPAID", "OPEN");
        line(pending, 1, "SKU-A", 1, 570);
        asSystem(transactions, tenant, s -> {
            margins.ordersChanged(entity, List.of(delivered, pending));
            return null;
        });
    }

    UUID order(String number, String method, String status) {
        UUID id = Ids.newId();
        Timestamp at = Timestamp.from(Instant.parse("2026-11-26T08:00:00Z"));
        owner.sql("""
                        insert into commerce.sales_order (id, tenant_id, entity_id, source, channel, external_id,
                            order_number, ordered_at, ordered_on, payment_method, status, reference_only, currency,
                            subtotal_minor, tax_minor, total_minor, source_updated_at, created_at, updated_at)
                        values (:id, :t, :e, 'SEED', 'SHOPIFY', :ext, :n, :at, :on, :m, :st, false, 'EGP', 0, 0, 0,
                                :at, :at, :at)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("ext", "ext-" + number)
                .param("n", number).param("at", at).param("on", DAY).param("m", method).param("st", status).update();
        return id;
    }

    UUID line(UUID order, int no, String sku, int qty, long unitGross) {
        UUID id = Ids.newId();
        long gross = qty * unitGross;
        long vat = gross * 14 / 114;
        owner.sql("""
                        insert into commerce.sales_order_line (id, tenant_id, entity_id, order_id, line_no, sku, title, qty,
                            unit_price_minor, gross_minor, vat_minor, net_minor, tax_code, vat_rate_bp, created_at)
                        values (:id, :t, :e, :o, :no, :sku, :sku, :qty, :u, :g, :v, :net, 'VAT_STD', 1400, now())
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("o", order).param("no", no)
                .param("sku", sku).param("qty", qty).param("u", unitGross).param("g", gross).param("v", vat)
                .param("net", gross - vat).update();
        return id;
    }

    UUID shipment(UUID order, String awb, String status) {
        UUID id = Ids.newId();
        owner.sql("""
                        insert into commerce.shipment (id, tenant_id, entity_id, order_id, awb, kind, status,
                            provider_party_id, carrier_party_id, currency, initial_cod_minor, cod_history, last_sequence, final_sequence, picked_up_on,
                            delivered_on, reference_only, created_at, updated_at)
                        values (:id, :t, :e, :o, :awb, 'FORWARD', :st, :p, :p, 'EGP', 1710, '[]'::jsonb, 1, 1, :d, :d, false,
                                now(), now())
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("o", order).param("awb", awb)
                .param("st", status).param("p", nile).param("d", DAY).update();
        return id;
    }

    List<Map<String, Object>> rows() {
        return owner.sql("""
                        select order_key, line_key, component, provenance, amount_minor, outcome, payment_method,
                               payment_class, provider_party_id, delivered_qty, sources::text
                        from profit.order_margin where entity_id = :e order by order_key, line_key, component
                        """)
                .param("e", entity).query().listOfRows();
    }

    long sum(String where) {
        return owner.sql("select coalesce(sum(amount_minor), 0) from profit.order_margin where entity_id = :e and "
                + where).param("e", entity).query(Long.class).single();
    }

    JsonNode getJson(String path, int expected, String... params) throws Exception {
        MockHttpServletRequestBuilder request = get(path)
                .with(session(tenant, user, List.of(entity), "profitability:read"));
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        String body = mvc.perform(request).andExpect(status().is(expected)).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body);
    }

    @Test
    void jobsWriteActualAndEstimatedRowsAndIncrementalEqualsRebuild() {
        assertThat(sum("order_id = '" + delivered + "' and component = 'REVENUE' and provenance = 'ACTUAL'"))
                .isEqualTo(1500);
        assertThat(sum("order_id = '" + delivered + "' and component = 'COGS'")).isEqualTo(-850);
        assertThat(sum("order_id = '" + pending + "' and component = 'REVENUE' and provenance = 'ESTIMATED'"))
                .isEqualTo(500);
        assertThat(owner.sql("select distinct payment_class || '/' || payment_method || '/' || outcome from profit.order_margin where order_id = :o")
                .param("o", pending).query(String.class).list()).containsExactly("PREPAID/CARD/PENDING");
        List<Map<String, Object>> before = rows();
        asSystem(transactions, tenant, s -> {
            margins.ordersChanged(entity, List.of(delivered));
            margins.rebuild(entity, DAY.minusDays(30), DAY.plusDays(1));
            return null;
        });
        assertThat(rows()).isEqualTo(before);
    }

    @Test
    void cubeEqualsAJavaAggregationOfTheSameRows() throws Exception {
        JsonNode group = getJson("/api/profitability/margins", 200, "from", "2026-11-01", "to", "2026-11-30",
                "dims", "paymentClass");
        Map<String, Long> expected = new HashMap<>();
        for (Map<String, Object> r : rows()) {
            expected.merge((String) r.get("payment_class"), ((Number) r.get("amount_minor")).longValue(), Long::sum);
        }
        assertThat(group.get("rows")).hasSize(2);
        for (JsonNode row : group.get("rows")) {
            assertThat(row.get("contributionMinor").asLong())
                    .isEqualTo(expected.get(row.get("keys").get("paymentClass").asString()));
        }
        assertThat(group.get("totals").get("contributionMinor").asLong())
                .isEqualTo(expected.values().stream().mapToLong(Long::longValue).sum());
        assertThat(group.get("totals").get("orders").asLong()).isEqualTo(2);
        assertThat(group.get("totals").get("estimatedMinor").asLong()).isPositive();

        JsonNode cube = getJson("/api/profitability/margins", 200, "from", "2026-11-01", "to", "2026-11-30",
                "dims", "provider,paymentMethod", "mode", "CUBE");
        // providers {NILE, null} x methods {COD, CARD}: (NILE,COD), (null,CARD), 2 + 2 subtotals, 1 grand total
        long grand = 0;
        int all = 0;
        for (JsonNode row : cube.get("rows")) {
            if (row.get("grouping").get("provider").asBoolean() && row.get("grouping").get("paymentMethod").asBoolean()) {
                grand = row.get("contributionMinor").asLong();
                all++;
            }
        }
        assertThat(all).isEqualTo(1);
        assertThat(grand).isEqualTo(cube.get("totals").get("contributionMinor").asLong());
        assertThat(cube.get("rows")).hasSize(7);
        boolean nileRow = false;
        for (JsonNode row : cube.get("rows")) {
            JsonNode p = row.get("keys").get("provider");
            if (p != null && p.isObject() && "NILE".equals(p.get("code").asString())
                    && !row.get("grouping").get("paymentMethod").asBoolean()) {
                nileRow = true;
                assertThat(row.get("keys").get("paymentMethod").asString()).isEqualTo("COD");
                assertThat(row.get("marginBp").isNull()).isFalse();
            }
        }
        assertThat(nileRow).isTrue();

        JsonNode rollup = getJson("/api/profitability/margins", 200, "from", "2026-11-01", "to", "2026-11-30",
                "dims", "channel,sku", "mode", "ROLLUP");
        // (SHOPIFY, SKU-A), (SHOPIFY, SKU-B), (SHOPIFY, all), (all, all)
        assertThat(rollup.get("rows")).hasSize(4);

        getJson("/api/profitability/margins", 400, "from", "2026-11-01", "to", "2026-11-30", "dims", "colour");
        getJson("/api/profitability/margins", 400, "from", "2026-11-30", "to", "2026-11-01", "dims", "sku");
    }

    @Test
    void orderDrillDownShowsComponentsWithProvenance() throws Exception {
        JsonNode d = getJson("/api/profitability/orders/ORDER:" + delivered, 200);
        assertThat(d.get("orderNumber").asString()).isEqualTo("#SB9001");
        assertThat(d.get("outcome").asString()).isEqualTo("DELIVERED");
        assertThat(d.get("provider").get("code").asString()).isEqualTo("NILE");
        assertThat(d.get("lines")).hasSize(2);
        assertThat(d.get("totals").get("revenueMinor").asLong()).isEqualTo(1500);
        assertThat(d.get("totalMarginMinor").asLong()).isEqualTo(650);
        JsonNode first = d.get("lines").get(0).get("components").get(0);
        assertThat(first.get("provenance").asString()).isEqualTo("ACTUAL");
        assertThat(first.get("sources").get(0).get("ref").asString()).startsWith("OrderDelivered:");
        getJson("/api/profitability/orders/ORDER:" + UUID.randomUUID(), 404);
        mvc.perform(get("/api/profitability/orders/ORDER:" + delivered)
                        .with(session(tenant, user, List.of(entity), "reports:read")))
                .andExpect(status().isForbidden());
        assertThat(getJson("/api/profitability/orders/ORDER:" + UUID.randomUUID(), 404).get("code").asString())
                .isEqualTo("order_margin_not_found");
    }

    @Test
    void anotherEntityDoesNotSeeTheRows() throws Exception {
        UUID other = createEntity(tenant, "EG02");
        JsonNode cube = mvcJson(other);
        assertThat(cube.get("rows")).isEmpty();
        assertThat(cube.get("totals").get("contributionMinor").asLong()).isZero();
    }

    JsonNode mvcJson(UUID otherEntity) throws Exception {
        String body = mvc.perform(get("/api/profitability/margins")
                        .with(session(tenant, user, List.of(otherEntity), "profitability:read"))
                        .header("X-Mizan-Entity", otherEntity.toString())
                        .param("from", "2026-11-01").param("to", "2026-11-30").param("dims", "channel"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("GROUP")).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body);
    }
}
