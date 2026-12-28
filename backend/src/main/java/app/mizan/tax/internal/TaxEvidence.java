package app.mizan.tax.internal;

import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.calendar.BusinessCalendar;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.tax.FeeInvoiceEvidenced;
import app.mizan.tax.TaxJobs;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The fee-invoice tie-out and output-document coverage (r2b 3.2, 4.5, 6.3 T5-T6, 7.6), read from
 * {@code tax.fn_fee_invoice_tieout}, {@code tax.fn_output_coverage} and {@code tax.fn_vat_vs_authority}.
 */
@Service
public class TaxEvidence {

    static final Set<String> RESOLUTIONS = Set.of("LINKED", "EXPLAINED");
    static final Set<String> REASONS = Set.of("ISSUED_LATE", "CREDIT_PENDING", "TEST_DOCUMENT", "NOT_REQUIRED",
            "OTHER");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final AuditLog audit;
    private final BusinessEvents events;
    private final JobQueue jobs;
    private final CurrentUser user;
    private final LegalEntities entities;
    private final BusinessCalendar calendar;
    private final VatReturns returns;

    TaxEvidence(JdbcClient jdbc, JsonMapper json, AppClock clock, AuditLog audit, BusinessEvents events, JobQueue jobs,
            CurrentUser user, LegalEntities entities, BusinessCalendar calendar, VatReturns returns) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.events = events;
        this.jobs = jobs;
        this.user = user;
        this.entities = entities;
        this.calendar = calendar;
        this.returns = returns;
    }

    // ------------------------------------------------------------------------------------------- fee invoices

    /** Default key month: the month before the month of today. */
    public String defaultKeyMonth() {
        return clock.today().minusMonths(1).toString().substring(0, 7);
    }

    @Transactional(readOnly = true)
    public List<JsonNode> feeInvoices(UUID entityId, String keyMonth) {
        if (keyMonth == null || !keyMonth.matches("\\d{4}-\\d{2}")) {
            throw DomainException.badRequest("validation_failed", "keyMonth must be yyyy-mm.");
        }
        List<Map<String, Object>> rows = jdbc.sql("""
                        select t.*, p.name_en as provider_name,
                               (select x.id from disputes.v_exception x
                                where x.entity_id = :e and x.evidence_key = 'FEE_INVOICE_MISMATCH:' || t.provider_code
                                    || ':' || t.key_month limit 1) as exception_id
                        from tax.fn_fee_invoice_tieout(:e, :m) t
                                 left join public.party p on p.id = t.provider_party_id
                        """)
                .param("e", entityId).param("m", keyMonth).query().listOfRows();
        List<JsonNode> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            ObjectNode o = json.createObjectNode();
            o.put("providerPartyId", str(r.get("provider_party_id")));
            o.put("providerCode", (String) r.get("provider_code"));
            o.put("providerName", (String) r.get("provider_name"));
            o.put("keyMonth", (String) r.get("key_month"));
            o.put("feeinvKey", (String) r.get("feeinv_key"));
            o.put("statementsNetMinor", lng(r.get("statements_net_minor")));
            o.put("statementsVatMinor", lng(r.get("statements_vat_minor")));
            o.put("pendingVatMinor", lng(r.get("pending_vat_minor")));
            LocalDate since = date(r.get("pending_since"));
            o.put("pendingSince", since == null ? null : since.toString());
            if (since == null) {
                o.putNull("ageBd");
            } else {
                o.put("ageBd", calendar.businessDaysBetween(entityId, since, clock.today()));
            }
            if (r.get("document_id") == null) {
                o.putNull("document");
            } else {
                ObjectNode d = o.putObject("document");
                d.put("id", str(r.get("document_id")));
                d.put("internalId", (String) r.get("document_internal_id"));
                d.put("issuedOn", date(r.get("document_issued_on")).toString());
                d.put("netMinor", lng(r.get("document_net_minor")));
                d.put("vatMinor", lng(r.get("document_vat_minor")));
            }
            o.put("differenceNetMinor", lng(r.get("difference_net_minor")));
            o.put("differenceVatMinor", lng(r.get("difference_vat_minor")));
            o.put("toleranceMinor", lng(r.get("tolerance_minor")));
            o.put("status", (String) r.get("status"));
            o.put("exceptionId", str(r.get("exception_id")));
            out.add(o);
        }
        return out;
    }

    /** T6 FEE_INVOICE_CONFIRM: a CANDIDATE becomes MATCHED by submitting {@code FeeInvoiceEvidenced}. */
    @Transactional
    public JsonNode confirmFeeInvoice(UUID entityId, String feeinvKey, UUID documentId) {
        if (feeinvKey == null || !feeinvKey.matches("FEEINV:[A-Z0-9_-]+:\\d{4}-\\d{2}") || documentId == null) {
            throw DomainException.badRequest("validation_failed", "feeinvKey and documentId are required.");
        }
        String month = feeinvKey.substring(feeinvKey.length() - 7);
        JsonNode row = feeInvoices(entityId, month).stream()
                .filter(r -> feeinvKey.equals(r.path("feeinvKey").asString())).findFirst()
                .orElseThrow(() -> DomainException.notFound("Fee-invoice tie-out", feeinvKey));
        String status = row.path("status").asString();
        if ("MATCHED".equals(status)) {
            return row;
        }
        if (!"CANDIDATE".equals(status) || !documentId.toString().equals(row.path("document").path("id").asString())) {
            throw new DomainException("tieout_not_candidate", "This document is not a candidate for the key.",
                    HttpStatus.CONFLICT, Map.of("status", status));
        }
        LegalEntity entity = entities.find(entityId).orElseThrow();
        JsonNode doc = row.path("document");
        String externalUuid = jdbc.sql("select external_uuid from tax.e_invoice_document where id = :id")
                .param("id", documentId).query(String.class).single();
        LocalDate issuedOn = LocalDate.parse(doc.path("issuedOn").asString());
        FeeInvoiceEvidenced payload = new FeeInvoiceEvidenced(documentId, externalUuid,
                doc.path("internalId").asString(), UUID.fromString(row.path("providerPartyId").asString()),
                row.path("providerCode").asString(), feeinvKey, issuedOn, doc.path("netMinor").asLong(),
                doc.path("vatMinor").asLong(), row.path("statementsNetMinor").asLong(),
                row.path("statementsVatMinor").asLong(), row.path("pendingVatMinor").asLong());
        events.submit(new BusinessEventDraft(entityId, "FeeInvoiceEvidenced",
                "FeeInvoiceEvidenced:" + entity.code() + ":" + feeinvKey, issuedOn, "tax", "e_invoice_document",
                documentId, payload));
        audit.record("tax.fee_invoice_matched", "e_invoice_document", documentId.toString(),
                "Fee invoice " + payload.internalId() + " matched to " + feeinvKey,
                Map.of("feeinvKey", feeinvKey, "documentId", documentId));
        return feeInvoices(entityId, month).stream().filter(r -> feeinvKey.equals(r.path("feeinvKey").asString()))
                .findFirst().orElse(row);
    }

    /** {@code tax.fee-invoice-tieout}: one FEE_INVOICE_MISMATCH draft per MISMATCH row (disputes dedupes by key). */
    @Transactional
    public int raiseMismatches(UUID entityId, String keyMonth) {
        LegalEntity entity = entities.find(entityId).orElseThrow();
        List<Map<String, Object>> drafts = new ArrayList<>();
        for (JsonNode r : feeInvoices(entityId, keyMonth)) {
            if (!"MISMATCH".equals(r.path("status").asString())) {
                continue;
            }
            JsonNode doc = r.path("document");
            long documentTotal = doc.path("netMinor").asLong() + doc.path("vatMinor").asLong();
            long statementsTotal = r.path("statementsNetMinor").asLong() + r.path("statementsVatMinor").asLong();
            Map<String, Object> draft = new LinkedHashMap<>();
            draft.put("entityId", entityId);
            draft.put("type", "FEE_INVOICE_MISMATCH");
            draft.put("evidenceKey", "FEE_INVOICE_MISMATCH:" + r.path("providerCode").asString() + ":" + keyMonth);
            draft.put("providerPartyId", r.path("providerPartyId").asString());
            draft.put("statementLineIds", List.of());
            draft.put("exposureMinor", Math.abs(documentTotal - statementsTotal));
            draft.put("currency", entity.functionalCurrency());
            draft.put("triggerDate", clock.today());
            draft.put("evidence", r);
            drafts.add(draft);
            audit.record("tax.fee_invoice_mismatch_raised", "e_invoice_document", doc.path("id").asString(),
                    "Fee invoice of " + r.path("providerCode").asString() + " differs from the statements",
                    Map.of("feeinvKey", r.path("feeinvKey").asString()));
        }
        if (!drafts.isEmpty()) {
            jobs.enqueue(TaxJobs.DISPUTES_RAISE_EXCEPTIONS, Map.of("drafts", drafts));
        }
        return drafts.size();
    }

    // ----------------------------------------------------------------------------------------------- coverage

    @Transactional(readOnly = true)
    public JsonNode coverage(UUID entityId, UUID periodId) {
        List<Map<String, Object>> period = jdbc.sql("""
                        select code from ledger.v_fiscal_period where id = :p and entity_id = :e and kind = 'REGULAR'
                        """)
                .param("p", periodId).param("e", entityId).query().listOfRows();
        if (period.isEmpty()) {
            throw DomainException.notFound("Period", periodId);
        }
        LegalEntity entity = entities.find(entityId).orElseThrow();
        LocalDate today = clock.today();
        ObjectNode out = json.createObjectNode();
        out.put("periodId", periodId.toString());
        out.put("periodCode", (String) period.getFirst().get("code"));
        out.put("countryPack", entity.countryPack());
        ArrayNode findings = out.putArray("findings");
        Map<String, Integer> byType = new LinkedHashMap<>();
        int unresolved = 0;
        for (Map<String, Object> r : findingRows(entityId, periodId, today)) {
            findings.add(finding(r));
            byType.merge((String) r.get("type"), 1, Integer::sum);
            if (r.get("resolution") == null) {
                unresolved++;
            }
        }
        ObjectNode counts = out.putObject("counts");
        counts.put("total", findings.size());
        counts.put("unresolved", unresolved);
        ObjectNode types = counts.putObject("byType");
        byType.forEach(types::put);
        ObjectNode comparison = out.putObject("comparison");
        jdbc.sql("select * from tax.fn_vat_vs_authority(:e, :p, :today) where side = 'SALES'")
                .param("e", entityId).param("p", periodId).param("today", today).query().listOfRows()
                .forEach(r -> {
                    comparison.put("ledgerVatMinor", lng(r.get("ledger_vat_minor")));
                    comparison.put("documentedVatMinor", lng(r.get("documented_vat_minor")));
                    comparison.put("differenceMinor", lng(r.get("difference_minor")));
                    comparison.put("explainedMinor", lng(r.get("explained_minor")));
                    comparison.put("notDocumentBackedMinor", lng(r.get("not_document_backed_minor")));
                    comparison.put("unexplainedMinor", lng(r.get("unexplained_minor")));
                });
        Map<String, Object> sources = jdbc.sql("""
                        select count(*) filter (where source = 'ETA_SYNC') as eta_sent,
                               count(*) filter (where source = 'RECEIPT_CSV') as receipt_csv,
                               max(status_checked_at) filter (where source = 'ETA_SYNC') as last_sync_at
                        from tax.e_invoice_document where entity_id = :e and direction = 'SENT'
                        """)
                .param("e", entityId).query().singleRow();
        ObjectNode src = out.putObject("sources");
        src.put("etaSent", lng(sources.get("eta_sent")));
        src.put("receiptCsv", lng(sources.get("receipt_csv")));
        src.put("issuedDocumentRefs", "KSA".equals(entity.countryPack()) ? jdbc.sql(
                "select count(*) from commerce.v_issued_document_ref where entity_id = :e").param("e", entityId)
                .query(Long.class).single() : 0L);
        Object last = sources.get("last_sync_at");
        src.put("lastSyncAt", last == null ? null
                : OffsetDateTime.ofInstant(((Timestamp) last).toInstant(), ZoneOffset.UTC).toString());
        return out;
    }

    /** T6 COVERAGE_RESOLUTION: upsert per finding key in the period's VAT return (built as a DRAFT when absent). */
    @Transactional
    public JsonNode resolve(UUID entityId, UUID periodId, String findingKey, String resolution, String documentRef,
            String reasonCode, String note) {
        List<String> errors = new ArrayList<>();
        if (periodId == null) {
            errors.add("periodId");
        }
        if (findingKey == null || findingKey.isBlank()) {
            errors.add("findingKey");
        }
        if (resolution == null || !RESOLUTIONS.contains(resolution)) {
            errors.add("resolution");
        }
        if ("LINKED".equals(resolution) && (documentRef == null || documentRef.isBlank()
                || documentRef.length() > 100)) {
            errors.add("documentRef");
        }
        if ("EXPLAINED".equals(resolution) && (reasonCode == null || !REASONS.contains(reasonCode))) {
            errors.add("reasonCode");
        }
        if ("EXPLAINED".equals(resolution) && (note == null || note.strip().length() < 5 || note.length() > 500)) {
            errors.add("note");
        }
        if (!errors.isEmpty()) {
            throw new DomainException("validation_failed", "Invalid resolution: " + String.join(", ", errors) + ".",
                    HttpStatus.UNPROCESSABLE_CONTENT, Map.of("fields", errors));
        }
        UUID returnId = returns.ensureVatDraft(entityId, periodId);
        String state = jdbc.sql("select state from tax.vat_return where id = :id for update").param("id", returnId)
                .query(String.class).single();
        if ("LOCKED".equals(state) || "FILED".equals(state)) {
            throw DomainException.conflict("tax_return_locked", "This period's return is locked.");
        }
        LocalDate today = clock.today();
        Map<String, Object> finding = findingRows(entityId, periodId, today).stream()
                .filter(r -> findingKey.equals(r.get("finding_key"))).findFirst()
                .orElseThrow(() -> new DomainException("finding_not_found", "No such finding in this period.",
                        HttpStatus.NOT_FOUND));
        ObjectNode entry = json.createObjectNode();
        entry.put("findingKey", findingKey);
        entry.put("type", (String) finding.get("type"));
        entry.put("resolution", resolution);
        entry.put("documentRef", "LINKED".equals(resolution) ? documentRef.strip() : null);
        entry.put("reasonCode", "EXPLAINED".equals(resolution) ? reasonCode : null);
        entry.put("note", note == null ? null : note.strip());
        entry.put("resolvedBy", user.userId().toString());
        entry.put("resolvedAt", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).toString());
        jdbc.sql("""
                        update tax.vat_return
                        set coverage_resolutions = coalesce((select jsonb_agg(x) from jsonb_array_elements(
                                coverage_resolutions) x where x ->> 'findingKey' <> :key), '[]'::jsonb)
                                || jsonb_build_array(cast(:entry as jsonb)),
                            version = version + 1
                        where id = :id
                        """)
                .param("key", findingKey).param("entry", json.writeValueAsString(entry)).param("id", returnId)
                .update();
        audit.record("tax.coverage_resolved", "vat_return", returnId.toString(),
                "Coverage finding " + findingKey + " " + resolution.toLowerCase(),
                VatReturns.mapOf("findingKey", findingKey, "resolution", resolution, "reasonCode", reasonCode));
        return findingRows(entityId, periodId, today).stream().filter(r -> findingKey.equals(r.get("finding_key")))
                .findFirst().map(this::finding).orElseThrow();
    }

    private List<Map<String, Object>> findingRows(UUID entityId, UUID periodId, LocalDate today) {
        return jdbc.sql("select * from tax.fn_output_coverage(:e, :p, :today)")
                .param("e", entityId).param("p", periodId).param("today", today).query().listOfRows();
    }

    private JsonNode finding(Map<String, Object> r) {
        ObjectNode f = json.createObjectNode();
        f.put("findingKey", (String) r.get("finding_key"));
        f.put("type", (String) r.get("type"));
        f.put("orderNumber", (String) r.get("order_number"));
        f.put("awb", (String) r.get("awb"));
        f.put("shipmentId", str(r.get("shipment_id")));
        f.put("documentId", str(r.get("document_id")));
        f.put("documentRef", (String) r.get("document_ref"));
        putLong(f, "ledgerNetMinor", r.get("ledger_net_minor"));
        putLong(f, "ledgerVatMinor", r.get("ledger_vat_minor"));
        putLong(f, "documentNetMinor", r.get("document_net_minor"));
        putLong(f, "documentVatMinor", r.get("document_vat_minor"));
        putLong(f, "differenceVatMinor", r.get("difference_vat_minor"));
        LocalDate d = date(r.get("event_date"));
        f.put("eventDate", d == null ? null : d.toString());
        f.put("resolution", (String) r.get("resolution"));
        f.put("reasonCode", (String) r.get("reason_code"));
        f.put("resolutionNote", (String) r.get("resolution_note"));
        f.put("resolvedBy", str(r.get("resolved_by")));
        Object at = r.get("resolved_at");
        f.put("resolvedAt", at == null ? null
                : OffsetDateTime.ofInstant(((Timestamp) at).toInstant(), ZoneOffset.UTC).toString());
        return f;
    }

    private static void putLong(ObjectNode o, String name, Object v) {
        if (v == null) {
            o.putNull(name);
        } else {
            o.put(name, ((Number) v).longValue());
        }
    }

    private static long lng(Object v) {
        return v == null ? 0 : ((Number) v).longValue();
    }

    private static String str(Object v) {
        return v == null ? null : v.toString();
    }

    private static LocalDate date(Object v) {
        return v == null ? null : v instanceof Date d ? d.toLocalDate() : (LocalDate) v;
    }
}
