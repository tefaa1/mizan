package app.mizan.tax.internal;

import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.time.AppClock;
import app.mizan.tax.TaxJobs;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tax.process-issued-documents} (r2b 5, 11.5): one SENT row per line of a published ISSUED_DOCUMENTS statement
 * (template {@code EG_ERECEIPTS_CSV_V1}), {@code source = RECEIPT_CSV}, {@code on conflict do nothing} on the uuid key.
 * Reads {@code intake.v_statement_line.payload}; member names in camelCase or the CSV's snake_case.
 */
@Component
class IssuedDocumentsHandler implements JobHandler {

    private static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final EInvoiceRows rows;
    private final AppClock clock;

    IssuedDocumentsHandler(JdbcClient jdbc, JsonMapper json, EInvoiceRows rows, AppClock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.rows = rows;
        this.clock = clock;
    }

    @Override
    public String type() {
        return TaxJobs.PROCESS_ISSUED_DOCUMENTS;
    }

    @Override
    public void handle(JsonNode payload) {
        UUID statementId = UUID.fromString(payload.path("statementId").asString());
        UUID entityId = UUID.fromString(payload.path("entityId").asString());
        String entityTaxId = jdbc.sql("""
                        select coalesce(settings ->> 'taxRegistrationNumber', '') from public.legal_entity where id = :e
                        """)
                .param("e", entityId).query(String.class).optional().orElse("");
        String entityName = jdbc.sql("select name_en from public.legal_entity where id = :e").param("e", entityId)
                .query(String.class).single();
        var lines = jdbc.sql("""
                        select payload::text as payload, reference, txn_date, currency
                        from intake.v_statement_line where statement_id = :s order by line_no
                        """)
                .param("s", statementId)
                .query((rs, i) -> new Object[] {rs.getString("payload"), rs.getString("reference"),
                        rs.getObject("txn_date", LocalDate.class), rs.getString("currency")})
                .list();
        UUID createdBy = rows.systemUser();
        for (Object[] line : lines) {
            JsonNode p = json.readTree((String) line[0]);
            String uuid = str(p, "receiptUuid", "receipt_uuid");
            if (uuid == null) {
                continue;
            }
            String type = String.valueOf(str(p, "type", "type")).toUpperCase(Locale.ROOT);
            String docType = type.startsWith("RET") ? "RETURN_RECEIPT" : "RECEIPT";
            String status = str(p, "status", "status");
            status = status == null ? "VALID" : status.toUpperCase(Locale.ROOT);
            LocalDate issuedOn = line[2] != null ? (LocalDate) line[2] : issued(str(p, "issuedAt", "issued_at"));
            long net = minor(p, "netMinor", "net");
            long vat = minor(p, "vatMinor", "vat");
            rows.insert(new EInvoiceRows.NewRow(entityId, "SENT", "EG", "RECEIPT_CSV", "RECEIPT_CSV", uuid, null, null,
                    str(p, "receiptNumber", "receipt_number"), docType, null, status, entityTaxId, entityName, null,
                    null, null, issuedOn, null, line[3] == null ? "EGP" : (String) line[3], net, vat, net + vat,
                    null, null, null, str(p, "orderReference", "order_reference"), statementId, null, null,
                    createdBy, null, null, null, null, null, null, null, null), clock.instant());
        }
    }

    private static LocalDate issued(String at) {
        if (at == null) {
            return null;
        }
        return at.length() == 10 ? LocalDate.parse(at)
                : Instant.from(OffsetDateTime.parse(at)).atZone(CAIRO).toLocalDate();
    }

    private static String str(JsonNode p, String camel, String snake) {
        JsonNode v = p.hasNonNull(camel) ? p.get(camel) : p.path(snake);
        return v.isMissingNode() || v.isNull() ? null : v.asString();
    }

    private static long minor(JsonNode p, String camelMinor, String snakeDecimal) {
        if (p.hasNonNull(camelMinor)) {
            return p.get(camelMinor).asLong();
        }
        String v = str(p, snakeDecimal, snakeDecimal);
        return v == null ? 0 : EtaDocumentParser.minor(new java.math.BigDecimal(v.strip()));
    }
}
