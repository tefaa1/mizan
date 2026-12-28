package app.mizan.tax.internal;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.tax.TaxSetup;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Installs a country pack's tax codes for the current tenant from {@code tax/<pack>-tax-codes.json} (docs/spec/ledger.md
 * 6). Idempotent per (tenant, code, effective_from).
 */
@Service
class JdbcTaxSetup implements TaxSetup {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final AuditLog audit;

    JdbcTaxSetup(JdbcClient jdbc, JsonMapper json, AppClock clock, AuditLog audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
    }

    @Override
    @Transactional
    public void installCountryPack(String countryPack) {
        UUID tenantId = TenantContext.require();
        String pack = countryPack.strip().toUpperCase(Locale.ROOT);
        if (!pack.matches("EG|KSA")) {
            throw new IllegalArgumentException("Unknown country pack: " + countryPack);
        }
        JsonNode file = read("tax/" + pack.toLowerCase(Locale.ROOT) + "-tax-codes.json");
        LocalDate lastVerified = LocalDate.parse(file.path("lastVerified").asString());
        String verifyNote = file.path("verifyNote").asString(null);
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        int inserted = 0;
        for (JsonNode code : file.path("codes")) {
            inserted += jdbc.sql("""
                            insert into tax.tax_code (id, tenant_id, country_pack, code, name_en, name_ar, rate_bp, kind,
                                                      effective_from, effective_to, source, last_verified, verify_note,
                                                      created_at)
                            values (:id, :tenantId, :pack, :code, :nameEn, :nameAr, :rateBp, :kind, :from, :to, :source,
                                    :lastVerified, :verifyNote, :createdAt)
                            on conflict (tenant_id, code, effective_from) do nothing
                            """)
                    .param("id", Ids.newId())
                    .param("tenantId", tenantId)
                    .param("pack", pack)
                    .param("code", code.path("code").asString())
                    .param("nameEn", code.path("nameEn").asString())
                    .param("nameAr", code.path("nameAr").asString())
                    .param("rateBp", code.path("rateBp").intValue())
                    .param("kind", code.path("kind").asString())
                    .param("from", LocalDate.parse(code.path("effectiveFrom").asString()))
                    .param("to", code.hasNonNull("effectiveTo") ? LocalDate.parse(code.get("effectiveTo").asString())
                            : null)
                    .param("source", code.path("source").asString())
                    .param("lastVerified", code.hasNonNull("lastVerified")
                            ? LocalDate.parse(code.get("lastVerified").asString()) : lastVerified)
                    .param("verifyNote", code.hasNonNull("verifyNote") ? code.get("verifyNote").asString() : verifyNote)
                    .param("createdAt", now)
                    .update();
        }
        if (inserted > 0) {
            audit.record("tax.codes_installed", "tax_code", pack, "Installed " + inserted + " " + pack + " tax codes",
                    Map.of("countryPack", pack, "count", inserted));
        }
    }

    private JsonNode read(String resource) {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            return json.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + resource, e);
        }
    }
}
