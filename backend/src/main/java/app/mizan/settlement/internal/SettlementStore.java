package app.mizan.settlement.internal;

import static app.mizan.settlement.internal.ProviderContractService.uuid;

import app.mizan.platform.ids.Ids;
import app.mizan.settlement.ContractVersion;
import app.mizan.settlement.FeeType;
import app.mizan.settlement.LineRole;
import app.mizan.settlement.ProviderKind;
import app.mizan.settlement.RemittanceVerified.AdjustmentKind;
import app.mizan.settlement.SettlementExceptionType;
import app.mizan.settlement.internal.FeeAuditor.FeeCheck;
import app.mizan.settlement.internal.Model.CodChange;
import app.mizan.settlement.internal.Model.Line;
import app.mizan.settlement.internal.Model.PredecessorLine;
import app.mizan.settlement.internal.Model.PriorLine;
import app.mizan.settlement.internal.Model.Shipment;
import app.mizan.settlement.internal.Model.ShipmentLine;
import app.mizan.settlement.internal.Model.Statement;
import app.mizan.settlement.internal.StatementSettler.Pricing;
import app.mizan.settlement.internal.StatementSettler.Settled;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * SQL of the settlement module: reads other modules only through their views ({@code intake.v_statement},
 * {@code intake.v_statement_line}, {@code commerce.v_shipment}, {@code commerce.v_cod_change},
 * {@code commerce.v_shipment_line}, {@code ledger.v_open_item}) and the function {@code commerce.fn_normalize_awb},
 * and writes only {@code settlement.settlement_line}.
 */
@Component
class SettlementStore {

    static final String CURRENT = "('HELD', 'POSTED')";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    SettlementStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // --- locks -------------------------------------------------------------------------------------------------------

    /** One provider's statements settle (and are decided) one at a time (D15). */
    void lockProvider(UUID entityId, UUID providerId) {
        jdbc.sql("select 1 from pg_advisory_xact_lock(hashtextextended(:name, 0))")
                .param("name", "settlement:provider:" + entityId + ":" + providerId)
                .query(Integer.class).single();
    }

    // --- intake ------------------------------------------------------------------------------------------------------

    Optional<Statement> statement(UUID id) {
        return jdbc.sql("""
                        select s.id, s.entity_id, s.import_file_id, s.kind, s.counterparty_party_id, s.statement_ref,
                               s.statement_key, s.statement_date, s.revision, s.supersedes_statement_id, s.state,
                               s.currency, s.declared_net_minor, s.computed_net_minor, s.line_count
                        from intake.v_statement s
                        where s.id = :id
                        """)
                .param("id", id)
                .query((rs, n) -> new Statement(uuid(rs, "id"), uuid(rs, "entity_id"), uuid(rs, "import_file_id"),
                        rs.getString("kind"), uuid(rs, "counterparty_party_id"), rs.getString("statement_ref"),
                        rs.getString("statement_key"), rs.getObject("statement_date", LocalDate.class),
                        rs.getInt("revision"), uuid(rs, "supersedes_statement_id"), rs.getString("state"),
                        rs.getString("currency"), longOrNull(rs, "declared_net_minor"),
                        rs.getLong("computed_net_minor"), rs.getInt("line_count")))
                .optional();
    }

    Optional<UUID> uploadedBy(UUID importFileId) {
        return jdbc.sql("select uploaded_by from intake.v_import_file where id = :id").param("id", importFileId)
                .query(UUID.class).optional();
    }

    /** The statement's lines in canonical form (settlement.md 6.2), by line number. */
    List<Line> lines(UUID statementId) {
        return jdbc.sql("""
                        select l.id, l.line_no, l.line_type, l.awb, commerce.fn_normalize_awb(l.awb) as awb_normalized,
                               l.reference, l.carrier_code, l.txn_date, l.amount_minor, l.description,
                               l.payload::text as payload
                        from intake.v_statement_line l
                        where l.statement_id = :id
                        order by l.line_no
                        """)
                .param("id", statementId)
                .query((rs, n) -> line(rs))
                .list();
    }

