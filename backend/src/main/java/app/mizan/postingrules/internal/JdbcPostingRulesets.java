package app.mizan.postingrules.internal;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.postingrules.PostingRulesets;
import app.mizan.postingrules.RulesetKind;
import app.mizan.postingrules.RulesetState;
import app.mizan.postingrules.SystemRulesets;
import app.mizan.postingrules.internal.ast.RulesetDef;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Installs the system rulesets of an entity (docs/spec/ledger.md 14): the country pack's STANDARD ruleset and the
 * OPENING ruleset, parsed and checked against the entity's chart, inserted SYSTEM, ACTIVE, version 1, effective from
 * {@link #EFFECTIVE_FROM}. Idempotent per (entity, code, version).
 */
@Service
class JdbcPostingRulesets implements PostingRulesets {

    /** Seeded rulesets cover every document date of the demo and its history. */
    static final LocalDate EFFECTIVE_FROM = LocalDate.of(2016, 1, 1);
    /** KSA-SYSTEM is effective from SA01's first month (r2c 2.3). */
    static final LocalDate KSA_EFFECTIVE_FROM = LocalDate.of(2026, 9, 1);

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final AuditLog audit;

    JdbcPostingRulesets(JdbcClient jdbc, JsonMapper json, AppClock clock, AuditLog audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
    }

    @Override
    @Transactional
    public void installSystemRulesets(UUID entityId) {
        UUID tenantId = TenantContext.require();
        if (!EntityScope.contains(entityId)) {
            throw DomainException.forbidden("entity_out_of_scope", "The legal entity is not in the current scope.");
        }
        String pack = jdbc.sql("select country_pack from legal_entity where id = :id")
                .param("id", entityId).query(String.class).single();
        Set<String> systemKeys = new HashSet<>(jdbc.sql("""
                        select system_key from ledger.account where entity_id = :entity and system_key is not null
                        """).param("entity", entityId).query(String.class).list());
        String standard = "KSA".equals(pack) ? SystemRulesets.KSA_SYSTEM : SystemRulesets.EG_SYSTEM;
        for (String code : List.of(standard, SystemRulesets.OPENING)) {
            install(tenantId, entityId, code, systemKeys);
        }
    }

    private void install(UUID tenantId, UUID entityId, String code, Set<String> systemKeys) {
        JsonNode definition = definition(code);
        RulesetDef def = RulesetParser.parse(definition, systemKeys).orThrow();
        String sha = CanonicalJson.sha256(json, definition);
        UUID id = Ids.newId();
        int inserted = jdbc.sql("""
                        insert into posting.posting_ruleset (id, tenant_id, entity_id, code, version_no, name_en, name_ar,
                                                             country_pack, kind, purpose, state, effective_from,
                                                             definition, definition_sha256, created_at)
                        select :id, :tenantId, :entityId, :code, 1, :nameEn, :nameAr, :pack, :kind, :purpose, :state,
                               :effectiveFrom, cast(:definition as jsonb), :sha, :createdAt
                        where not exists (select 1 from posting.posting_ruleset r
                                          where r.entity_id = :entityId and r.code = :code and r.version_no = 1)
                        on conflict (entity_id, code, version_no) do nothing
                        """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("entityId", entityId)
                .param("code", def.code())
                .param("nameEn", definition.path("nameEn").asString(def.code()))
                .param("nameAr", definition.path("nameAr").asString(def.code()))
                .param("pack", def.countryPack() == null ? "EG" : def.countryPack())
                .param("kind", RulesetKind.SYSTEM.name())
                .param("purpose", def.purpose().name())
                .param("state", RulesetState.ACTIVE.name())
                .param("effectiveFrom", SystemRulesets.KSA_SYSTEM.equals(code) ? KSA_EFFECTIVE_FROM : EFFECTIVE_FROM)
                .param("definition", CanonicalJson.text(json, definition))
                .param("sha", sha)
                .param("createdAt", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .update();
        if (inserted > 0) {
            audit.recordForEntity(entityId, "postingrules.ruleset_installed", "posting_ruleset", id.toString(),
                    "Installed the system ruleset " + def.code() + " v1",
                    Map.of("code", def.code(), "versionNo", 1, "purpose", def.purpose().name(), "sha256", sha,
                            "ruleCount", def.rules().size()));
        }
    }

    /**
     * The definition of a system ruleset: OPENING from its resource; EG-SYSTEM is {@code eg-system.json} with the
     * rules of {@link SystemRulesets#EXTENSIONS} appended; KSA-SYSTEM is the same text with its own code and pack.
     */
    JsonNode definition(String code) {
        return systemDefinition(json, code);
    }

    /** The definition of a system ruleset (see {@link #definition}), read from the classpath. */
    static JsonNode systemDefinition(JsonMapper json, String code) {
        if (SystemRulesets.OPENING.equals(code)) {
            return read(json, SystemRulesets.resource(code));
        }
        tools.jackson.databind.node.ObjectNode merged = (tools.jackson.databind.node.ObjectNode) read(json,
                SystemRulesets.resource(SystemRulesets.EG_SYSTEM));
        tools.jackson.databind.node.ArrayNode rules = (tools.jackson.databind.node.ArrayNode) merged.get("rules");
        for (String extension : SystemRulesets.EXTENSIONS) {
            JsonNode extra = read(json, extension);
            for (JsonNode rule : extra) {
                rules.add(rule);
            }
        }
        if (SystemRulesets.KSA_SYSTEM.equals(code)) {
            merged.put("code", SystemRulesets.KSA_SYSTEM);
            merged.put("countryPack", "KSA");
            merged.put("nameEn", "Saudi Arabia system posting rules");
            merged.put("nameAr", "قواعد الترحيل الأساسية - السعودية");
        }
        return merged;
    }

    private static JsonNode read(JsonMapper json, String resource) {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            return json.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + resource, e);
        }
    }
}
