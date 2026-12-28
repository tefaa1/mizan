package app.mizan.tax.internal;

import app.mizan.platform.web.CursorPage;
import app.mizan.platform.web.DomainException;
import app.mizan.tax.web.EInvoiceDto;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** {@code GET /api/e-invoices} (r2a T1, r2-integration 4.2): keyset pages over {@code tax.v_e_invoice_document}. */
@Component
public class EInvoiceQueries {

    /** The list filters. */
    public record Filter(String direction, String source, String countryPack, String status, String evidenceStatus,
            String documentType, UUID counterpartyPartyId, LocalDate issuedFrom, LocalDate issuedTo, String q) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    EInvoiceQueries(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public EInvoiceDto one(UUID entityId, UUID id) {
        return jdbc.sql("select * from tax.v_e_invoice_document where entity_id = :e and id = :id")
                .param("e", entityId).param("id", id).query((rs, i) -> map(rs)).optional()
                .orElseThrow(() -> DomainException.notFound("E-invoice document", id));
    }

    @Transactional(readOnly = true)
    public CursorPage<EInvoiceDto> list(UUID entityId, Filter f, String cursor, Integer limit) {
        int max = limit == null ? 50 : Math.max(1, Math.min(limit, 200));
        LocalDate afterDate = null;
        UUID afterId = null;
        if (cursor != null && !cursor.isBlank()) {
            try {
                String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|");
                afterDate = LocalDate.parse(parts[0]);
                afterId = UUID.fromString(parts[1]);
            } catch (RuntimeException e) {
                throw DomainException.badRequest("invalid_cursor", "The cursor is not valid for this list.");
            }
        }
        List<EInvoiceDto> rows = jdbc.sql("""
                        select * from tax.v_e_invoice_document d
                        where d.entity_id = :e
                          and (cast(:direction as text) is null or d.direction = :direction)
                          and (cast(:source as text) is null or d.source = :source)
                          and (cast(:pack as text) is null or d.country_pack = :pack)
                          and (cast(:status as text) is null or d.status = :status)
                          and (cast(:evidence as text) is null or d.evidence_status = :evidence)
                          and (cast(:type as text) is null or d.document_type = :type)
                          and (cast(:party as uuid) is null or d.counterparty_party_id = :party)
                          and (cast(:from as date) is null or d.issued_on >= :from)
                          and (cast(:to as date) is null or d.issued_on <= :to)
                          and (cast(:q as text) is null or d.internal_id ilike '%' || :q || '%'
                               or d.issuer_name ilike '%' || :q || '%' or d.external_uuid = :q
                               or d.order_reference_normalized = :qn)
                          and (cast(:afterDate as date) is null or (d.issued_on, d.id) < (:afterDate, :afterId))
                        order by d.issued_on desc, d.id desc
                        limit :limit
                        """)
                .param("e", entityId).param("direction", f.direction()).param("source", f.source())
                .param("pack", f.countryPack()).param("status", f.status()).param("evidence", f.evidenceStatus())
                .param("type", f.documentType()).param("party", f.counterpartyPartyId()).param("from", f.issuedFrom())
                .param("to", f.issuedTo()).param("q", f.q() == null || f.q().isBlank() ? null : f.q().strip())
                .param("qn", OrderReferences.normalize(f.q())).param("afterDate", afterDate)
                .param("afterId", afterId).param("limit", max + 1)
                .query((rs, i) -> map(rs)).list();
        if (rows.size() <= max) {
            return CursorPage.last(rows);
        }
        EInvoiceDto last = rows.get(max - 1);
        String next = Base64.getUrlEncoder().withoutPadding().encodeToString((last.issuedOn() + "|" + last.id())
                .getBytes(StandardCharsets.UTF_8));
        return CursorPage.of(rows.subList(0, max), next);
    }

    private EInvoiceDto map(ResultSet rs) throws SQLException {
        return new EInvoiceDto(rs.getObject("id", UUID.class), rs.getString("direction"), rs.getString("country_pack"),
                rs.getString("source"), rs.getString("source_format"), rs.getString("external_uuid"),
                rs.getString("internal_id"), rs.getString("document_type"), rs.getString("status"),
                rs.getString("evidence_status"), rs.getString("issuer_tax_id"), rs.getString("issuer_name"),
                rs.getString("receiver_tax_id"), rs.getObject("counterparty_party_id", UUID.class),
                rs.getDate("issued_on").toLocalDate(), rs.getString("currency"), rs.getLong("net_minor"),
                rs.getLong("vat_minor"), rs.getLong("total_minor"), rs.getObject("bill_id", UUID.class),
                rs.getString("consignment_ref"), tree(rs.getString("checks")), tree(rs.getString("lines")),
                rs.getObject("raw_document_id", UUID.class), odt(rs.getTimestamp("created_at")),
                rs.getString("receiver_name"), rs.getString("order_reference"), rs.getString("type_code"),
                rs.getString("invoice_subtype"), tree(rs.getString("qr_fields")),
                tree(rs.getString("referenced_uuids")), odt(rs.getTimestamp("status_checked_at")));
    }

    private tools.jackson.databind.JsonNode tree(String text) {
        return text == null ? null : json.readTree(text);
    }

    private static OffsetDateTime odt(Timestamp ts) {
        return ts == null ? null : OffsetDateTime.ofInstant(ts.toInstant(), ZoneOffset.UTC);
    }
}
