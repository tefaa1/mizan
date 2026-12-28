package app.mizan.commerce;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.inScope;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.PrincipalKind;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The commerce contract (docs/spec/commerce.md 15.2): the migrations apply, the SPEC 4.4 views exist with their columns
 * and project the base tables as specified, every commerce relation is protected by row level security, the
 * application role has only the grants it needs, the clone steps copy every commerce row of a seed into a sandbox with
 * remapped ids, and the five R1 endpoints are documented, guarded by {@code commerce:read} and answer.
 */
@PlatformDataTest
class CommerceContractIT {

    /** SPEC 4.4 columns after tenant_id and entity_id, in SPEC order. */
    static final Map<String, List<String>> SPEC_VIEWS = new LinkedHashMap<>();

    static {
        SPEC_VIEWS.put("v_order", List.of("id", "order_number", "external_id", "channel", "ordered_at",
                "payment_method", "currency", "total_minor", "status", "reference_only"));
        SPEC_VIEWS.put("v_shipment", List.of("id", "order_id", "order_number", "awb", "awb_normalized",
                "provider_party_id", "carrier_party_id", "kind", "status", "money_state", "expected_cod_minor",
                "final_cod_minor", "declared_weight_grams", "zone", "picked_up_on", "out_for_delivery_on",
                "delivered_on", "returned_on", "reference_only", "currency"));
        SPEC_VIEWS.put("v_shipment_line", List.of("shipment_id", "order_line_id", "sku", "qty", "delivered_qty",
                "gross_minor", "unit_cost_minor"));
        SPEC_VIEWS.put("v_cod_change", List.of("shipment_id", "seq", "source", "old_minor", "new_minor", "changed_at",
                "before_out_for_delivery"));
    }

    static final List<String> TABLES = List.of("product", "product_cost", "sales_order", "sales_order_line",
            "shipment", "shipment_line");

    static final List<String> ENTITY_OWNED = List.of("product_cost", "sales_order", "sales_order_line", "shipment",
            "shipment_line");

    /** R2a tables (V39_3); their lanes add them to the checks above when they write data. */
    static final List<String> R2_TABLES = List.of("customer_refund");

    static final List<String> VIEWS = List.of("v_cod_change", "v_order", "v_order_line", "v_product",
            "v_product_cost", "v_shipment", "v_shipment_line",
            // R2a / R2c contract views (V39_3, V39_7)
            "v_customer_refund", "v_issued_document_ref", "v_order_attribute", "v_payment_transaction",
            "v_product_cost_history");

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    MockMvc mvc;

    TransactionTemplate transactions;

    @BeforeEach
    void setUp() {
        transactions = new TransactionTemplate(transactionManager);
    }

    // --- schema --------------------------------------------------------------------------------------------------------

    @Test
    void theCommerceMigrationsAreApplied() {
        List<String> applied = owner().sql("""
                        select version from flyway_schema_history
                        where version in ('30', '31', '32') and success order by installed_rank
                        """)
                .query(String.class).list();

        assertThat(applied).containsExactly("30", "31", "32");
        assertThat(relations("r")).containsExactlyInAnyOrderElementsOf(
                java.util.stream.Stream.concat(TABLES.stream(), R2_TABLES.stream()).toList());
        assertThat(relations("v")).containsExactlyInAnyOrderElementsOf(VIEWS);
    }

    @Test
    void theSpecViewsStartWithTheSpecColumnsInSpecOrder() {
        for (Map.Entry<String, List<String>> view : SPEC_VIEWS.entrySet()) {
            List<String> expected = new java.util.ArrayList<>(List.of("tenant_id", "entity_id"));
            expected.addAll(view.getValue());

            assertThat(columns(view.getKey())).as("commerce." + view.getKey())
                    .startsWith(expected.toArray(String[]::new));
        }
        assertThat(columns("v_product")).as("tenant-wide catalog").startsWith("tenant_id", "id", "sku")
                .doesNotContain("entity_id");
        assertThat(columns("v_product_cost")).startsWith("tenant_id", "entity_id", "id", "product_id", "sku",
                "effective_from", "effective_to");
        assertThat(columns("v_order_line")).startsWith("tenant_id", "entity_id", "id", "order_id")
                .contains("shipped_qty", "delivered_qty", "returned_qty");
        assertThat(columns("v_order")).as("personal data stays in the base table")
                .noneMatch(column -> column.endsWith("_enc") || column.endsWith("_bidx"));
    }

