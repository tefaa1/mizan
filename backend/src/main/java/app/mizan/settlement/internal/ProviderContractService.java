package app.mizan.settlement.internal;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import app.mizan.settlement.ContractTerms;
import app.mizan.settlement.ContractTerms.RateCardRow;
import app.mizan.settlement.ContractVersion;
import app.mizan.settlement.FeeType;
import app.mizan.settlement.NewContractVersion;
import app.mizan.settlement.ProviderContracts;
import app.mizan.settlement.ProviderKind;
import app.mizan.settlement.SettlementSeedApi;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link ProviderContracts} on {@code settlement.provider_contract} and {@code settlement.rate_card_line}
 * (docs/spec/settlement.md 4), and the seed hook {@link SettlementSeedApi}. Reads go through
 * {@code settlement.v_contract_terms} so the derived {@code effective_to} has one definition.
 */
@Service
class ProviderContractService implements ProviderContracts, SettlementSeedApi {

    static final String AUDIT_CREATED = "settlement.contract_version_created";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Validator validator;
    private final AuditLog audit;
    private final AppClock clock;
    private final CurrentUser currentUser;

    ProviderContractService(JdbcClient jdbc, JsonMapper json, Validator validator, AuditLog audit, AppClock clock,
            CurrentUser currentUser) {
        this.jdbc = jdbc;
        this.json = json;
        this.validator = validator;
        this.audit = audit;
        this.clock = clock;
        this.currentUser = currentUser;
    }

    // --- create ------------------------------------------------------------------------------------------------------

