package app.mizan.tax.internal;

import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.DocumentRef;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.party.PartyKind;
import app.mizan.platform.security.SystemUsers;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Writes and reads {@code tax.e_invoice_document} rows (the tax module's own table). */
@Component
public class EInvoiceRows {

    /** A row to insert; null members take the column default. */
    public record NewRow(UUID entityId, String direction, String countryPack, String source, String sourceFormat,
            String externalUuid, String submissionUuid, String longId, String internalId, String documentType,
            String typeVersion, String status, String issuerTaxId, String issuerName, String receiverTaxId,
            String receiverName, UUID counterpartyPartyId, LocalDate issuedOn, Instant receivedAt, String currency,
            long netMinor, long vatMinor, long totalMinor, Object lines, Object payload, Object referencedUuids,
            String orderReference, UUID importStatementId, UUID rawDocumentId, UUID billId, UUID createdBy,
            String typeCode, String invoiceSubtype, String consignmentRef, String qrText, Object qrFields,
            Object checks, String evidenceStatus, String sha256Hex) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Parties parties;
    private final Documents documents;
    private final SystemUsers systemUsers;

    EInvoiceRows(JdbcClient jdbc, JsonMapper json, Parties parties, Documents documents, SystemUsers systemUsers) {
        this.jdbc = jdbc;
        this.json = json;
        this.parties = parties;
        this.documents = documents;
        this.systemUsers = systemUsers;
    }

    /** Inserts the row unless its uuid key exists ({@code on conflict do nothing}); returns the new id. */
    public Optional<UUID> insert(NewRow r, Instant now) {
        UUID id = Ids.newId();
        int n = jdbc.sql("""
                        insert into tax.e_invoice_document
                            (id, tenant_id, entity_id, direction, country_pack, source, source_format, external_uuid,
                             submission_uuid, long_id, internal_id, document_type, type_version, status,
                             issuer_tax_id, issuer_name, receiver_tax_id, receiver_name, counterparty_party_id,
                             issued_on, received_at, currency, net_minor, vat_minor, total_minor, lines, payload,
                             referenced_uuids, order_reference, order_reference_normalized, import_statement_id,
                             raw_document_id, bill_id, status_checked_at, created_by, created_at, type_code,
                             invoice_subtype, consignment_ref, qr_text, qr_fields, checks, evidence_status, sha256_hex)
                        select :id, e.tenant_id, e.id, :direction, :pack, :source, :format, :externalUuid,
                               :submissionUuid, :longId, :internalId, :documentType, :typeVersion, :status,
                               :issuerTaxId, :issuerName, :receiverTaxId, :receiverName, :counterparty,
                               :issuedOn, :receivedAt, :currency, :net, :vat, :total, cast(:lines as jsonb),
                               cast(:payload as jsonb), cast(:refs as jsonb), :orderRef, :orderRefNorm, :statement,
                               :rawDoc, :billId, :now, :createdBy, :now, :typeCode, :subtype, :consignment, :qrText,
                               cast(:qrFields as jsonb), cast(:checks as jsonb), :evidence, :sha
                        from public.legal_entity e
                        where e.id = :entity
                        on conflict (tenant_id, entity_id, direction, external_uuid) do nothing
                        """)
                .param("id", id).param("entity", r.entityId()).param("direction", r.direction())
                .param("pack", r.countryPack() == null ? "EG" : r.countryPack()).param("source", r.source())
                .param("format", r.sourceFormat() == null ? "ETA_JSON" : r.sourceFormat())
                .param("externalUuid", r.externalUuid()).param("submissionUuid", r.submissionUuid())
                .param("longId", r.longId()).param("internalId", r.internalId())
                .param("documentType", r.documentType()).param("typeVersion", r.typeVersion())
                .param("status", r.status()).param("issuerTaxId", r.issuerTaxId())
                .param("issuerName", r.issuerName()).param("receiverTaxId", r.receiverTaxId())
                .param("receiverName", r.receiverName()).param("counterparty", r.counterpartyPartyId())
                .param("issuedOn", r.issuedOn())
                .param("receivedAt", r.receivedAt() == null ? null : Timestamp.from(r.receivedAt()))
                .param("currency", r.currency()).param("net", r.netMinor()).param("vat", r.vatMinor())
                .param("total", r.totalMinor()).param("lines", toJson(r.lines(), "[]"))
                .param("payload", toJson(r.payload(), "{}")).param("refs", toJson(r.referencedUuids(), "[]"))
                .param("orderRef", r.orderReference())
                .param("orderRefNorm", OrderReferences.normalize(r.orderReference()))
                .param("statement", r.importStatementId()).param("rawDoc", r.rawDocumentId())
                .param("billId", r.billId()).param("now", Timestamp.from(now)).param("createdBy", r.createdBy())
                .param("typeCode", r.typeCode()).param("subtype", r.invoiceSubtype())
                .param("consignment", r.consignmentRef()).param("qrText", r.qrText())
                .param("qrFields", r.qrFields() == null ? null : toJson(r.qrFields(), "{}"))
                .param("checks", toJson(r.checks(), "[]")).param("evidence", r.evidenceStatus())
                .param("sha", r.sha256Hex())
                .update();
        return n == 1 ? Optional.of(id) : Optional.empty();
    }

    /** Id, status and bill of an existing document by its key. */
    public record Existing(UUID id, String status, UUID billId) {
    }

    public Optional<Existing> find(UUID entityId, String direction, String externalUuid) {
        return jdbc.sql("""
                        select id, status, bill_id from tax.e_invoice_document
                        where entity_id = :e and direction = :d and external_uuid = :u
                        """)
                .param("e", entityId).param("d", direction).param("u", externalUuid)
                .query((rs, i) -> new Existing(rs.getObject("id", UUID.class), rs.getString("status"),
                        rs.getObject("bill_id", UUID.class)))
                .optional();
    }

    /** Links a bill (only from null or to the same value); returns false when another bill is linked. */
    public boolean linkBill(UUID documentId, UUID billId) {
        return jdbc.sql("""
                        update tax.e_invoice_document set bill_id = :bill, version = version + 1
                        where id = :id and (bill_id is null or bill_id = :bill)
                        """)
                .param("id", documentId).param("bill", billId).update() == 1;
    }

    /** The parties of the tenant whose tax id is set, by normalized tax id (digits only). */
    public Map<String, Party> partiesByTaxId() {
        Map<String, Party> out = new HashMap<>();
        for (PartyKind kind : List.of(PartyKind.SUPPLIER, PartyKind.PROVIDER, PartyKind.TAX_AUTHORITY)) {
            for (Party p : parties.list(kind)) {
                String key = taxKey(p.taxId());
                if (key != null) {
                    out.putIfAbsent(key, p);
                }
            }
        }
        return out;
    }

    public static String taxKey(String taxId) {
        if (taxId == null) {
            return null;
        }
        String digits = taxId.replaceAll("[^0-9A-Za-z]", "");
        return digits.isEmpty() ? null : digits;
    }

    /** Stores the raw bytes as an UPLOAD document under {@code subjectKey}, reusing one already stored. */
    public UUID storeRaw(UUID entityId, String subjectKey, String fileName, String contentType, byte[] bytes) {
        Optional<DocumentRef> existing = documents.findBySubjectKey(subjectKey);
        if (existing.isPresent()) {
            return existing.get().id();
        }
        return documents.store(new NewDocument(entityId, DocumentKind.UPLOAD, "e_invoice_document", null, subjectKey,
                fileName, contentType, null), bytes).id();
    }

    /** The tenant's system user, or null when the tenant has none (test tenants). */
    public UUID systemUser() {
        try {
            return systemUsers.id();
        } catch (IllegalStateException e) {
            return null;
        }
    }

    public String toJson(Object value, String empty) {
        return value == null ? empty : json.writeValueAsString(value);
    }
}
