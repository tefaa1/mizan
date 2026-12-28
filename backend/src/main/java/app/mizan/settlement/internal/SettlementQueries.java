package app.mizan.settlement.internal;

import static app.mizan.settlement.internal.ProviderContractService.uuid;
import static app.mizan.settlement.internal.SettlementStore.longOrNull;

import app.mizan.platform.web.CursorPage;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import app.mizan.settlement.ContractVersion;
import app.mizan.settlement.FeeType;
import app.mizan.settlement.LineRole;
import app.mizan.settlement.MatchMethod;
import app.mizan.settlement.SettlementExceptionType;
import app.mizan.settlement.SettlementLineStatus;
import app.mizan.settlement.web.FootingDecision;
import app.mizan.settlement.web.ProviderContractResponse;
import app.mizan.settlement.web.ProviderSummary;
import app.mizan.settlement.web.SettlementLineView;
import app.mizan.settlement.web.StatementSettlementResponse;
import app.mizan.settlement.web.StatementSettlementStatus;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The read side of the settlement endpoints (settlement.md 7). Entity-scoped; RLS also applies. */
@Service
public class SettlementQueries {

    /** Statement kinds with settlement lines (r2c 7.1 adds the provider statements to R1's remittances). */
    private static final java.util.Set<String> SETTLED_KINDS = java.util.Set.of("REMITTANCE", "WALLET", "PAYOUT",
            "MARKETPLACE");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ProviderContractService contracts;

    SettlementQueries(JdbcClient jdbc, JsonMapper json, ProviderContractService contracts) {
        this.jdbc = jdbc;
        this.json = json;
        this.contracts = contracts;
    }

    // --- providers ---------------------------------------------------------------------------------------------------

    /** Providers with at least one contract version in the entity, ordered by code. */
    @Transactional(readOnly = true)
    public PageResponse<ProviderSummary> providers(UUID entityId, LocalDate today, int page, int size) {
        Map<UUID, List<ContractVersion>> byProvider = new LinkedHashMap<>();
        for (ContractVersion v : contracts.allVersions(entityId)) {
            byProvider.computeIfAbsent(v.providerPartyId(), k -> new ArrayList<>()).add(v);
        }
        Map<UUID, ProviderSummary.Lag> lags = new LinkedHashMap<>();
        jdbc.sql("""
                        select provider_party_id, sample_size, p50_bd, p90_bd, source, grace_bd, threshold_bd
                        from settlement.v_provider_lag where entity_id = :entity
                        """)
                .param("entity", entityId)
                .query((rs, n) -> lags.put(uuid(rs, "provider_party_id"), new ProviderSummary.Lag(
                        rs.getInt("sample_size"), rs.getBigDecimal("p50_bd"), rs.getBigDecimal("p90_bd"),
                        rs.getString("source"), (Integer) rs.getObject("grace_bd"),
                        (Integer) rs.getObject("threshold_bd"))))
                .list();
        List<ProviderSummary> all = new ArrayList<>();
        for (Map.Entry<UUID, List<ContractVersion>> entry : byProvider.entrySet()) {
            List<ContractVersion> versions = entry.getValue();
            ContractVersion latest = versions.getLast();
            ContractVersion current = versions.stream().filter(v -> v.inForceOn(today)).findFirst().orElse(null);
            ContractVersion next = latest.effectiveFrom().isAfter(today) ? latest : null;
            ProviderContractService.ProviderParty party = contracts.providerParty(entry.getKey()).orElse(
                    new ProviderContractService.ProviderParty(entry.getKey(), latest.providerCode(), null, null));
            ContractVersion shown = current != null ? current : latest;
            all.add(new ProviderSummary(entry.getKey(), party.code(), party.nameEn(), party.nameAr(), latest.kind(),
                    summary(current), summary(next), lags.get(entry.getKey()),
                    shown.terms().carriers() == null ? List.of() : shown.terms().carriers()));
        }
        all.sort((a, b) -> a.code().compareTo(b.code()));
        int from = (int) Math.min(all.size(), PageResponse.offset(page, size));
        int to = Math.min(all.size(), from + size);
        return PageResponse.of(all.subList(from, to), page, size, all.size());
    }