    private Line line(ResultSet rs) throws SQLException {
        UUID id = uuid(rs, "id");
        int lineNo = rs.getInt("line_no");
        String lineType = rs.getString("line_type");
        String awb = rs.getString("awb");
        String awbNormalized = rs.getString("awb_normalized");
        JsonNode payload = json.readTree(rs.getString("payload"));
        JsonNode kind = payload.get("kind");
        if (kind != null && "REMITTANCE".equals(kind.asString())) {
            // the members of intake's RemittanceLine (docs/spec/intake.md 9.4), read leniently: a return pickup's
            // negative COD or an unknown fee type must not stop the statement
            Map<FeeType, Long> fees = new EnumMap<>(FeeType.class);
            JsonNode feeNode = payload.path("fees");
            for (FeeType type : FeeType.values()) {
                long amount = feeNode.path(type.name()).asLong(0);
                if (amount != 0) {
                    fees.put(type, amount);
                }
            }
            String type = text(payload, "lineType");
            LineRole role = type == null || "PARCEL".equals(type) ? LineRole.PARCEL
                    : "ADJUSTMENT".equals(type) ? LineRole.ADJUSTMENT : LineRole.OTHER;
            String orderNumber = text(payload, "orderNumber");
            String carrier = text(payload, "carrierCode");
            String eventDate = text(payload, "eventDate");
            String adjustmentKind = text(payload, "adjustmentKind");
            JsonNode weight = payload.get("weightGrams");
            return new Line(id, lineNo, role, awb != null ? awb : text(payload, "awb"), awbNormalized, orderNumber,
                    StatementSettler.digits(orderNumber), carrier != null ? carrier : rs.getString("carrier_code"),
                    eventDate != null ? LocalDate.parse(eventDate) : rs.getObject("txn_date", LocalDate.class),
                    text(payload, "status"), text(payload, "returnReason"),
                    weight == null || weight.isNull() ? null : weight.asInt(), text(payload, "zone"),
                    payload.path("codMinor").asLong(0), fees, payload.path("vatMinor").asLong(0),
                    payload.has("netMinor") ? payload.get("netMinor").asLong() : rs.getLong("amount_minor"),
                    adjustmentKind == null ? null : adjustmentKind(adjustmentKind),
                    text(payload, "adjustmentReference"), text(payload, "openItemKey"), text(payload, "description"));
        }
        // WALLET and other kinds (settlement.md 6.13): a transaction with a reference is a parcel without fees
        long amount = rs.getLong("amount_minor");
        String reference = rs.getString("reference");
        boolean parcel = "PARCEL".equals(lineType) || awb != null || reference != null;
        return new Line(id, lineNo, parcel ? LineRole.PARCEL : LineRole.OTHER, awb, awbNormalized, reference,
                StatementSettler.digits(reference), rs.getString("carrier_code"),
                rs.getObject("txn_date", LocalDate.class), null, null, null, null, parcel ? amount : 0, Map.of(), 0,
                amount, null, reference, null, rs.getString("description"));
    }

    private static String text(JsonNode node, String member) {
        JsonNode value = node.get(member);
        return value == null || value.isNull() ? null : value.asString();
    }

    private static AdjustmentKind adjustmentKind(String name) {
        try {
            return AdjustmentKind.valueOf(name);
        } catch (IllegalArgumentException e) {
            return AdjustmentKind.OTHER;
        }
    }

    // --- commerce ----------------------------------------------------------------------------------------------------

