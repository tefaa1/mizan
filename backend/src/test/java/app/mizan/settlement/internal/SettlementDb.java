package app.mizan.settlement.internal;

import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.owner;

import app.mizan.platform.ids.Ids;
import app.mizan.seed.generator.GeneratedWorld;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Upstream rows for settlement ITs, written with the owner connection in the shapes commerce and intake store them:
 * a tenant with entity EG01, users, the five PROVIDER parties, generator shipments ({@code commerce.sales_order},
 * {@code commerce.shipment} with its COD and status history, partial-delivery lines) and generator statements
 * ({@code intake.import_file}, {@code intake.statement}, canonical {@code intake.statement_line} payloads).
 */
final class SettlementDb {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");

    final UUID tenant;
    final UUID entity;
    final UUID uploader;
    final UUID manager;
    final Map<String, UUID> parties = new LinkedHashMap<>();
    final Map<String, UUID> orders = new HashMap<>();
    final Map<String, UUID> shipments = new HashMap<>();

    SettlementDb() {
        tenant = createTenant("Settlement IT", "REAL", "{}");
        entity = createEntity(tenant, "EG01");
        uploader = createUser(tenant, "finance_analyst", "Amal Analyst");
        manager = createUser(tenant, "finance_manager", "Fatma Finance");
        createUser(tenant, "system", "System");
        for (String code : WorldFixture.PROVIDERS) {
            UUID id = Ids.newId();
            owner().sql("""
                            insert into party (id, tenant_id, kind, code, name_en, name_ar)
                            values (:id, :t, 'PROVIDER', :code, :code, :code)
                            """).param("id", id).param("t", tenant).param("code", code).update();
            parties.put(code, id);
        }
    }

    UUID party(String code) {
        return parties.get(code);
    }

    // --- commerce ----------------------------------------------------------------------------------------------------

    UUID shipment(GeneratedWorld.Shipment s) {
        return shipment(s, true);
    }