    private static ProviderSummary.ContractSummary summary(ContractVersion v) {
        return v == null ? null : new ProviderSummary.ContractSummary(v.contractId(), v.version(), v.effectiveFrom(),
                v.effectiveTo(), v.terms().payout() == null ? null : v.terms().payout().cadence(), v.currency());
    }

    /** The version in force on {@code today}, or {@code version}; 404 when there is none. */
    @Transactional(readOnly = true)
    public ProviderContractResponse contract(UUID entityId, UUID providerId, Integer version, LocalDate today) {
        List<ContractVersion> versions = contracts.versions(entityId, providerId);
        Optional<ContractVersion> chosen = version == null
                ? versions.stream().filter(v -> v.inForceOn(today)).findFirst()
                : versions.stream().filter(v -> v.version() == version).findFirst();
        ContractVersion v = chosen.orElseThrow(() -> DomainException.notFound("Contract version",
                providerId + (version == null ? " in force on " + today : " v" + version)));
        return response(v, versions, today);
    }

    static ProviderContractResponse response(ContractVersion v, List<ContractVersion> versions, LocalDate today) {
        List<ProviderContractResponse.VersionRef> refs = versions.stream()
                .map(x -> new ProviderContractResponse.VersionRef(x.contractId(), x.version(), x.effectiveFrom(),
                        x.effectiveTo(), x.inForceOn(today)))
                .toList();
        return new ProviderContractResponse(v.contractId(), v.providerPartyId(), v.providerCode(), v.kind(),
                v.version(), v.latestVersion(), v.effectiveFrom(), v.effectiveTo(), v.calendarId(), v.terms(),
                v.createdBy(), v.createdAt(), refs);
    }

    /** After a create: the new version with every version listed. */
    @Transactional(readOnly = true)
    public ProviderContractResponse created(ContractVersion v, LocalDate today) {
        return response(v, contracts.versions(v.entityId(), v.providerPartyId()), today);
    }

    // --- statement settlement ----------------------------------------------------------------------------------------

    record Header(UUID id, String kind, String statementKey, UUID providerId, String providerCode, int revision,
            LocalDate statementDate, String currency, Long declaredNetMinor) {
    }

    Optional<Header> header(UUID entityId, UUID statementId) {
        return jdbc.sql("""
                        select s.id, s.kind, s.statement_key, s.counterparty_party_id, p.code, s.revision,
                               s.statement_date, s.currency, s.declared_net_minor
                        from intake.v_statement s
                        left join party p on p.id = s.counterparty_party_id
                        where s.id = :id and s.entity_id = :entity
                        """)
                .param("id", statementId).param("entity", entityId)
                .query((rs, n) -> new Header(uuid(rs, "id"), rs.getString("kind"), rs.getString("statement_key"),
                        uuid(rs, "counterparty_party_id"), rs.getString("code"), rs.getInt("revision"),
                        rs.getObject("statement_date", LocalDate.class), rs.getString("currency"),
                        longOrNull(rs, "declared_net_minor")))
                .optional()
                .filter(h -> SETTLED_KINDS.contains(h.kind()));
    }