    /** Shipments named by the statement: by AWB (any provider), or by order digits among the provider's. */
    List<Shipment> shipments(UUID entityId, UUID providerId, Collection<String> awbs, Collection<String> orderDigits) {
        if (awbs.isEmpty() && orderDigits.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        select s.id, s.awb, s.awb_normalized, s.order_number, s.order_number_normalized,
                               s.provider_party_id, s.carrier_party_id, s.kind, s.status, s.expected_cod_minor,
                               s.final_cod_minor, s.cod_due_minor, s.refusal_fee_minor, s.return_reason,
                               s.declared_weight_grams, s.zone, s.governorate, s.picked_up_on, s.delivered_on,
                               s.returned_on, s.reference_only, s.currency
                        from commerce.v_shipment s
                        where s.entity_id = :entity
                          and (s.awb_normalized = any(:awbs)
                               or (s.provider_party_id = :provider
                                   and regexp_replace(s.order_number_normalized, '[^0-9]', '', 'g') = any(:digits)))
                        """)
                .param("entity", entityId).param("provider", providerId)
                .param("awbs", awbs.toArray(String[]::new)).param("digits", orderDigits.toArray(String[]::new))
                .query((rs, n) -> new Shipment(uuid(rs, "id"), rs.getString("awb"), rs.getString("awb_normalized"),
                        rs.getString("order_number"), StatementSettler.digits(rs.getString("order_number_normalized")),
                        uuid(rs, "provider_party_id"), uuid(rs, "carrier_party_id"), rs.getString("kind"),
                        rs.getString("status"), longOrNull(rs, "expected_cod_minor"),
                        longOrNull(rs, "final_cod_minor"), longOrNull(rs, "cod_due_minor"),
                        longOrNull(rs, "refusal_fee_minor"), rs.getString("return_reason"),
                        intOrNull(rs, "declared_weight_grams"), rs.getString("zone"), rs.getString("governorate"),
                        rs.getObject("picked_up_on", LocalDate.class), rs.getObject("delivered_on", LocalDate.class),
                        rs.getObject("returned_on", LocalDate.class), rs.getBoolean("reference_only"),
                        rs.getString("currency")))
                .list();
    }

    Map<UUID, List<CodChange>> codChanges(Collection<UUID> shipmentIds) {
        Map<UUID, List<CodChange>> out = new HashMap<>();
        if (shipmentIds.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                        select c.shipment_id, c.seq, c.source, c.old_minor, c.new_minor, c.before_out_for_delivery
                        from commerce.v_cod_change c
                        where c.shipment_id = any(:ids)
                        order by c.shipment_id, c.seq
                        """)
                .param("ids", shipmentIds.toArray(UUID[]::new))
                .query((rs, n) -> {
                    out.computeIfAbsent(uuid(rs, "shipment_id"), k -> new ArrayList<>()).add(new CodChange(
                            rs.getInt("seq"), rs.getString("source"), rs.getLong("old_minor"), rs.getLong("new_minor"),
                            rs.getBoolean("before_out_for_delivery")));
                    return 0;
                })
                .list();
        return out;
    }

