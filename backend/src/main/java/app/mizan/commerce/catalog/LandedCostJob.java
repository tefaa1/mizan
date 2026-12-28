package app.mizan.commerce.catalog;

import app.mizan.commerce.LandedCostApplication;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.tenancy.TenantContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code commerce.apply-landed-cost} (docs/spec/r2c.md 5.3, payload {@link LandedCostApplication}): inserts one LANDED
 * {@code product_cost} row per SKU. The row takes the next revision of its product and date, so a same-day LANDED row
 * wins; a replay of the same triggering event is a no-op (partial unique index {@code product_cost_landed_source_key});
 * the database checks the landed value, the quantity and the weighted average (MZ030).
 */
@Component
public class LandedCostJob implements JobHandler {

    public static final String TYPE = "commerce.apply-landed-cost";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AuditLog audit;

    private final app.mizan.platform.time.AppClock clock;

    LandedCostJob(JdbcClient jdbc, JsonMapper json, AuditLog audit, app.mizan.platform.time.AppClock clock) {
        this.clock = clock;
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void handle(JsonNode payload) {
        apply(json.treeToValue(payload, LandedCostApplication.class));
    }

    /** Applies the rows; answers how many rows were inserted (0 for a replay). */
    public int apply(LandedCostApplication application) {
        int inserted = 0;
        for (LandedCostApplication.LandedCostRow row : application.rows()) {
            UUID product = jdbc.sql("select id from commerce.product where sku = :sku")
                    .param("sku", row.sku()).query(UUID.class).optional()
                    .orElseThrow(() -> new IllegalStateException("unknown SKU " + row.sku()));
            jdbc.sql("select pg_advisory_xact_lock(hashtext(:k))")
                    .param("k", "commerce.product-cost:" + application.entityId() + ":" + product).query().listOfRows();
            String currency = jdbc.sql("select functional_currency from legal_entity where id = :e")
                    .param("e", application.entityId()).query(String.class).single();
            int n = jdbc.sql("""
                            insert into commerce.product_cost (id, tenant_id, entity_id, product_id, effective_from,
                                revision, unit_cost_minor, currency, source, source_ref, note, created_at, components,
                                trigger_event_id, consignment_ref, previous_cost_minor, on_hand_qty, consignment_qty,
                                landed_unit_cost_minor)
                            select :id, :tenant, :entity, :product, :from,
                                   coalesce((select max(revision) from commerce.product_cost
                                             where entity_id = :entity and product_id = :product
                                               and effective_from = :from), 0) + 1,
                                   :cost, :currency, 'LANDED', :ref, :note, :now, cast(:components as jsonb),
                                   :trigger, :consignment, :previous, :onHand, :qty, :landedUnit
                            on conflict (tenant_id, entity_id, product_id, trigger_event_id) where source = 'LANDED'
                                do nothing
                            """)
                    .param("id", Ids.newId()).param("tenant", TenantContext.require())
                    .param("entity", application.entityId()).param("product", product)
                    .param("from", application.effectiveFrom()).param("cost", row.newCostMinor())
                    .param("currency", currency).param("ref", "event:" + application.triggerEventId())
                    .param("note", "Landed cost of consignment " + application.consignmentRef())
                    .param("now", java.sql.Timestamp.from(clock.instant()))
                    .param("components", json.writeValueAsString(row.components()))
                    .param("trigger", application.triggerEventId()).param("consignment", application.consignmentRef())
                    .param("previous", row.previousCostMinor()).param("onHand", row.onHandQty())
                    .param("qty", row.consignmentQty()).param("landedUnit", row.landedUnitCostMinor())
                    .update();
            if (n == 1) {
                inserted++;
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("sku", row.sku());
                data.put("consignmentRef", application.consignmentRef());
                data.put("previousCostMinor", row.previousCostMinor());
                data.put("newCostMinor", row.newCostMinor());
                data.put("triggerEventId", application.triggerEventId());
                audit.recordForEntity(application.entityId(), "landed_cost.applied", "product", product.toString(),
                        "Landed cost of " + row.sku() + " is " + row.newCostMinor() + " from "
                                + application.effectiveFrom(), data);
            }
        }
        return inserted;
    }
}