    @Test
    void everyCommerceViewIsSecurityInvokerAndReadOnlyForTheApplication() {
        for (String view : VIEWS) {
            String name = "commerce." + view;
            Boolean invoker = owner().sql("""
                            select coalesce('security_invoker=true' = any (c.reloptions), false)
                            from pg_class c where c.oid = cast(:name as regclass)
                            """)
                    .param("name", name).query(Boolean.class).single();

            assertThat(invoker).as(name + " is security_invoker").isTrue();
            assertThat(privilege(name, "SELECT")).as(name + " SELECT").isTrue();
            for (String write : List.of("INSERT", "UPDATE", "DELETE", "TRUNCATE")) {
                assertThat(privilege(name, write)).as(name + " " + write).isFalse();
            }
        }
    }

    @Test
    void everyCommerceTableForcesTheTenantPolicyAndEntityOwnedTablesTheEntityPolicy() {
        for (String table : TABLES) {
            String name = "commerce." + table;
            Map<String, Object> rls = owner().sql("""
                            select c.relrowsecurity as enabled, c.relforcerowsecurity as forced,
                                   exists (select 1 from pg_policy p where p.polrelid = c.oid
                                             and p.polname = 'tenant_isolation' and p.polpermissive) as tenant_policy,
                                   exists (select 1 from pg_policy p where p.polrelid = c.oid
                                             and p.polname = 'entity_scope' and not p.polpermissive) as entity_policy,
                                   (select count(*) from pg_policy p where p.polrelid = c.oid and p.polpermissive)
                                       as permissive_policies,
                                   exists (select 1 from pg_attribute a where a.attrelid = c.oid
                                             and a.attname = 'entity_id' and not a.attisdropped) as has_entity_id
                            from pg_class c where c.oid = cast(:name as regclass)
                            """)
                    .param("name", name).query().singleRow();

            assertThat(rls).as(name)
                    .containsEntry("enabled", true)
                    .containsEntry("forced", true)
                    .containsEntry("tenant_policy", true)
                    .containsEntry("permissive_policies", 1L)
                    .containsEntry("has_entity_id", ENTITY_OWNED.contains(table))
                    .containsEntry("entity_policy", ENTITY_OWNED.contains(table));
        }
    }

    @Test
    void theApplicationRoleHasOnlyTheGrantsItNeeds() {
        for (String table : TABLES) {
            String name = "commerce." + table;
            assertThat(privilege(name, "SELECT")).as(name + " SELECT").isTrue();
            assertThat(privilege(name, "INSERT")).as(name + " INSERT").isTrue();
            assertThat(privilege(name, "UPDATE")).as(name + " UPDATE").isEqualTo(!table.equals("product_cost"));
            assertThat(privilege(name, "DELETE")).as(name + " DELETE").isEqualTo(table.equals("sales_order_line"));
            assertThat(privilege(name, "TRUNCATE")).as(name + " TRUNCATE").isFalse();
        }
    }

    @Test
    void theSqlNormalisationMatchesItsJavaTwin() {
        for (String raw : List.of("NE7204107825", " ne-720 410 7825 ", "#SB7510", "NE٧٢٠٤١٠٧٨٢٥", "LT۵۱۳۲۰۲۶۵۱",
                "ＳＷ４０３２０５３３", "‏SW-4032 0533", "cp/880.418_553", " -#/ ", "رقم", "")) {
            String sql = jdbc.sql("select commerce.fn_normalize_awb(:raw)").param("raw", raw)
                    .query(String.class).optional().orElse(null);

            assertThat(sql).as("'" + raw + "'").isEqualTo(Awb.normalize(raw));
        }
    }