    Map<UUID, List<ShipmentLine>> shipmentLines(Collection<UUID> shipmentIds) {
        Map<UUID, List<ShipmentLine>> out = new HashMap<>();
        if (shipmentIds.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                        select l.shipment_id, l.direction, l.qty, l.delivered_qty, l.gross_minor, l.concession_minor,
                               l.delivered_gross_minor
                        from commerce.v_shipment_line l
                        where l.shipment_id = any(:ids)
                        order by l.shipment_id, l.line_no
                        """)
                .param("ids", shipmentIds.toArray(UUID[]::new))
                .query((rs, n) -> {
                    out.computeIfAbsent(uuid(rs, "shipment_id"), k -> new ArrayList<>()).add(new ShipmentLine(
                            rs.getString("direction"), rs.getInt("qty"), intOrNull(rs, "delivered_qty"),
                            rs.getLong("gross_minor"), rs.getLong("concession_minor"),
                            longOrNull(rs, "delivered_gross_minor")));
                    return 0;
                })
                .list();
        return out;
    }

    // --- ledger ------------------------------------------------------------------------------------------------------

    /** The open go-live {@code SHIPMENT:} items among {@code keys}. */
    Set<String> openItemKeys(UUID entityId, Collection<String> keys) {
        if (keys.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.sql("""
                        select o.item_key from ledger.v_open_item o
                        where o.entity_id = :entity and o.closed_on is null and o.item_key = any(:keys)
                        """)
                .param("entity", entityId).param("keys", keys.toArray(String[]::new))
                .query(String.class).list());
    }

    /**
     * The shipments among {@code shipmentIds} whose delivery business event is due but not submitted yet (fix M3): not
     * reference-only, commerce projects an event for them ({@code business_event_key}), no event with that key is in
     * {@code ledger.v_business_event} (any status) and no Cash-at-courier item exists for its key. A COD credit posted for them now would find no item and overflow to {@code OVERPAY:}, while the later delivery event
     * opens a fresh item that nothing nets.
     */
    Set<UUID> shipmentsAwaitingDelivery(UUID entityId, Collection<UUID> shipmentIds) {
        if (shipmentIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.sql("""
                        select s.id from commerce.v_shipment s
                        where s.entity_id = :entity and s.id = any(:ids)
                          and not s.reference_only
                          and s.business_event_key is not null
                          and not exists (select 1 from ledger.v_business_event b
                                          where b.entity_id = s.entity_id
                                            and b.event_key = s.business_event_key)
                          and not exists (select 1 from ledger.v_open_item o
                                          where o.entity_id = s.entity_id
                                            and o.account_system_key = 'CASH_AT_COURIER'
                                            and o.item_key = s.open_item_key)
                        """)
                .param("entity", entityId).param("ids", shipmentIds.toArray(UUID[]::new))
                .query(UUID.class).list());
    }

    // --- platform ----------------------------------------------------------------------------------------------------

    Map<String, UUID> providerIdsByCode() {
        Map<String, UUID> out = new HashMap<>();
        jdbc.sql("select code, id from party where kind = 'PROVIDER'")
                .query((rs, n) -> out.put(rs.getString("code"), uuid(rs, "id"))).list();
        return out;
    }

    Optional<String> partyCode(UUID partyId) {
        return jdbc.sql("select code from party where id = :id").param("id", partyId).query(String.class).optional();
    }

    // --- settlement --------------------------------------------------------------------------------------------------

    /** Contract lookup over every version of the entity (one read per statement). */
    static StatementSettler.Contracts contracts(List<ContractVersion> versions) {
        return (party, date) -> versions.stream()
                .filter(v -> v.providerPartyId().equals(party) && v.inForceOn(date))
                .findFirst()
                .map(v -> new Pricing(v.contractId(), v.providerPartyId(), v.providerCode(), v.terms(),
                        v.calendarId()))
                .orElse(null);
    }

    static boolean isAggregator(List<ContractVersion> versions, UUID providerId) {
        return versions.stream().anyMatch(v -> v.providerPartyId().equals(providerId)
                && v.kind() == ProviderKind.AGGREGATOR);
    }

    int lineCount(UUID statementId) {
        return jdbc.sql("select count(*) from settlement.settlement_line where statement_id = :id")
                .param("id", statementId).query(Integer.class).single();
    }

    /** Current lines of the provider on other statement keys for the AWBs (duplicate checks). */
    List<PriorLine> priorLines(UUID entityId, UUID providerId, String statementKey, Collection<String> awbs) {
        if (awbs.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        select l.id, l.statement_id, l.statement_key, l.awb_normalized, l.cod_collected_minor,
                               l.fees::text as fees
                        from settlement.settlement_line l
                        where l.entity_id = :entity and l.provider_party_id = :provider
                          and l.status in %s and l.statement_key <> :key and l.awb_normalized = any(:awbs)
                        order by l.statement_date, l.line_no
                        """.formatted(CURRENT))
                .param("entity", entityId).param("provider", providerId).param("key", statementKey)
                .param("awbs", awbs.toArray(String[]::new))
                .query((rs, n) -> {
                    Map<FeeType, Long> charged = new EnumMap<>(FeeType.class);
                    fees(rs.getString("fees")).forEach((type, amounts) -> charged.put(type, amounts[0]));
                    return new PriorLine(uuid(rs, "id"), uuid(rs, "statement_id"), rs.getString("statement_key"),
                            rs.getString("awb_normalized"), rs.getLong("cod_collected_minor"), charged);
                })
                .list();
    }