    /**
     * A shipment as commerce stores it. With {@code deliveryEventSubmitted} its delivery business event (the key
     * commerce projects, when it projects one) is in the ledger as POSTED, as in a live tenant where the store and
     * courier events arrive before the statement; without it the event is still due (fix M3).
     */
    UUID shipment(GeneratedWorld.Shipment s, boolean deliveryEventSubmitted) {
        UUID existing = shipments.get(s.awb());
        if (existing != null) {
            return existing;
        }
        String orderNumber = s.orderName().startsWith("#") ? s.orderName().substring(1) : s.orderName();
        Timestamp at = Timestamp.from(s.pickedUpAt().atZone(CAIRO).toInstant());
        UUID order = orders.computeIfAbsent(orderNumber, number -> {
            UUID id = Ids.newId();
            owner().sql("""
                            insert into commerce.sales_order (id, tenant_id, entity_id, source, channel, external_id,
                                order_number, ordered_at, ordered_on, payment_method, status, reference_only, currency,
                                subtotal_minor, tax_minor, total_minor, source_updated_at, created_at, updated_at)
                            values (:id, :t, :e, 'SEED', 'SHOPIFY', :ext, :number, :at, :on, 'COD', 'SHIPPED',
                                    :ref, 'EGP', 0, 0, 0, :at, :at, :at)
                            """)
                    .param("id", id).param("t", tenant).param("e", entity).param("ext", "ext-" + number)
                    .param("number", number).param("at", at).param("on", s.pickedUpAt().toLocalDate())
                    .param("ref", s.referenceOnly()).update();
            return id;
        });
        Integer ofd = null;
        int last = 0;
        for (GeneratedWorld.StatusChange change : s.timeline()) {
            if ("OUT_FOR_DELIVERY".equals(change.status())) {
                ofd = change.sequence();
            }
            last = Math.max(last, change.sequence());
        }
        ArrayNode history = JSON.createArrayNode();
        for (GeneratedWorld.CodChange change : s.codChanges()) {
            ObjectNode entry = history.addObject();
            entry.put("seq", change.sequence());
            entry.put("source", change.source());
            entry.put("oldMinor", change.oldMinor());
            entry.put("newMinor", change.newMinor());
            entry.put("changedAt", change.changedAt().atZone(CAIRO).toInstant().toString());
            entry.put("reason", change.reason());
            last = Math.max(last, change.sequence());
        }
        LocalDate finalOn = s.finalOn();
        boolean delivered = "DELIVERED".equals(s.status()) || "PARTIALLY_DELIVERED".equals(s.status());
        UUID id = Ids.newId();
        owner().sql("""
                        insert into commerce.shipment (id, tenant_id, entity_id, order_id, awb, kind, status,
                            provider_party_id, carrier_party_id, currency, initial_cod_minor, cod_history,
                            final_cod_minor, refusal_fee_minor, return_reason, declared_weight_grams, governorate,
                            city, zone, last_sequence, ofd_sequence, final_sequence, picked_up_on,
                            out_for_delivery_on, delivered_on, returned_on, lost_on, reference_only, created_at, updated_at)
                        values (:id, :t, :e, :order, :awb, :kind, :status, :provider, :carrier, 'EGP', :initial,
                                cast(:history as jsonb), :final, :refusal, :reason, :grams, :gov, :city, :zone, :last,
                                :ofd, :finalSeq, :picked, :ofdOn, :deliveredOn, :returnedOn, :lostOn, :ref, :at, :at)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("order", order).param("awb", s.awb())
                .param("kind", s.kind()).param("status", s.status()).param("provider", party(s.providerCode()))
                .param("carrier", party(s.carrierCode())).param("initial", s.initialCodMinor())
                .param("history", history.toString()).param("final", s.collectedCodMinor())
                .param("refusal", s.refusalFeeMinor()).param("reason", s.returnReason())
                .param("grams", s.declaredWeightGrams()).param("gov", s.governorate()).param("city", s.city())
                .param("zone", s.zone()).param("last", last).param("ofd", ofd).param("finalSeq", last)
                .param("picked", s.pickedUpAt().toLocalDate())
                .param("ofdOn", s.outForDeliveryAt() == null ? null : s.outForDeliveryAt().toLocalDate())
                .param("deliveredOn", delivered ? finalOn : null)
                .param("returnedOn", "RETURNED".equals(s.status()) ? finalOn : null)
                .param("lostOn", "LOST".equals(s.status()) ? finalOn : null)
                .param("ref", s.referenceOnly()).param("at", at).update();
        if ("PARTIALLY_DELIVERED".equals(s.status())) {
            int lineNo = 1;
            for (GeneratedWorld.ShipmentLine line : s.lines()) {
                owner().sql("""
                                insert into commerce.shipment_line (id, tenant_id, entity_id, shipment_id, line_no,
                                    direction, sku, qty, delivered_qty, gross_minor, delivered_gross_minor,
                                    delivered_vat_minor, delivered_net_minor, created_at, updated_at)
                                values (:id, :t, :e, :shipment, :no, 'OUT', :sku, :qty, :dq, :gross, :dg, 0, :dg,
                                        :at, :at)
                                """)
                        .param("id", Ids.newId()).param("t", tenant).param("e", entity).param("shipment", id)
                        .param("no", lineNo++).param("sku", line.sku()).param("qty", line.qty())
                        .param("dq", line.deliveredQty()).param("gross", line.grossMinor())
                        .param("dg", line.deliveredGrossMinor()).param("at", at).update();
            }
        }
        if (deliveryEventSubmitted) {
            deliveryEvent(id, at);
        }
        shipments.put(s.awb(), id);
        return id;
    }

    /** Records the delivery business event of a shipment as POSTED (no journal: settlement only looks it up). */
    void deliveryEvent(UUID shipmentId, Timestamp at) {
        owner().sql("""
                        insert into ledger.business_event (id, tenant_id, entity_id, event_type, event_key,
                            document_date, source_module, source_type, source_id, payload, status, posted_at,
                            created_at)
                        select :eventId, s.tenant_id, s.entity_id, s.business_event_type, s.business_event_key,
                               coalesce(s.delivered_on, s.returned_on, s.picked_up_on), 'commerce', 'shipment', s.id,
                               '{}'::jsonb, 'POSTED', :at, :at
                        from commerce.v_shipment s
                        where s.id = :id and s.business_event_key is not null
                        on conflict do nothing
                        """)
                .param("eventId", Ids.newId()).param("id", shipmentId).param("at", at).update();
    }

    // --- intake ------------------------------------------------------------------------------------------------------

    /** A published statement with the generator's lines; returns its id. */
    UUID statement(GeneratedWorld.ProviderStatement gs, UUID supersedes, Long declaredNet) {
        Instant at = Instant.parse("2026-12-01T08:00:00Z");
        String fileName = gs.fileName() + "#" + UUID.randomUUID();
        byte[] content = fileName.getBytes(StandardCharsets.UTF_8);
        byte[] sha = sha256(content);
        owner().sql("insert into document_blob (sha256, bytes, size_bytes) values (:sha, :bytes, :size) "
                        + "on conflict do nothing")
                .param("sha", sha).param("bytes", content).param("size", content.length).update();
        UUID document = Ids.newId();
        owner().sql("""
                        insert into document (id, tenant_id, entity_id, kind, subject_type, file_name, content_type,
                                              size_bytes, sha256, created_by)
                        values (:id, :t, :e, 'UPLOAD', 'intake.import_file', :name, 'text/csv', :size, :sha, :user)
                        """)
                .param("id", document).param("t", tenant).param("e", entity).param("name", gs.fileName())
                .param("size", content.length).param("sha", sha).param("user", uploader).update();
        UUID file = Ids.newId();
        owner().sql("""
                        insert into intake.import_file (id, tenant_id, entity_id, file_name, content_type, size_bytes,
                            sha256, document_id, format, kind, counterparty_party_id, state, uploaded_by, uploaded_at,
                            state_changed_at)
                        values (:id, :t, :e, :name, 'text/csv', :size, :sha, :document, 'CSV', 'REMITTANCE',
                                :provider, 'UPLOADED', :user, :at, :at)
                        """)
                .param("id", file).param("t", tenant).param("e", entity).param("name", gs.fileName())
                .param("size", content.length).param("sha", sha).param("document", document)
                .param("provider", party(gs.providerCode())).param("user", uploader)
                .param("at", Timestamp.from(at)).update();
        UUID id = Ids.newId();
        owner().sql("""
                        insert into intake.statement (id, tenant_id, entity_id, import_file_id, kind,
                            counterparty_party_id, statement_ref, statement_key, period_start, period_end,
                            statement_date, revision, supersedes_statement_id, state, oracle_method, currency,
                            declared_net_minor, computed_net_minor, line_count, lines_hash, published_at,
                            state_changed_at, created_at)
                        values (:id, :t, :e, :file, 'REMITTANCE', :provider, :ref, :key, :from, :to, :date, :revision,
                                :supersedes, 'PUBLISHED', 'SUMMARY_TOTALS', 'EGP', :declared, :computed, :count, :hash,
                                :at, :at, :at)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("file", file)
                .param("provider", party(gs.providerCode())).param("ref", gs.statementRef())
                .param("key", gs.statementKey()).param("from", gs.periodStart()).param("to", gs.periodEnd())
                .param("date", gs.statementDate()).param("revision", gs.revision()).param("supersedes", supersedes)
                .param("declared", declaredNet).param("computed", gs.netMinor()).param("count", gs.lines().size())
                .param("hash", HexFormat.of().formatHex(sha256(id.toString().getBytes(StandardCharsets.UTF_8))))
                .param("at", Timestamp.from(at)).update();
        for (GeneratedWorld.StatementLine l : gs.lines()) {
            line(id, gs, l, at);
        }
        return id;
    }

    private void line(UUID statement, GeneratedWorld.ProviderStatement gs, GeneratedWorld.StatementLine l,
            Instant at) {
        String order = WorldFixture.orderNumber(gs, l);
        ObjectNode payload = JSON.createObjectNode();
        payload.put("kind", "REMITTANCE");
        payload.put("lineNo", l.lineNo());
        payload.put("lineType", "PARCEL");
        payload.put("awb", l.awb());
        payload.put("orderNumber", order);
        payload.put("carrierCode", "SHIPHUB".equals(gs.providerCode()) ? l.carrierCode() : null);
        payload.put("eventDate", l.eventDate().toString());
        payload.put("status", WorldFixture.status(l));
        payload.put("returnReason", l.returnReason());
        payload.put("currency", "EGP");
        payload.put("codMinor", l.codMinor());
        ObjectNode fees = payload.putObject("fees");
        WorldFixture.fees(l).forEach((type, amount) -> fees.put(type.name(), amount));
        payload.put("vatMinor", l.vatMinor());
        payload.put("netMinor", l.netMinor());
        payload.put("weightGrams", l.weightGrams());
        payload.put("zone", l.zone());
        owner().sql("""
                        insert into intake.statement_line (id, tenant_id, entity_id, statement_id, line_no, line_type,
                            line_key, line_hash, txn_date, reference, reference_normalized, awb, awb_normalized,
                            carrier_code, amount_minor, currency, payload, created_at)
                        values (:id, :t, :e, :statement, :no, 'PARCEL', :key, :hash, :date, :ref, :refNorm, :awb,
                                :awb, :carrier, :amount, 'EGP', cast(:payload as jsonb), :at)
                        """)
                .param("id", Ids.newId()).param("t", tenant).param("e", entity).param("statement", statement)
                .param("no", l.lineNo()).param("key", "AWB:" + l.awb() + ":" + l.lineNo())
                .param("hash", HexFormat.of().formatHex(sha256((statement + "|" + l.lineNo())
                        .getBytes(StandardCharsets.UTF_8))))
                .param("date", l.eventDate()).param("ref", order).param("refNorm", order).param("awb", l.awb())
                .param("carrier", "SHIPHUB".equals(gs.providerCode()) ? l.carrierCode() : null)
                .param("amount", l.netMinor()).param("payload", payload.toString())
                .param("at", Timestamp.from(at)).update();
    }

    void setState(UUID statement, String state) {
        owner().sql("update intake.statement set state = :s where id = :id").param("s", state).param("id", statement)
                .update();
    }

    List<Map<String, Object>> jobs(String type) {
        return owner().sql("""
                        select payload::text as payload from work_item
                        where tenant_id = :t and type = :type order by created_at, id
                        """).param("t", tenant).param("type", type).query().listOfRows();
    }

    static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