    @Override
    @Transactional
    public ContractVersion createVersion(NewContractVersion command) {
        UUID tenantId = TenantContext.require();
        UUID entity = command.entityId();
        ProviderParty provider = providerParty(command.providerPartyId())
                .orElseThrow(() -> invalid("provider", "The provider is not a PROVIDER party of this workspace."));
        jdbc.sql("select 1 from pg_advisory_xact_lock(hashtextextended(:name, 0))")
                .param("name", "settlement:contract:" + entity + ":" + provider.id())
                .query(Integer.class).single();
        List<ContractVersion> existing = versions(entity, provider.id());
        int latest = existing.isEmpty() ? 0 : existing.getLast().version();
        if (latest != command.expectedLatestVersion()) {
            throw Problems.staleVersion(latest);
        }
        ContractTerms terms = command.terms();
        validate(terms, command.kind());
        if (!existing.isEmpty()) {
            ContractVersion previous = existing.getLast();
            if (previous.kind() != command.kind() || !previous.currency().equals(terms.currency())) {
                throw new DomainException("contract_kind_changed",
                        "A new version keeps the provider kind (" + previous.kind() + ") and currency ("
                                + previous.currency() + ") of the previous version.",
                        HttpStatus.CONFLICT, Map.of("kind", previous.kind().name(), "currency", previous.currency()));
            }
            LocalDate today = clock.today();
            if (command.effectiveFrom().isBefore(today) || command.effectiveFrom().isBefore(previous.effectiveFrom())) {
                throw new DomainException("contract_retroactive",
                        "A new contract version starts on or after the business date (" + today
                                + ") and the previous version's start (" + previous.effectiveFrom()
                                + "): fees already audited are never re-priced.",
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        Map.of("businessDate", today.toString(), "previousEffectiveFrom",
                                previous.effectiveFrom().toString()));
            }
        }
        UUID calendarId = command.calendarId() != null ? command.calendarId()
                : jdbc.sql("select calendar_id from legal_entity where id = :id").param("id", entity)
                        .query(UUID.class).optional()
                        .orElseThrow(() -> DomainException.notFound("Legal entity", entity));
        int version = latest + 1;
        UUID id = Ids.newId();
        UUID createdBy = currentUser.isAuthenticated() ? currentUser.userId() : null;
        ObjectNode stored = json.valueToTree(terms);
        stored.remove("rateCard");
        jdbc.sql("""
                        insert into settlement.provider_contract (id, tenant_id, entity_id, provider_party_id, kind,
                            version, effective_from, currency, calendar_id, terms, created_by, created_at)
                        values (:id, :tenant, :entity, :provider, :kind, :version, :from, :currency, :calendar,
                                cast(:terms as jsonb), :createdBy, :createdAt)
                        """)
                .param("id", id).param("tenant", tenantId).param("entity", entity).param("provider", provider.id())
                .param("kind", command.kind().name()).param("version", version)
                .param("from", command.effectiveFrom()).param("currency", terms.currency())
                .param("calendar", calendarId).param("terms", json.writeValueAsString(stored))
                .param("createdBy", createdBy)
                .param("createdAt", OffsetDateTime.ofInstant(clock.instant(), java.time.ZoneOffset.UTC))
                .update();
        List<RateCardRow> rows = terms.rateCard() == null ? List.of() : terms.rateCard();
        for (int i = 0; i < rows.size(); i++) {
            RateCardRow row = rows.get(i);
            jdbc.sql("""
                            insert into settlement.rate_card_line (id, tenant_id, entity_id, contract_id, line_no, zone,
                                max_grams, service, fee_type, amount_minor)
                            values (:id, :tenant, :entity, :contract, :lineNo, :zone, :maxGrams, :service, :feeType,
                                    :amount)
                            """)
                    .param("id", Ids.newId()).param("tenant", tenantId).param("entity", entity)
                    .param("contract", id).param("lineNo", i + 1).param("zone", row.zone())
                    .param("maxGrams", row.maxGrams()).param("service", row.service())
                    .param("feeType", row.feeType().name()).param("amount", row.amountMinor())
                    .update();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("providerPartyId", provider.id().toString());
        data.put("version", version);
        data.put("effectiveFrom", command.effectiveFrom().toString());
        data.put("reason", command.reason());
        data.put("previousVersion", latest == 0 ? null : latest);
        audit.recordForEntity(entity, AUDIT_CREATED, "provider_contract", id.toString(),
                provider.code() + " v" + version + " from " + command.effectiveFrom(), data);
        return versions(entity, provider.id()).stream().filter(v -> v.version() == version).findFirst()
                .orElseThrow();
    }

    /** Bean Validation plus the cross-member rules of settlement.md 4 (422 contract_invalid). */
    private void validate(ContractTerms terms, ProviderKind kind) {
        if (kind != ProviderKind.COURIER && kind != ProviderKind.AGGREGATOR) {
            // R2 kinds: kind-specific terms (r2a 2.8, r2c 3.5); the R1 courier members do not apply
            if (terms.currency() == null || !terms.currency().matches("[A-Z]{3}")) {
                throw invalid("currency", "The contract terms need a currency.");
            }
            if (kind == ProviderKind.OWN_RIDERS && !(terms.extension("settleToMoneyAccountCode") instanceof String)) {
                throw invalid("settleToMoneyAccountCode", "An own-riders contract names its cash box "
                        + "(settleToMoneyAccountCode).");
            }
            return;
        }
        Set<ConstraintViolation<ContractTerms>> violations = validator.validate(terms);
        if (!violations.isEmpty()) {
            String detail = violations.stream().map(v -> v.getPropertyPath() + " " + v.getMessage()).sorted()
                    .collect(Collectors.joining("; "));
            throw invalid("terms", "The contract terms are invalid: " + detail);
        }
        Set<String> keys = new HashSet<>();
        for (RateCardRow row : terms.rateCard()) {
            if (!terms.zones().containsKey(row.zone())) {
                throw invalid("rateCard", "Rate card zone " + row.zone() + " is not one of the contract's zones.");
            }
            if (!keys.add(row.zone() + "|" + row.service() + "|" + row.feeType() + "|" + row.maxGrams())) {
                throw invalid("rateCard", "Rate card row " + row.zone() + " " + row.service() + " " + row.feeType()
                        + " " + row.maxGrams() + " g appears twice.");
            }
        }
        if (kind == ProviderKind.AGGREGATOR) {
            if (terms.aggregatorFeeMinor() == null || terms.carriers() == null || terms.carriers().isEmpty()) {
                throw invalid("carriers", "An aggregator contract names its carriers and its aggregator fee.");
            }
            for (String carrier : terms.carriers()) {
                boolean known = jdbc.sql("select count(*) from party where code = :code and kind = 'PROVIDER'")
                        .param("code", carrier).query(Long.class).single() > 0;
                if (!known) {
                    throw invalid("carriers", "Carrier " + carrier + " is not a PROVIDER party of this workspace.");
                }
            }
        } else {
            if (terms.carriers() != null) {
                throw invalid("carriers", "Only an aggregator contract names carriers.");
            }
            boolean delivery = terms.rateCard().stream().anyMatch(row -> row.feeType() == FeeType.DELIVERY);
            if (!delivery && terms.payout().cadence() != ContractTerms.PayoutCadence.VIA_AGGREGATOR) {
                throw invalid("rateCard", "A courier contract has at least one DELIVERY rate.");
            }
        }
    }

    private static DomainException invalid(String member, String message) {
        return new DomainException("contract_invalid", message, HttpStatus.UNPROCESSABLE_ENTITY,
                Map.of("detail", member));
    }

    // --- read --------------------------------------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Optional<ContractVersion> inForce(UUID entityId, UUID providerPartyId, LocalDate date) {
        return versions(entityId, providerPartyId).stream().filter(v -> v.inForceOn(date)).findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ContractVersion> versions(UUID entityId, UUID providerPartyId) {
        return load("t.entity_id = :entity and t.provider_party_id = :provider",
                Map.of("entity", entityId, "provider", providerPartyId));
    }

    /** Every contract version of the entity (all providers), ordered by provider code and version. */
    List<ContractVersion> allVersions(UUID entityId) {
        return load("t.entity_id = :entity", Map.of("entity", entityId));
    }

    private List<ContractVersion> load(String where, Map<String, ?> params) {
        record Row(UUID contractId, UUID entityId, UUID providerPartyId, String providerCode, ProviderKind kind,
                int version, LocalDate effectiveFrom, LocalDate effectiveTo, String currency, UUID calendarId,
                String terms, UUID createdBy, java.time.Instant createdAt) {
        }
        List<Row> rows = jdbc.sql("""
                        select t.contract_id, t.entity_id, t.provider_party_id, t.provider_code, t.provider_kind,
                               t.version, t.effective_from, t.effective_to, t.currency, t.calendar_id,
                               t.terms::text as terms, c.created_by, c.created_at
                        from settlement.v_contract_terms t
                        join settlement.provider_contract c on c.id = t.contract_id
                        where %s
                        order by t.provider_code, t.version
                        """.formatted(where))
                .params(params)
                .query((rs, n) -> new Row(uuid(rs, "contract_id"), uuid(rs, "entity_id"),
                        uuid(rs, "provider_party_id"), rs.getString("provider_code"),
                        ProviderKind.valueOf(rs.getString("provider_kind")), rs.getInt("version"),
                        rs.getObject("effective_from", LocalDate.class), rs.getObject("effective_to", LocalDate.class),
                        rs.getString("currency").strip(), uuid(rs, "calendar_id"), rs.getString("terms"),
                        uuid(rs, "created_by"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<RateCardRow>> cards = new LinkedHashMap<>();
        jdbc.sql("""
                        select contract_id, zone, max_grams, service, fee_type, amount_minor
                        from settlement.rate_card_line
                        where contract_id = any(:ids)
                        order by contract_id, line_no
                        """)
                .param("ids", rows.stream().map(Row::contractId).toArray(UUID[]::new))
                .query((rs, n) -> {
                    cards.computeIfAbsent(uuid(rs, "contract_id"), k -> new ArrayList<>())
                            .add(new RateCardRow(rs.getString("zone"), rs.getInt("max_grams"),
                                    rs.getString("service"), FeeType.valueOf(rs.getString("fee_type")),
                                    rs.getLong("amount_minor")));
                    return 0;
                })
                .list();
        Map<String, Integer> latest = new LinkedHashMap<>();
        rows.forEach(r -> latest.merge(r.entityId() + "|" + r.providerPartyId(), r.version(), Math::max));
        List<ContractVersion> out = new ArrayList<>(rows.size());
        for (Row r : rows) {
            ContractTerms terms = json.readValue(r.terms(), ContractTerms.class)
                    .withRateCard(cards.getOrDefault(r.contractId(), List.of()));
            out.add(new ContractVersion(r.contractId(), r.entityId(), r.providerPartyId(), r.providerCode(), r.kind(),
                    r.version(), latest.get(r.entityId() + "|" + r.providerPartyId()), r.effectiveFrom(),
                    r.effectiveTo(), r.currency(), r.calendarId(), terms, r.createdBy(), r.createdAt()));
        }
        return out;
    }

    record ProviderParty(UUID id, String code, String nameEn, String nameAr) {
    }

    Optional<ProviderParty> providerParty(UUID id) {
        return jdbc.sql("select id, code, name_en, name_ar from party where id = :id and kind = 'PROVIDER'")
                .param("id", id)
                .query((rs, n) -> new ProviderParty(uuid(rs, "id"), rs.getString("code"), rs.getString("name_en"),
                        rs.getString("name_ar")))
                .optional();
    }

    // --- seed hook ---------------------------------------------------------------------------------------------------

    @Override
    @Transactional
    public List<ContractVersion> installSeedContracts(UUID entityId) {
        JsonNode index = readResource("providers.json");
        List<JsonNode> providers = new ArrayList<>();
        index.get("providers").forEach(providers::add);
        // couriers first: an aggregator's carriers must be PROVIDER parties with contracts
        List<JsonNode> ordered = new ArrayList<>(providers);
        ordered.sort(Comparator.comparing(p -> "AGGREGATOR".equals(p.get("kind").asString()) ? 1 : 0));
        Map<String, ContractVersion> installed = new LinkedHashMap<>();
        for (JsonNode provider : ordered) {
            String code = provider.get("code").asString();
            UUID partyId = jdbc.sql("select id from party where code = :code and kind = 'PROVIDER'")
                    .param("code", code).query(UUID.class).optional()
                    .orElseThrow(() -> new IllegalStateException("Seed provider " + code + " is not a PROVIDER party"));
            List<ContractVersion> existing = versions(entityId, partyId);
            if (!existing.isEmpty()) {
                installed.put(code, existing.getLast());
                continue;
            }
            ContractTerms terms = json.treeToValue(readResource(provider.get("contractFile").asString()),
                    ContractTerms.class);
            installed.put(code, createVersion(new NewContractVersion(entityId, partyId,
                    ProviderKind.valueOf(provider.get("kind").asString()),
                    LocalDate.parse(provider.get("effectiveFrom").asString()), null, terms, 0,
                    "Seed contract " + code + " v" + provider.get("contractVersion").asInt())));
        }
        List<ContractVersion> out = new ArrayList<>();
        providers.forEach(p -> out.add(installed.get(p.get("code").asString())));
        return out;
    }

    /** The provider codes of the seed contracts, in file order. */
    Set<String> seedProviderCodes() {
        Set<String> codes = new TreeSet<>();
        readResource("providers.json").get("providers").forEach(p -> codes.add(p.get("code").asString()));
        return codes;
    }

    private JsonNode readResource(String name) {
        try (InputStream in = ProviderContractService.class.getResourceAsStream(SEED_CONTRACTS + name)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource " + SEED_CONTRACTS + name);
            }
            return json.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static UUID uuid(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, UUID.class);
    }
}