    Set<UUID> shipmentsInOtherChains(UUID entityId, String statementKey, Collection<UUID> shipmentIds) {
        if (shipmentIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.sql("""
                        select distinct l.shipment_id from settlement.settlement_line l
                        where l.entity_id = :entity and l.status in %s and l.statement_key <> :key
                          and l.shipment_id = any(:ids)
                        """.formatted(CURRENT))
                .param("entity", entityId).param("key", statementKey)
                .param("ids", shipmentIds.toArray(UUID[]::new))
                .query(UUID.class).list());
    }

    /** The settlement lines of a statement as posted amounts (a predecessor, or a held statement being accepted). */
    List<PredecessorLine> settledLines(UUID statementId) {
        return jdbc.sql("""
                        select l.id, l.line_no, l.line_role, l.status, l.shipment_id, l.awb, l.awb_normalized,
                               l.cod_collected_minor, l.fees::text as fees, l.net_minor, l.delivered_on, l.remit_lag_bd
                        from settlement.settlement_line l
                        where l.statement_id = :id
                        order by l.line_no
                        """)
                .param("id", statementId)
                .query((rs, n) -> new PredecessorLine(uuid(rs, "id"), rs.getInt("line_no"),
                        LineRole.valueOf(rs.getString("line_role")), rs.getString("status"), uuid(rs, "shipment_id"),
                        rs.getString("awb"), rs.getString("awb_normalized"), rs.getLong("cod_collected_minor"),
                        fees(rs.getString("fees")), rs.getLong("net_minor"),
                        rs.getObject("delivered_on", LocalDate.class), intOrNull(rs, "remit_lag_bd")))
                .list();
    }

    /** Per normalized AWB of a statement's POSTED parcels: the COD it credited beyond the expected COD (positive only). */
    Map<String, Long> overCredited(UUID statementId) {
        Map<String, Long> out = new java.util.HashMap<>();
        jdbc.sql("""
                        select awb_normalized, sum(cod_collected_minor) - max(expected_cod_minor) as over_minor
                        from settlement.settlement_line
                        where statement_id = :id and status = 'POSTED' and line_role = 'PARCEL'
                          and shipment_id is not null and awb_normalized is not null and expected_cod_minor >= 0
                        group by awb_normalized
                        having sum(cod_collected_minor) > max(expected_cod_minor)
                        """)
                .param("id", statementId)
                .query(rs -> {
                    out.put(rs.getString("awb_normalized"), rs.getLong("over_minor"));
                });
        return out;
    }

    /** Stored fees as {type: {net (charged), VAT (chargedVat)}}, zero entries dropped. */
    Map<FeeType, long[]> fees(String text) {
        Map<FeeType, long[]> out = new EnumMap<>(FeeType.class);
        JsonNode node = json.readTree(text);
        for (FeeType type : FeeType.values()) {
            JsonNode fee = node.get(type.name());
            if (fee == null) {
                continue;
            }
            long charged = fee.path("charged").asLong(0);
            long vat = fee.path("chargedVat").asLong(0);
            if (charged != 0 || vat != 0) {
                out.put(type, new long[] {charged, vat});
            }
        }
        return out;
    }

