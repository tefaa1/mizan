package app.mizan.commerce;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.owner;

import app.mizan.commerce.support.CommerceRetryLater;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.TestTenants;
import app.mizan.platform.webhooks.ConnectorKind;
import app.mizan.platform.webhooks.WebhookEnvelope;
import app.mizan.platform.webhooks.WebhookProcessor;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratedWorld.WebhookEvent;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.WorldGenerator;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * A fresh tenant shaped like the demo seed for commerce tests: one EG entity with cut-over 2026-11-01, the seed's
 * parties (SWIFT, NILE, SHIPHUB, LOTUS, CANAL, ...) and its two connectors, copied with new ids. Webhooks go straight
 * to the commerce processors in their own transaction as the system principal, like {@code platform.process-webhook}.
 */
final class CommerceTestWorld {

    static final LocalDate CUT_OVER = GeneratorConfig.CUT_OVER;

    private static GeneratedWorld world;

    final UUID tenant;
    final UUID entity;
    final UUID shopify;
    final UUID courier;
    private final TransactionTemplate transactions;
    private final List<WebhookProcessor> processors;

    private CommerceTestWorld(UUID tenant, UUID entity, UUID shopify, UUID courier, TransactionTemplate transactions,
            List<WebhookProcessor> processors) {
        this.tenant = tenant;
        this.entity = entity;
        this.shopify = shopify;
        this.courier = courier;
        this.transactions = transactions;
        this.processors = processors;
    }

    /** The default generated world (built once per JVM). */
    static synchronized GeneratedWorld world() {
        if (world == null) {
            world = WorldGenerator.generate(GeneratorConfig.defaults());
        }
        return world;
    }

    static CommerceTestWorld create(String code, TransactionTemplate transactions, List<WebhookProcessor> processors) {
        UUID tenant = createTenant("REAL");
        UUID entity = createEntity(tenant, code);
        owner().sql("update legal_entity set cut_over_date = :cutOver where id = :id")
                .param("cutOver", CUT_OVER).param("id", entity).update();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar, tax_id, email, settings,
                                           created_at)
                        select gen_random_uuid(), :tenant, kind, code, name_en, name_ar, tax_id, email, settings,
                               created_at
                        from party where tenant_id = :seed
                        """)
                .param("tenant", tenant).param("seed", TestTenants.SEED_TENANT).update();
        UUID shopify = Ids.newId();
        UUID courier = Ids.newId();
        for (Object[] c : List.of(new Object[] {shopify, "SHOPIFY_MOCK"}, new Object[] {courier, "COURIER_FEED_MOCK"})) {
            owner().sql("""
                            insert into connector (id, tenant_id, kind, code, name, state, config, created_at)
                            select :id, :tenant, kind, code, name, state, config, created_at
                            from connector where tenant_id = :seed and kind = :kind
                            """)
                    .param("id", c[0]).param("tenant", tenant).param("seed", TestTenants.SEED_TENANT)
                    .param("kind", c[1]).update();
        }
        EntityScope.evictAll(tenant);
        return new CommerceTestWorld(tenant, entity, shopify, courier, transactions, processors);
    }

    /** Delivers one webhook; returns the failure (the transaction rolled back) or null. */
    RuntimeException deliver(WebhookEvent e) {
        return deliver(e.connector(), e.providerEventId(), e.topic(), e.body());
    }

    RuntimeException deliver(String connector, String providerEventId, String topic, JsonNode body) {
        ConnectorKind kind = ConnectorKind.valueOf(connector);
        UUID connectorId = kind == ConnectorKind.SHOPIFY_MOCK ? shopify : courier;
        WebhookProcessor processor = processors.stream().filter(p -> p.connectorKind() == kind).findFirst()
                .orElseThrow();
        WebhookEnvelope envelope = new WebhookEnvelope(Ids.newId(), connectorId, kind, providerEventId, topic,
                java.time.Instant.parse("2026-12-01T00:00:00Z"), body, 1);
        try {
            asSystem(transactions, tenant, status -> {
                processor.process(envelope);
                return null;
            });
            return null;
        } catch (RuntimeException failure) {
            return failure;
        }
    }

    /**
     * Delivers the events in order; events that ask to retry later are delivered again after the rest, like the job
     * queue's back-off. Returns the failures that remained.
     */
    List<RuntimeException> replay(List<WebhookEvent> events) {
        List<WebhookEvent> pending = new ArrayList<>(events);
        List<RuntimeException> failures = new ArrayList<>();
        for (int round = 0; round < 4 && !pending.isEmpty(); round++) {
            List<WebhookEvent> retry = new ArrayList<>();
            failures.clear();
            for (WebhookEvent e : pending) {
                RuntimeException failure = deliver(e);
                if (failure != null) {
                    failures.add(failure);
                    if (isRetryLater(failure)) {
                        retry.add(e);
                    }
                }
            }
            pending = retry;
        }
        return failures;
    }

    static boolean isRetryLater(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof CommerceRetryLater) {
                return true;
            }
        }
        return false;
    }

    /** The webhook events of the given AWBs and of their orders (order topics first), in replay order. */
    static List<WebhookEvent> eventsOf(List<String> awbs) {
        GeneratedWorld w = world();
        List<Long> orders = w.shipments().stream().filter(s -> awbs.contains(s.awb()))
                .map(GeneratedWorld.Shipment::orderId).distinct().toList();
        List<String> orderIds = orders.stream().map(String::valueOf).toList();
        return w.webhooks().stream().filter(e -> {
            JsonNode b = e.body();
            if (e.topic().startsWith("orders/")) {
                return orderIds.contains(b.path("id").asString());
            }
            if (e.topic().equals("fulfillments/create")) {
                return awbs.contains(b.path("tracking_number").asString());
            }
            return awbs.contains(b.path("awb").asString());
        }).toList();
    }
}