    @Transactional(readOnly = true)
    public StatementSettlementResponse settlement(UUID entityId, UUID statementId, String cursor, int size,
            boolean onlyExceptions) {
        Header h = header(entityId, statementId)
                .orElseThrow(() -> DomainException.notFound("Remittance statement", statementId));
        record Agg(int lines, int matched, int unmatched, int exceptionLines, int held, int posted, int superseded,
                long cod, long expectedCod, long chargedFees, long expectedFees, long chargedVat, long expectedVat,
                long net, long variance) {
        }
        Agg agg = jdbc.sql("""
                        select count(*)::int as lines,
                               count(*) filter (where match_method <> 'NONE' or line_role <> 'PARCEL')::int as matched,
                               count(*) filter (where match_method = 'NONE' and line_role = 'PARCEL')::int as unmatched,
                               count(*) filter (where cardinality(exception_types) > 0)::int as exception_lines,
                               count(*) filter (where status = 'HELD')::int as held,
                               count(*) filter (where status = 'POSTED')::int as posted,
                               count(*) filter (where status = 'SUPERSEDED')::int as superseded,
                               coalesce(sum(cod_collected_minor), 0) as cod,
                               coalesce(sum(expected_cod_minor), 0) as expected_cod,
                               coalesce(sum(charged_fees_minor), 0) as charged_fees,
                               coalesce(sum(expected_fees_minor), 0) as expected_fees,
                               coalesce(sum(charged_vat_minor), 0) as charged_vat,
                               coalesce(sum(expected_vat_minor), 0) as expected_vat,
                               coalesce(sum(net_minor), 0) as net,
                               coalesce(sum(variance_minor), 0) as variance
                        from settlement.settlement_line
                        where statement_id = :id and entity_id = :entity
                        """)
                .param("id", statementId).param("entity", entityId)
                .query((rs, n) -> new Agg(rs.getInt("lines"), rs.getInt("matched"), rs.getInt("unmatched"),
                        rs.getInt("exception_lines"), rs.getInt("held"), rs.getInt("posted"),
                        rs.getInt("superseded"), rs.getLong("cod"), rs.getLong("expected_cod"),
                        rs.getLong("charged_fees"), rs.getLong("expected_fees"), rs.getLong("charged_vat"),
                        rs.getLong("expected_vat"), rs.getLong("net"), rs.getLong("variance")))
                .single();
        StatementSettlementStatus status = agg.lines() == 0 ? StatementSettlementStatus.PENDING
                : agg.held() > 0 ? StatementSettlementStatus.HELD
                : agg.posted() > 0 ? StatementSettlementStatus.POSTED : StatementSettlementStatus.SUPERSEDED;
        long tolerance = h.providerId() == null ? 0 : jdbc.sql("""
                        select tolerance_minor from settlement.v_contract_terms
                        where entity_id = :entity and provider_party_id = :provider and effective_from <= :d
                          and (effective_to is null or effective_to >= :d)
                        """)
                .param("entity", entityId).param("provider", h.providerId()).param("d", h.statementDate())
                .query(Long.class).optional().orElse(0L);
        Long difference = h.declaredNetMinor() == null ? null : h.declaredNetMinor() - agg.net();
        record Decision(FootingDecision decision, UUID by, Instant at, String reason) {
        }
        Decision decision = jdbc.sql("""
                        select actor_user_id, at, data::text as data from audit_event
                        where action = :action and subject_type = 'statement' and subject_id = :id
                        order by at desc limit 1
                        """)
                .param("action", FootingDecisions.AUDIT_DECIDED).param("id", statementId.toString())
                .query((rs, n) -> {
                    JsonNode data = json.readTree(rs.getString("data"));
                    return new Decision(FootingDecision.valueOf(data.path("decision").asString()),
                            uuid(rs, "actor_user_id"), rs.getObject("at", OffsetDateTime.class).toInstant(),
                            data.path("reason").asString(null));
                })
                .optional().orElse(new Decision(null, null, null, null));
        StatementSettlementResponse.Footing footing = agg.lines() == 0 ? null
                : new StatementSettlementResponse.Footing(h.declaredNetMinor(), agg.net(), difference,
                        difference == null || Math.abs(difference) <= tolerance, decision.decision(), decision.by(),
                        decision.at(), decision.reason());
        StatementSettlementResponse.Totals totals = new StatementSettlementResponse.Totals(agg.lines(), agg.matched(),
                agg.unmatched(), agg.exceptionLines(), agg.cod(), agg.expectedCod(), agg.chargedFees(),
                agg.expectedFees(), agg.chargedVat(), agg.expectedVat(), agg.net(), agg.variance());
        int after = decodeCursor(cursor);
        List<SettlementLineView> lines = jdbc.sql("""
                        select id, statement_line_id, line_no, line_role, awb, order_number, shipment_id,
                               carrier_party_id, match_method, status, statement_status, shipment_status,
                               cod_collected_minor, expected_cod_minor, fees::text as fees, charged_vat_minor,
                               expected_vat_minor, net_minor, variance_minor, exception_types, currency,
                               line_kind, transaction_ref, case_ref, payout_ref, sku, qty, open_item_key
                        from settlement.settlement_line
                        where statement_id = :id and entity_id = :entity and line_no > :after
                          and (not :only or cardinality(exception_types) > 0)
                        order by line_no
                        limit :limit
                        """)
                .param("id", statementId).param("entity", entityId).param("after", after)
                .param("only", onlyExceptions).param("limit", size + 1)
                .query((rs, n) -> {
                    List<SettlementExceptionType> types = new ArrayList<>();
                    for (String t : (String[]) rs.getArray("exception_types").getArray()) {
                        types.add(SettlementExceptionType.valueOf(t));
                    }
                    return new SettlementLineView(uuid(rs, "id"), uuid(rs, "statement_line_id"), rs.getInt("line_no"),
                            LineRole.valueOf(rs.getString("line_role")), rs.getString("awb"),
                            rs.getString("order_number"), uuid(rs, "shipment_id"), uuid(rs, "carrier_party_id"),
                            MatchMethod.valueOf(rs.getString("match_method")),
                            SettlementLineStatus.valueOf(rs.getString("status")), rs.getString("statement_status"),
                            rs.getString("shipment_status"), rs.getLong("cod_collected_minor"),
                            longOrNull(rs, "expected_cod_minor"), feeChecks(rs.getString("fees")),
                            rs.getLong("charged_vat_minor"), longOrNull(rs, "expected_vat_minor"),
                            rs.getLong("net_minor"), longOrNull(rs, "variance_minor"), types,
                            rs.getString("currency").strip(), rs.getString("line_kind"),
                            rs.getString("transaction_ref"), rs.getString("case_ref"), rs.getString("payout_ref"),
                            rs.getString("sku"), (Integer) rs.getObject("qty"), rs.getString("open_item_key"));
                })
                .list();
        CursorPage<SettlementLineView> page = lines.size() > size
                ? CursorPage.of(lines.subList(0, size), encodeCursor(lines.get(size - 1).lineNo()))
                : CursorPage.last(lines);
        return new StatementSettlementResponse(h.id(), h.statementKey(), h.providerId(), h.providerCode(),
                h.revision(), h.statementDate(), h.currency(), status, footing, totals, page);
    }

    private Map<FeeType, SettlementLineView.FeeCheck> feeChecks(String text) {
        Map<FeeType, SettlementLineView.FeeCheck> out = new EnumMap<>(FeeType.class);
        JsonNode node = json.readTree(text);
        for (FeeType type : FeeType.values()) {
            JsonNode fee = node.get(type.name());
            if (fee != null) {
                out.put(type, new SettlementLineView.FeeCheck(fee.path("charged").asLong(0), nullable(fee, "expected"),
                        fee.path("chargedVat").asLong(0), nullable(fee, "expectedVat")));
            }
        }
        return out;
    }

    private static Long nullable(JsonNode fee, String member) {
        JsonNode value = fee.get(member);
        return value == null || value.isNull() ? null : value.asLong();
    }

    static String encodeCursor(int lineNo) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(Integer.toString(lineNo).getBytes(StandardCharsets.UTF_8));
    }

    static int decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(new String(Base64.getUrlDecoder().decode(cursor.strip()), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            throw DomainException.badRequest("invalid_cursor", "The cursor is not one this endpoint issued.");
        }
    }

}