    void insert(Statement st, String status, List<Settled> lines) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        for (Settled s : lines) {
            Line line = s.line();
            jdbc.sql("""
                            insert into settlement.settlement_line (id, tenant_id, entity_id, statement_id,
                                statement_line_id, line_no, statement_key, statement_date, revision, provider_party_id,
                                carrier_party_id, contract_id, line_role, match_method, status, shipment_id, awb,
                                awb_normalized, order_number, statement_status, return_reason, shipment_status,
                                billed_weight_grams, currency, cod_collected_minor, expected_cod_minor, fees,
                                charged_fees_minor, expected_fees_minor, charged_vat_minor, expected_vat_minor,
                                net_minor, variance_minor, exception_types, delivered_on, remit_lag_bd, created_at)
                            select :id, s.tenant_id, s.entity_id, s.id, :lineId, :lineNo, s.statement_key,
                                   s.statement_date, s.revision, s.counterparty_party_id, :carrier, :contract, :role,
                                   :method, :status, :shipment, :awb, :awbNormalized, :orderNumber, :statementStatus,
                                   :returnReason, :shipmentStatus, :weight, s.currency, :cod, :expectedCod,
                                   cast(:fees as jsonb), :chargedFees, :expectedFees, :chargedVat, :expectedVat, :net,
                                   :variance, cast(:types as text[]), :deliveredOn, :lag, :createdAt
                            from intake.v_statement s
                            where s.id = :statement
                            """)
                    .param("id", Ids.newId()).param("lineId", line.statementLineId()).param("lineNo", line.lineNo())
                    .param("carrier", s.carrierPartyId()).param("contract", s.contractId())
                    .param("role", line.role().name()).param("method", s.method().name()).param("status", status)
                    .param("shipment", s.shipment() == null ? null : s.shipment().id())
                    .param("awb", line.awb() != null ? line.awb() : s.shipment() == null ? null : s.shipment().awb())
                    .param("awbNormalized", s.awbNormalized()).param("orderNumber", line.orderNumber())
                    .param("statementStatus", line.status()).param("returnReason", line.returnReason())
                    .param("shipmentStatus", s.shipment() == null ? null : s.shipment().status())
                    .param("weight", line.weightGrams()).param("cod", line.codMinor())
                    .param("expectedCod", s.expectedCodMinor()).param("fees", feesJson(s.fees()))
                    .param("chargedFees", s.chargedFeesMinor()).param("expectedFees", s.expectedFeesMinor())
                    .param("chargedVat", s.chargedVatMinor()).param("expectedVat", s.expectedVatMinor())
                    .param("net", line.netMinor()).param("variance", s.varianceMinor())
                    .param("types", "{" + String.join(",", s.exceptionTypes().stream()
                            .map(SettlementExceptionType::name).toList()) + "}")
                    .param("deliveredOn", s.deliveredOn()).param("lag", s.remitLagBd())
                    .param("createdAt", now).param("statement", st.id())
                    .update();
        }
    }

    String feesJson(Map<FeeType, FeeCheck> fees) {
        ObjectNode node = json.createObjectNode();
        fees.forEach((type, check) -> {
            ObjectNode fee = node.putObject(type.name());
            fee.put("charged", check.charged());
            if (check.expected() == null) {
                fee.putNull("expected");
            } else {
                fee.put("expected", check.expected());
            }
            fee.put("chargedVat", check.chargedVat());
            if (check.expectedVat() == null) {
                fee.putNull("expectedVat");
            } else {
                fee.put("expectedVat", check.expectedVat());
            }
        });
        return json.writeValueAsString(node);
    }

    /** HELD -> POSTED for every held line of the statement; the number moved. */
    int post(UUID statementId) {
        return jdbc.sql("""
                        update settlement.settlement_line set status = 'POSTED'
                        where statement_id = :id and status = 'HELD'
                        """).param("id", statementId).update();
    }

    /** HELD/POSTED -> SUPERSEDED for the lines of {@code statementId}; the number moved. */
    int supersede(UUID statementId, UUID by) {
        return jdbc.sql("""
                        update settlement.settlement_line set status = 'SUPERSEDED', superseded_by_statement_id = :by
                        where statement_id = :id and status <> 'SUPERSEDED'
                        """).param("id", statementId).param("by", by).update();
    }

    /** The statement-level line statuses: HELD, POSTED, SUPERSEDED counts. */
    Map<String, Integer> statusCounts(UUID statementId) {
        Map<String, Integer> out = new LinkedHashMap<>();
        jdbc.sql("select status, count(*)::int as n from settlement.settlement_line where statement_id = :id "
                        + "group by status")
                .param("id", statementId)
                .query((rs, n) -> out.put(rs.getString("status"), rs.getInt("n"))).list();
        return out;
    }

    // --- helpers -----------------------------------------------------------------------------------------------------

    static Long longOrNull(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    static Integer intOrNull(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }
}
