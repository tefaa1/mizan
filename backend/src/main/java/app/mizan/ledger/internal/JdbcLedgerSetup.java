package app.mizan.ledger.internal;

import app.mizan.ledger.LedgerSetup;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Installs an entity's books (docs/spec/ledger.md 14): chart, OPENING period, REGULAR months. Idempotent. */
@Service
class JdbcLedgerSetup implements LedgerSetup, app.mizan.ledger.ChartOfAccounts {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final AuditLog audit;
    private final LegalEntities entities;

    JdbcLedgerSetup(JdbcClient jdbc, JsonMapper json, AppClock clock, AuditLog audit, LegalEntities entities) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.entities = entities;
    }

    @Override
    @Transactional
    public void installEntity(UUID entityId) {
        UUID tenantId = TenantContext.require();
        if (!EntityScope.contains(entityId)) {
            throw DomainException.forbidden("entity_out_of_scope", "The legal entity is not in the current scope.");
        }
        LegalEntity entity = entities.find(entityId)
                .orElseThrow(() -> DomainException.notFound("legal_entity", entityId));
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        int accounts = installChart(tenantId, entity.id(), entity.countryPack(), now);
        int periods = 0;
        if (entity.openingPeriodEnd() != null) {
            LocalDate end = entity.openingPeriodEnd();
            periods += insertPeriod(tenantId, entityId, "OPENING", "OPENING", end.getYear(), end.withDayOfMonth(1), end,
                    now);
        }
        LocalDate firstDay = entity.cutOverDate() != null ? entity.cutOverDate()
                : entity.openingPeriodEnd() != null ? entity.openingPeriodEnd().plusDays(1) : clock.today();
        YearMonth last = YearMonth.from(clock.today());
        for (YearMonth m = YearMonth.from(firstDay); !m.isAfter(last); m = m.plusMonths(1)) {
            periods += insertPeriod(tenantId, entityId, m.toString(), "REGULAR", m.getYear(), m.atDay(1),
                    m.atEndOfMonth(), now);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("countryPack", entity.countryPack());
        data.put("accountsCreated", accounts);
        data.put("periodsCreated", periods);
        audit.recordForEntity(entityId, "ledger.entity_installed", "legal_entity", entityId.toString(),
                "Installed the books of " + entity.code(), data);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public int install(UUID entityId, String countryPack) {
        if (!EntityScope.contains(entityId)) {
            throw DomainException.forbidden("entity_out_of_scope", "The legal entity is not in the current scope.");
        }
        int created = installChart(TenantContext.require(), entityId, countryPack,
                OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        if (created > 0) {
            audit.recordForEntity(entityId, "ledger.chart_installed", "legal_entity", entityId.toString(),
                    "Installed " + created + " accounts of the " + countryPack + " chart",
                    Map.of("countryPack", countryPack, "accountsCreated", created));
        }
        return created;
    }

    private int installChart(UUID tenantId, UUID entityId, String countryPack, OffsetDateTime now) {
        JsonNode chart = read("ledger/chart-" + countryPack.toLowerCase(Locale.ROOT) + ".json");
        int created = 0;
        for (JsonNode a : chart.path("accounts")) {
            String parentCode = text(a, "parentCode");
            UUID parentId = parentCode == null ? null : jdbc.sql("""
                            select id from ledger.account where entity_id = :entity and code = :code
                            """)
                    .param("entity", entityId).param("code", parentCode)
                    .query(UUID.class).optional()
                    .orElseThrow(() -> new IllegalStateException("chart parent " + parentCode + " must come first"));
            created += jdbc.sql("""
                            insert into ledger.account (id, tenant_id, entity_id, code, system_key, name_en, name_ar, type,
                                                        normal_side, is_control, parent_id, is_postable, currency,
                                                        exportable, is_active, created_at, report_line, revalue)
                            values (:id, :tenant, :entity, :code, :systemKey, :nameEn, :nameAr, :type, :normalSide,
                                    :control, :parentId, :postable, :currency, :exportable, true, :now, :reportLine,
                                    :revalue)
                            on conflict do nothing
                            """)
                    .param("id", Ids.newId())
                    .param("tenant", tenantId)
                    .param("entity", entityId)
                    .param("code", a.path("code").asString())
                    .param("systemKey", text(a, "systemKey"))
                    .param("nameEn", a.path("nameEn").asString())
                    .param("nameAr", a.path("nameAr").asString())
                    .param("type", a.path("type").asString())
                    .param("normalSide", a.path("normalSide").asString())
                    .param("control", a.path("control").asBoolean(false))
                    .param("parentId", parentId)
                    .param("postable", a.path("postable").asBoolean(true))
                    .param("currency", text(a, "currency"))
                    .param("exportable", a.path("exportable").asBoolean(true))
                    .param("now", now)
                    .param("reportLine", text(a, "reportLine"))
                    .param("revalue", a.path("revalue").asBoolean(false))
                    .update();
        }
        return created;
    }

    private int insertPeriod(UUID tenantId, UUID entityId, String code, String kind, int fiscalYear, LocalDate start,
            LocalDate end, OffsetDateTime now) {
        return jdbc.sql("""
                        insert into ledger.fiscal_period (id, tenant_id, entity_id, code, kind, fiscal_year, start_date,
                                                          end_date, status, created_at)
                        values (:id, :tenant, :entity, :code, :kind, :year, :start, :end, 'OPEN', :now)
                        on conflict (entity_id, code) do nothing
                        """)
                .param("id", Ids.newId())
                .param("tenant", tenantId)
                .param("entity", entityId)
                .param("code", code)
                .param("kind", kind)
                .param("year", fiscalYear)
                .param("start", start)
                .param("end", end)
                .param("now", now)
                .update();
    }

    private static String text(JsonNode node, String member) {
        JsonNode v = node.get(member);
        return v == null || v.isNull() ? null : v.asString();
    }

    private JsonNode read(String resource) {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            return json.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + resource, e);
        }
    }
}
