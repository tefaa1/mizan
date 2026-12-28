package app.mizan.commerce.catalog;

import app.mizan.commerce.ProductCatalog;
import app.mizan.commerce.ProductCostEntry;
import app.mizan.commerce.ProductUpsert;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The product catalog and standard unit costs (docs/spec/commerce.md 3.1-3.2): {@link ProductCatalog} for the seed
 * builder and the SKU cost import, plus the lookups the webhook processors and pricing use (product by SKU, auto-created
 * from an unknown SKU on an order; unit cost on a date; list price).
 */
@Service
public class JdbcProductCatalog implements ProductCatalog {

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final AppClock clock;
    private final Map<UUID, Long> listPrices = new ConcurrentHashMap<>();

    JdbcProductCatalog(JdbcClient jdbc, AuditLog audit, AppClock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    @Transactional
    public Map<String, UUID> upsertProducts(List<ProductUpsert> products) {
        UUID tenantId = TenantContext.require();
        Map<String, UUID> ids = new LinkedHashMap<>();
        for (ProductUpsert p : products) {
            String sku = canonical(p.sku());
            Timestamp now = Timestamp.from(clock.instant());
            Optional<UUID> created = jdbc.sql("""
                            insert into commerce.product (id, tenant_id, sku, name_en, name_ar, category, grams, tax_code,
                                                          list_price_minor, currency, active, source, version, created_at,
                                                          updated_at)
                            values (:id, :tenantId, :sku, :nameEn, :nameAr, :category, :grams, :taxCode, :price,
                                    :currency, true, 'SEED', 0, :now, :now)
                            on conflict (tenant_id, sku) do nothing
                            returning id
                            """)
                    .param("id", Ids.newId())
                    .param("tenantId", tenantId)
                    .param("sku", sku)
                    .param("nameEn", p.nameEn().strip())
                    .param("nameAr", p.nameAr())
                    .param("category", p.category())
                    .param("grams", p.grams())
                    .param("taxCode", p.taxCode())
                    .param("price", p.listPriceMinor())
                    .param("currency", p.currency())
                    .param("now", now)
                    .query(UUID.class)
                    .optional();
            UUID id;
            if (created.isPresent()) {
                id = created.get();
                audit.record("commerce.product_created", "product", id.toString(), "Product " + sku + " created",
                        Map.of("sku", sku));
            } else {
                id = jdbc.sql("""
                                update commerce.product
                                set name_en = :nameEn, name_ar = :nameAr, category = :category, grams = :grams,
                                    tax_code = :taxCode, list_price_minor = :price, currency = :currency,
                                    version = version + 1, updated_at = :now
                                where tenant_id = :tenantId and sku = :sku
                                returning id
                                """)
                        .param("nameEn", p.nameEn().strip())
                        .param("nameAr", p.nameAr())
                        .param("category", p.category())
                        .param("grams", p.grams())
                        .param("taxCode", p.taxCode())
                        .param("price", p.listPriceMinor())
                        .param("currency", p.currency())
                        .param("now", now)
                        .param("tenantId", tenantId)
                        .param("sku", sku)
                        .query(UUID.class)
                        .single();
                audit.record("commerce.product_updated", "product", id.toString(), "Product " + sku + " updated",
                        Map.of("sku", sku));
            }
            listPrices.remove(id);
            ids.put(sku, id);
        }
        return ids;
    }

    @Override
    @Transactional
    public int recordCosts(UUID entityId, List<ProductCostEntry> costs) {
        UUID tenantId = TenantContext.require();
        int written = 0;
        for (ProductCostEntry cost : costs) {
            String sku = canonical(cost.sku());
            UUID productId = findBySku(sku).orElseThrow(() -> new DomainException("unknown_sku",
                    "No product has the SKU " + sku + ".", HttpStatus.UNPROCESSABLE_CONTENT, Map.of("sku", sku)));
            record Latest(int revision, long unitCostMinor, String currency, String sourceRef) {
            }
            Optional<Latest> latest = jdbc.sql("""
                            select revision, unit_cost_minor, currency, source_ref
                            from commerce.product_cost
                            where entity_id = :entityId and product_id = :productId and effective_from = :from
                            order by revision desc
                            limit 1
                            """)
                    .param("entityId", entityId)
                    .param("productId", productId)
                    .param("from", cost.effectiveFrom())
                    .query((rs, n) -> new Latest(rs.getInt(1), rs.getLong(2), rs.getString(3).strip(),
                            rs.getString(4)))
                    .optional();
            if (latest.isPresent() && latest.get().unitCostMinor() == cost.unitCostMinor()
                    && latest.get().currency().equals(cost.currency())
                    && Objects.equals(latest.get().sourceRef(), cost.sourceRef())) {
                continue;
            }
            int revision = latest.map(l -> l.revision() + 1).orElse(1);
            UUID id = Ids.newId();
            jdbc.sql("""
                            insert into commerce.product_cost (id, tenant_id, entity_id, product_id, effective_from,
                                                               revision, unit_cost_minor, currency, source, source_ref,
                                                               created_at)
                            values (:id, :tenantId, :entityId, :productId, :from, :revision, :unitCost, :currency,
                                    :source, :sourceRef, :now)
                            """)
                    .param("id", id)
                    .param("tenantId", tenantId)
                    .param("entityId", entityId)
                    .param("productId", productId)
                    .param("from", cost.effectiveFrom())
                    .param("revision", revision)
                    .param("unitCost", cost.unitCostMinor())
                    .param("currency", cost.currency())
                    .param("source", cost.source().name())
                    .param("sourceRef", cost.sourceRef())
                    .param("now", Timestamp.from(clock.instant()))
                    .update();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("sku", sku);
            data.put("effectiveFrom", cost.effectiveFrom().toString());
            data.put("revision", revision);
            data.put("unitCostMinor", cost.unitCostMinor());
            audit.recordForEntity(entityId, "commerce.product_cost_recorded", "product", productId.toString(),
                    "Unit cost of " + sku + " recorded", data);
            written++;
        }
        return written;
    }

    /** The product id of a SKU (canonical form), if any. */
    public Optional<UUID> findBySku(String sku) {
        return jdbc.sql("select id from commerce.product where tenant_id = :tenantId and sku = :sku")
                .param("tenantId", TenantContext.require())
                .param("sku", canonical(sku))
                .query(UUID.class)
                .optional();
    }

    /**
     * The product of a SKU, auto-created as a WEBHOOK product named by {@code title} when unknown (edge case 13.10).
     */
    public UUID resolveOrCreate(String sku, String title, Integer grams, String taxCode) {
        String canonical = canonical(sku);
        Optional<UUID> found = findBySku(canonical);
        if (found.isPresent()) {
            return found.get();
        }
        Timestamp now = Timestamp.from(clock.instant());
        Optional<UUID> created = jdbc.sql("""
                        insert into commerce.product (id, tenant_id, sku, name_en, grams, tax_code, active, source,
                                                      version, created_at, updated_at)
                        values (:id, :tenantId, :sku, :name, :grams, :taxCode, true, 'WEBHOOK', 0, :now, :now)
                        on conflict (tenant_id, sku) do nothing
                        returning id
                        """)
                .param("id", Ids.newId())
                .param("tenantId", TenantContext.require())
                .param("sku", canonical)
                .param("name", title == null || title.isBlank() ? canonical : title.strip())
                .param("grams", grams == null || grams < 0 ? null : grams)
                .param("taxCode", taxCode)
                .param("now", now)
                .query(UUID.class)
                .optional();
        if (created.isPresent()) {
            audit.record("commerce.product_created", "product", created.get().toString(),
                    "Product " + canonical + " created from an order", Map.of("sku", canonical, "source", "WEBHOOK"));
            return created.get();
        }
        return findBySku(canonical).orElseThrow();
    }

    /** The standard unit cost of a product for the entity on a date; {@code null} when the entity has none. */
    public Long unitCost(UUID entityId, UUID productId, LocalDate on) {
        return jdbc.sql("""
                        select unit_cost_minor
                        from commerce.v_product_cost
                        where entity_id = :entityId and product_id = :productId and effective_from <= :on
                          and (effective_to is null or effective_to >= :on)
                        order by effective_from desc
                        limit 1
                        """)
                .param("entityId", entityId)
                .param("productId", productId)
                .param("on", on)
                .query(Long.class)
                .optional()
                .orElse(null);
    }

    /** The list price of a product, {@code null} when it has none. */
    public Long listPrice(UUID productId) {
        Long cached = listPrices.get(productId);
        if (cached != null) {
            return cached < 0 ? null : cached;
        }
        Long price = jdbc.sql("select list_price_minor from commerce.product where id = :id")
                .param("id", productId)
                .query(Long.class)
                .optional()
                .orElse(null);
        listPrices.put(productId, price == null ? -1L : price);
        return price;
    }

    static String canonical(String sku) {
        return sku.strip().toUpperCase(Locale.ROOT);
    }
}