    // --- projection, isolation, clone ----------------------------------------------------------------------------------

    @Test
    void theViewsProjectTheBaseTablesUnderTheCallersScope() {
        Fixture f = Fixture.create();

        asSystem(transactions, f.tenant, status -> {
            Map<String, Object> forward = jdbc.sql("""
                            select order_number, awb_normalized, kind, status, money_state, expected_cod_minor,
                                   final_cod_minor, provider_code, carrier_code, open_item_key, business_event_type,
                                   business_event_key, reference_only
                            from commerce.v_shipment where id = :id
                            """)
                    .param("id", f.forward).query().singleRow();
            assertThat(forward)
                    .containsEntry("order_number", "SB8240")
                    .containsEntry("awb_normalized", "NE7204109229")
                    .containsEntry("kind", "FORWARD")
                    .containsEntry("money_state", "DELIVERED")
                    .as("the change after out-for-delivery does not count").containsEntry("expected_cod_minor", 72_700L)
                    .containsEntry("final_cod_minor", 70_000L)
                    .containsEntry("provider_code", "NILE")
                    .containsEntry("carrier_code", "NILE")
                    .containsEntry("open_item_key", "SHIPMENT:NE7204109229")
                    .containsEntry("business_event_type", "OrderDelivered")
                    .containsEntry("business_event_key", "OrderDelivered:" + f.forward)
                    .containsEntry("reference_only", false);

            assertThat(jdbc.sql("""
                            select awb_normalized, money_state, expected_cod_minor, business_event_key
                            from commerce.v_shipment where id in (:exchange, :created) order by awb_normalized
                            """)
                    .param("exchange", f.exchange).param("created", f.created)
                    .query((rs, n) -> tuple(rs.getString(1), rs.getString(2), rs.getObject(3), rs.getString(4)))
                    .list())
                    .containsExactly(
                            tuple("NE7204109300", "IN_TRANSIT", 3_000L, null),
                            tuple("NE7204109301", "AWAITING_PICKUP", null, null));

            assertThat(jdbc.sql("""
                            select seq, source, old_minor, new_minor, before_out_for_delivery
                            from commerce.v_cod_change where shipment_id = :id order by seq
                            """)
                    .param("id", f.forward)
                    .query((rs, n) -> tuple(rs.getInt(1), rs.getString(2), rs.getLong(3), rs.getLong(4),
                            rs.getBoolean(5)))
                    .list())
                    .containsExactly(
                            tuple(2, "COURIER_DASHBOARD", 77_700L, 72_700L, true),
                            tuple(4, "COURIER_DASHBOARD", 72_700L, 70_000L, false));

            assertThat(jdbc.sql("""
                            select sku, shipped_qty, delivered_qty, returned_qty
                            from commerce.v_order_line where order_id = :order order by line_no
                            """)
                    .param("order", f.order)
                    .query((rs, n) -> tuple(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4))).list())
                    .containsExactly(tuple("SB-CLN-001", 1L, 1L, 0L), tuple("SB-TNR-001", 2L, 2L, 0L));

            assertThat(jdbc.sql("""
                            select sku, direction, delivered_qty, delivered_gross_minor, unit_cost_minor, currency
                            from commerce.v_shipment_line where shipment_id = :id order by line_no
                            """)
                    .param("id", f.forward)
                    .query((rs, n) -> tuple(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getLong(4),
                            rs.getLong(5), rs.getString(6))).list())
                    .containsExactly(tuple("SB-CLN-001", "OUT", 1, 23_187L, 7_100L, "EGP"),
                            tuple("SB-TNR-001", "OUT", 2, 44_513L, 6_655L, "EGP"));

            assertThat(jdbc.sql("""
                            select sku, effective_from, effective_to, revision, unit_cost_minor
                            from commerce.v_product_cost order by sku, effective_from
                            """)
                    .query((rs, n) -> tuple(rs.getString(1), rs.getObject(2, LocalDate.class),
                            rs.getObject(3, LocalDate.class), rs.getInt(4), rs.getLong(5))).list())
                    .as("the latest revision per date; effective_to is the day before the next date")
                    .containsExactly(
                            tuple("SB-CLN-001", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 10, 31), 1, 7_140L),
                            tuple("SB-CLN-001", LocalDate.of(2026, 11, 1), null, 2, 7_100L),
                            tuple("SB-TNR-001", LocalDate.of(2026, 1, 1), null, 1, 6_655L));
            return null;
        });

        // another entity of the same tenant sees the tenant-wide catalog and nothing entity-owned
        Map<String, Long> otherEntity = inScope(transactions, f.tenant, PrincipalKind.STAFF, List.of(f.otherEntity),
                status -> counts(List.of("v_order", "v_order_line", "v_shipment", "v_shipment_line", "v_cod_change",
                        "v_product", "v_product_cost")));
        assertThat(otherEntity).containsEntry("v_product", 2L)
                .containsEntry("v_order", 0L).containsEntry("v_order_line", 0L).containsEntry("v_shipment", 0L)
                .containsEntry("v_shipment_line", 0L).containsEntry("v_cod_change", 0L)
                .containsEntry("v_product_cost", 0L);
    }

    @Test
    void theCloneStepsCopyEveryCommerceRowWithRemappedIds() {
        List<Object> steps = owner().sql("""
                        select ordinal, clone_fn from tenant_clone_step where module = 'commerce' order by ordinal
                        """)
                .query((rs, n) -> tuple(rs.getInt(1), rs.getString(2))).list().stream()
                .map(Object.class::cast).toList();
        assertThat(steps).containsExactly(
                tuple(3000, "clone_commerce_product"),
                tuple(3010, "clone_commerce_product_cost"),
                tuple(3020, "clone_commerce_sales_order"),
                tuple(3030, "clone_commerce_sales_order_line"),
                tuple(3040, "clone_commerce_shipment"),
                tuple(3050, "clone_commerce_shipment_line"),
                tuple(3950, "clone_commerce_customer_refund"));
        assertThatThrownBy(() -> jdbc.sql("select clone_commerce_shipment(:a, :b)")
                .param("a", Ids.newId()).param("b", Ids.newId()).query().singleValue())
                .as("clone steps are not callable by the application")
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));

        Fixture f = Fixture.create();
        UUID sandbox = Ids.newId();
        TestcontainersConfiguration.clonerJdbc().sql("select platform_clone_tenant(:seed, :target, :name)")
                .param("seed", f.tenant).param("target", sandbox).param("name", "Commerce contract sandbox")
                .query().singleValue();

        for (String table : TABLES) {
            long seedRows = count(table, f.tenant);
            assertThat(seedRows).as("seed rows of " + table).isPositive();
            assertThat(count(table, sandbox)).as("sandbox rows of " + table).isEqualTo(seedRows);
        }
        Map<String, Object> exchange = owner().sql("""
                        select s.entity_id, s.order_id, s.related_shipment_id, s.provider_party_id, s.awb_normalized,
                               o.order_number_normalized, o.connector_id
                        from commerce.shipment s join commerce.sales_order o on o.id = s.order_id
                        where s.id = :id
                        """)
                .param("id", Ids.remap(f.exchange, sandbox)).query().singleRow();
        assertThat(exchange)
                .containsEntry("entity_id", Ids.remap(f.entity, sandbox))
                .containsEntry("order_id", Ids.remap(f.order, sandbox))
                .containsEntry("related_shipment_id", Ids.remap(f.forward, sandbox))
                .containsEntry("provider_party_id", Ids.remap(f.nile, sandbox))
                .containsEntry("awb_normalized", "NE7204109300")
                .containsEntry("order_number_normalized", "SB8240")
                .containsEntry("connector_id", null);

        Map<String, Object> projected = asSystem(transactions, sandbox, status -> jdbc.sql("""
                        select expected_cod_minor, business_event_key, provider_code from commerce.v_shipment
                        where id = :id
                        """)
                .param("id", Ids.remap(f.forward, sandbox)).query().singleRow());
        assertThat(projected)
                .containsEntry("expected_cod_minor", 72_700L)
                .containsEntry("business_event_key", "OrderDelivered:" + Ids.remap(f.forward, sandbox))
                .containsEntry("provider_code", "NILE");

        TestcontainersConfiguration.clonerJdbc().sql("select platform_delete_tenant(:t)")
                .param("t", sandbox).query().singleValue();
        for (String table : TABLES) {
            assertThat(count(table, sandbox)).as("rows of " + table + " after deleting the sandbox").isZero();
        }
    }

    // --- REST surface --------------------------------------------------------------------------------------------------

    @Test
    void theFiveEndpointsAreGuardedByCommerceReadAndAnswer() throws Exception {
        UUID tenant = createTenant("REAL");
        UUID entity = createEntity(tenant, "CT01");
        UUID user = createUser(tenant, "analyst", "Contract Analyst");
        UUID id = Ids.newId();
        List<String> endpoints = List.of("/api/orders", "/api/orders/" + id, "/api/shipments",
                "/api/shipments/" + id + "/money-journey", "/api/products");

        mvc.perform(get("/api/orders").with(session(tenant, user, List.of(entity), "commerce:read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
        mvc.perform(get("/api/shipments").with(session(tenant, user, List.of(entity), "commerce:read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/products").with(session(tenant, user, List.of(entity), "commerce:read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/orders/" + id).with(session(tenant, user, List.of(entity), "commerce:read")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("order_not_found"));
        mvc.perform(get("/api/shipments/" + id + "/money-journey")
                        .with(session(tenant, user, List.of(entity), "commerce:read")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("shipment_not_found"));
        for (String endpoint : endpoints) {
            mvc.perform(get(endpoint).with(session(tenant, user, List.of(entity), "ledger:read")))
                    .andExpect(status().isForbidden());
            mvc.perform(get(endpoint)).andExpect(status().isUnauthorized());
        }
        mvc.perform(get("/api/orders").param("limit", "0").with(session(tenant, user, "commerce:read")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/orders").param("cursor", "bm90LWEtY3Vyc29y")
                        .with(session(tenant, user, List.of(entity), "commerce:read")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_cursor"));
        mvc.perform(get("/api/shipments").param("kind", "TELEPORT").with(session(tenant, user, "commerce:read")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/products").param("size", "500").with(session(tenant, user, "commerce:read")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void theEndpointsAreDescribedUnderTheCommerceTag() throws Exception {
        mvc.perform(get("/api/openapi"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/orders'].get.tags[0]").value("Commerce"))
                .andExpect(jsonPath("$.paths['/api/orders/{id}'].get.tags[0]").value("Commerce"))
                .andExpect(jsonPath("$.paths['/api/shipments'].get.tags[0]").value("Commerce"))
                .andExpect(jsonPath("$.paths['/api/shipments/{id}/money-journey'].get.tags[0]").value("Commerce"))
                .andExpect(jsonPath("$.paths['/api/products'].get.tags[0]").value("Commerce"))
                .andExpect(jsonPath("$.paths['/api/orders'].get.summary").exists())
                .andExpect(jsonPath("$.components.schemas.MoneyJourney").exists())
                .andExpect(jsonPath("$.components.schemas.OrderDetail.properties.totalMinor").exists());
    }

    // --- helpers -------------------------------------------------------------------------------------------------------

    private static List<String> relations(String relkind) {
        return owner().sql("""
                        select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname = 'commerce' and c.relkind = :kind
                        """)
                .param("kind", relkind).query(String.class).list();
    }

    private static List<String> columns(String view) {
        return owner().sql("""
                        select column_name from information_schema.columns
                        where table_schema = 'commerce' and table_name = :view order by ordinal_position
                        """)
                .param("view", view).query(String.class).list();
    }

    private static boolean privilege(String relation, String privilege) {
        return owner().sql("select has_table_privilege('mizan_app', cast(:rel as regclass), :priv)")
                .param("rel", relation).param("priv", privilege).query(Boolean.class).single();
    }

    private static long count(String table, UUID tenant) {
        return owner().sql("select count(*) from commerce." + table + " where tenant_id = :t").param("t", tenant)
                .query(Long.class).single();
    }

    private Map<String, Long> counts(List<String> views) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String view : views) {
            counts.put(view, jdbc.sql("select count(*) from commerce." + view).query(Long.class).single());
        }
        return counts;
    }

    /**
     * A SEED tenant of its own (TenantCloneIT does the same) with one delivered COD order: a FORWARD shipment whose COD
     * was cut before out-for-delivery (777.00 to 727.00, spread over the lines) and changed again after it, an EXCHANGE
     * in transit and a fulfillment not yet picked up.
     */
    record Fixture(UUID tenant, UUID entity, UUID otherEntity, UUID nile, UUID order, UUID forward, UUID exchange,
            UUID created) {

        static final OffsetDateTime AT = OffsetDateTime.parse("2026-11-20T10:00:00+02:00");

        static Fixture create() {
            UUID tenant = createTenant("Commerce contract seed", "SEED", "{}");
            UUID entity = createEntity(tenant, "EG01");
            UUID otherEntity = createEntity(tenant, "EG02");
            UUID nile = Ids.newId();
            owner().sql("""
                            insert into party (id, tenant_id, kind, code, name_en, name_ar)
                            values (:id, :t, 'PROVIDER', 'NILE', 'Nile Express (fictional)', 'نايل إكسبريس')
                            """)
                    .param("id", nile).param("t", tenant).update();

            UUID cleanser = product(tenant, "SB-CLN-001", "Rose Water Gentle Cleanser 200 ml", 24_900);
            UUID toner = product(tenant, "SB-TNR-001", "Hibiscus Hydrating Toner 200 ml", 23_900);
            cost(tenant, entity, cleanser, LocalDate.of(2026, 1, 1), 1, 7_140);
            cost(tenant, entity, cleanser, LocalDate.of(2026, 11, 1), 1, 7_000);
            cost(tenant, entity, cleanser, LocalDate.of(2026, 11, 1), 2, 7_100);
            cost(tenant, entity, toner, LocalDate.of(2026, 1, 1), 1, 6_655);

            UUID order = Ids.newId();
            owner().sql("""
                            insert into commerce.sales_order (id, tenant_id, entity_id, source, channel, external_id,
                                order_number, ordered_at, ordered_on, payment_method, status, reference_only, currency,
                                subtotal_minor, discount_minor, shipping_gross_minor, shipping_vat_minor,
                                shipping_tax_code, tax_minor, total_minor, customer_label, ship_governorate,
                                ship_city, source_updated_at, created_at, updated_at)
                            values (:id, :t, :e, 'WEBHOOK', 'SHOPIFY', '7000000008240', 'SB8240', :at, :on, 'COD',
                                    'DELIVERED', false, 'EGP', 72700, 0, 5000, 614, 'EG-VAT-14', 9542, 77700,
                                    'M.S. ···821', 'Cairo', 'Nasr City', :at, :at, :at)
                            """)
                    .param("id", order).param("t", tenant).param("e", entity).param("at", AT)
                    .param("on", AT.toLocalDate()).update();
            UUID cleanserLine = orderLine(tenant, entity, order, 1, cleanser, "SB-CLN-001", 1, 24_900, 3_058);
            UUID tonerLine = orderLine(tenant, entity, order, 2, toner, "SB-TNR-001", 2, 23_900, 5_870);

            UUID forward = Ids.newId();
            owner().sql("""
                            insert into commerce.shipment (id, tenant_id, entity_id, order_id, awb, kind, status,
                                provider_party_id, carrier_party_id, currency, initial_cod_minor, cod_history,
                                status_history, final_cod_minor, cod_due_minor, declared_weight_grams, governorate,
                                city, zone, last_sequence, ofd_sequence, final_sequence, picked_up_on,
                                out_for_delivery_on, delivered_on, last_event_at, last_event_on, reference_only,
                                created_at, updated_at)
                            values (:id, :t, :e, :order, 'NE7204109229', 'FORWARD', 'DELIVERED', :nile, :nile, 'EGP',
                                    77700, cast(:cod as jsonb), cast(:history as jsonb), 70000, 72700, 900, 'Cairo',
                                    'Nasr City', 'CAIRO', 5, 3, 5, date '2026-11-21', date '2026-11-22',
                                    date '2026-11-22', :at, date '2026-11-22', false, :at, :at)
                            """)
                    .param("id", forward).param("t", tenant).param("e", entity).param("order", order)
                    .param("nile", nile).param("at", AT)
                    .param("cod", """
                            [{"seq": 2, "source": "COURIER_DASHBOARD", "oldMinor": 77700, "newMinor": 72700,
                              "changedAt": "2026-11-21T15:00:00Z", "reason": "Discount agreed by phone",
                              "providerEventId": "a1"},
                             {"seq": 4, "source": "COURIER_DASHBOARD", "oldMinor": 72700, "newMinor": 70000,
                              "changedAt": "2026-11-22T08:20:00Z", "reason": "Rider edit", "providerEventId": "a2"}]
                            """)
                    .param("history", """
                            [{"seq": 1, "status": "IN_TRANSIT", "occurredAt": "2026-11-21T11:00:00Z",
                              "codAmountMinor": 77700, "providerEventId": "s1", "applied": true},
                             {"seq": 3, "status": "OUT_FOR_DELIVERY", "occurredAt": "2026-11-22T07:00:00Z",
                              "codAmountMinor": 72700, "providerEventId": "s3", "applied": true},
                             {"seq": 5, "status": "DELIVERED", "occurredAt": "2026-11-22T12:00:00Z",
                              "codAmountMinor": 70000, "providerEventId": "s5", "applied": true}]
                            """)
                    .update();
            shipmentLine(tenant, entity, forward, 1, "OUT", cleanserLine, cleanser, "SB-CLN-001", 1, 1, 24_900,
                    1_713, 23_187L, 2_848L, 7_100L);
            shipmentLine(tenant, entity, forward, 2, "OUT", tonerLine, toner, "SB-TNR-001", 2, 2, 47_800, 3_287,
                    44_513L, 5_467L, 6_655L);

            UUID exchange = Ids.newId();
            owner().sql("""
                            insert into commerce.shipment (id, tenant_id, entity_id, order_id, awb, kind, status,
                                provider_party_id, carrier_party_id, related_shipment_id, related_awb, currency,
                                initial_cod_minor, last_sequence, picked_up_on, reference_only, created_at, updated_at)
                            values (:id, :t, :e, :order, 'ne-720 410 9300', 'EXCHANGE', 'IN_TRANSIT', :nile, :nile,
                                    :related, 'NE7204109229', 'EGP', 3000, 1, date '2026-11-25', false, :at, :at)
                            """)
                    .param("id", exchange).param("t", tenant).param("e", entity).param("order", order)
                    .param("nile", nile).param("related", forward).param("at", AT).update();
            shipmentLine(tenant, entity, exchange, 1, "OUT", null, cleanser, "SB-CLN-001", 1, null, 27_900, 0, null,
                    null, null);
            shipmentLine(tenant, entity, exchange, 2, "BACK", cleanserLine, cleanser, "SB-CLN-001", 1, null, 24_900,
                    0, null, null, null);

            UUID created = Ids.newId();
            owner().sql("""
                            insert into commerce.shipment (id, tenant_id, entity_id, order_id, awb, kind, status,
                                currency, reference_only, created_at, updated_at)
                            values (:id, :t, :e, :order, 'NE7204109301', 'FORWARD', 'CREATED', 'EGP', false, :at, :at)
                            """)
                    .param("id", created).param("t", tenant).param("e", entity).param("order", order)
                    .param("at", AT).update();
            return new Fixture(tenant, entity, otherEntity, nile, order, forward, exchange, created);
        }

        private static UUID product(UUID tenant, String sku, String name, long priceMinor) {
            UUID id = Ids.newId();
            owner().sql("""
                            insert into commerce.product (id, tenant_id, sku, name_en, category, grams, tax_code,
                                list_price_minor, currency, source, created_at, updated_at)
                            values (:id, :t, :sku, :name, 'SKINCARE', 250, 'EG-VAT-14', :price, 'EGP', 'SEED', :at,
                                    :at)
                            """)
                    .param("id", id).param("t", tenant).param("sku", sku).param("name", name)
                    .param("price", priceMinor).param("at", AT).update();
            return id;
        }

        private static void cost(UUID tenant, UUID entity, UUID product, LocalDate from, int revision, long minor) {
            owner().sql("""
                            insert into commerce.product_cost (id, tenant_id, entity_id, product_id, effective_from,
                                revision, unit_cost_minor, currency, source, created_at)
                            values (:id, :t, :e, :p, :from, :rev, :minor, 'EGP', 'SEED', :at)
                            """)
                    .param("id", Ids.newId()).param("t", tenant).param("e", entity).param("p", product)
                    .param("from", from).param("rev", revision).param("minor", minor).param("at", AT).update();
        }

        private static UUID orderLine(UUID tenant, UUID entity, UUID order, int lineNo, UUID product, String sku,
                int qty, long unitPriceMinor, long vatMinor) {
            UUID id = Ids.newId();
            long gross = unitPriceMinor * qty;
            owner().sql("""
                            insert into commerce.sales_order_line (id, tenant_id, entity_id, order_id, line_no,
                                external_id, product_id, sku, title, qty, unit_price_minor, discount_minor,
                                gross_minor, vat_minor, net_minor, tax_code, vat_rate_bp, grams, created_at)
                            values (:id, :t, :e, :order, :no, :ext, :p, :sku, :sku, :qty, :price, 0, :gross, :vat,
                                    :net, 'EG-VAT-14', 1400, 250, :at)
                            """)
                    .param("id", id).param("t", tenant).param("e", entity).param("order", order).param("no", lineNo)
                    .param("ext", "1400000000" + lineNo).param("p", product).param("sku", sku).param("qty", qty)
                    .param("price", unitPriceMinor).param("gross", gross).param("vat", vatMinor)
                    .param("net", gross - vatMinor).param("at", AT).update();
            return id;
        }

        private static void shipmentLine(UUID tenant, UUID entity, UUID shipment, int lineNo, String direction,
                UUID orderLine, UUID product, String sku, int qty, Integer deliveredQty, long grossMinor,
                long concessionMinor, Long deliveredGrossMinor, Long deliveredVatMinor, Long unitCostMinor) {
            owner().sql("""
                            insert into commerce.shipment_line (id, tenant_id, entity_id, shipment_id, line_no,
                                direction, order_line_id, product_id, sku, qty, delivered_qty, gross_minor,
                                concession_minor, delivered_gross_minor, delivered_vat_minor, delivered_net_minor,
                                tax_code, vat_rate_bp, unit_cost_minor, cost_minor, created_at, updated_at)
                            values (:id, :t, :e, :s, :no, :dir, :ol, :p, :sku, :qty, :dq, :gross, :concession,
                                    :dg, :dv, :dn, 'EG-VAT-14', 1400, :unit, :cost, :at, :at)
                            """)
                    .param("id", Ids.newId()).param("t", tenant).param("e", entity).param("s", shipment)
                    .param("no", lineNo).param("dir", direction).param("ol", orderLine).param("p", product)
                    .param("sku", sku).param("qty", qty).param("dq", deliveredQty).param("gross", grossMinor)
                    .param("concession", concessionMinor).param("dg", deliveredGrossMinor)
                    .param("dv", deliveredVatMinor)
                    .param("dn", deliveredGrossMinor == null ? null : deliveredGrossMinor - deliveredVatMinor)
                    .param("unit", unitCostMinor)
                    .param("cost", unitCostMinor == null || deliveredQty == null ? null : unitCostMinor * deliveredQty)
                    .param("at", AT).update();
        }
    }
}
