package app.mizan.tax.internal;

import app.mizan.tax.ReceivedDocument;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * Turns an ETA raw document (public SDK member names) into the canonical {@link ReceivedDocument} and the row values
 * of {@code tax.e_invoice_document} (r2a 2.5, r2c 3.4). Amounts are rounded half-up to the currency's 2 decimals
 * (ETA sends up to 5). A {@code Submitted} document is not stored yet ({@link #status} is empty).
 */
public final class EtaDocumentParser {

    static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");

    /** The row values of one document. */
    public record Parsed(String externalUuid, String submissionUuid, String longId, String internalId,
            String documentType, String typeVersion, String status, String issuerTaxId, String issuerName,
            String receiverTaxId, String receiverName, LocalDate issuedOn, Instant receivedAt, String currency,
            long netMinor, long vatMinor, long totalMinor, List<LineJson> lines, List<String> referencedUuids,
            String salesOrderReference, ReceivedDocument document) {
    }

    /** One line in the shape of the {@code lines} column. */
    public record LineJson(int lineNo, String description, String itemCode, String unitType, BigDecimal quantity,
            long unitPriceMinor, long discountMinor, long netMinor, int vatRateBp, long vatMinor, String taxCode) {
    }

    private EtaDocumentParser() {
    }

    /** VALID, INVALID, CANCELLED, REJECTED; empty for {@code Submitted} (or an unknown status). */
    public static Optional<String> status(String etaStatus) {
        String s = etaStatus == null ? "" : etaStatus.strip().toUpperCase(Locale.ROOT);
        return switch (s) {
            case "VALID", "INVALID", "CANCELLED", "REJECTED" -> Optional.of(s);
            default -> Optional.empty();
        };
    }

    public static String documentType(String typeName) {
        String t = typeName == null ? "I" : typeName.strip().toUpperCase(Locale.ROOT);
        return switch (t) {
            case "I", "INVOICE" -> "INVOICE";
            case "C", "CREDIT", "CREDIT_NOTE" -> "CREDIT_NOTE";
            case "D", "DEBIT", "DEBIT_NOTE" -> "DEBIT_NOTE";
            default -> throw new IllegalArgumentException("Unknown ETA document type " + typeName);
        };
    }

    /** The Mizan tax code of a purchase line by its T1 rate. */
    public static String taxCode(BigDecimal ratePercent) {
        if (ratePercent == null || ratePercent.signum() == 0) {
            return "EG-EXEMPT";
        }
        return ratePercent.compareTo(BigDecimal.TEN) == 0 ? "EG-VAT-10-PRO" : "EG-VAT-14";
    }

    public static Parsed parse(JsonNode d) {
        String uuid = text(d, "uuid");
        String status = status(text(d, "status")).orElse(null);
        String currency = Optional.ofNullable(text(d.path("invoiceLines").path(0).path("unitValue"), "currencySold"))
                .orElse("EGP");
        ZonedDateTime issued = Instant.from(OffsetDateTime.parse(text(d, "dateTimeIssued"))).atZone(CAIRO);
        String receivedText = text(d, "dateTimeReceived");
        Instant receivedAt = receivedText == null ? null : Instant.from(OffsetDateTime.parse(receivedText));
        List<LineJson> lines = new ArrayList<>();
        List<ReceivedDocument.Line> docLines = new ArrayList<>();
        int no = 0;
        for (JsonNode l : d.path("invoiceLines")) {
            no++;
            BigDecimal qty = dec(l, "quantity");
            long unitPrice = minor(dec(l.path("unitValue"), "amountEGP"));
            long discount = minor(dec(l.path("discount"), "amount"));
            long net = minor(dec(l, "netTotal"));
            BigDecimal rate = null;
            long vat = 0;
            for (JsonNode t : l.path("taxableItems")) {
                if ("T1".equalsIgnoreCase(text(t, "taxType"))) {
                    rate = dec(t, "rate");
                    vat += minor(dec(t, "amount"));
                }
            }
            String code = taxCode(rate);
            int rateBp = rate == null ? 0 : rate.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValue();
            String itemCode = text(l, "itemCode");
            lines.add(new LineJson(no, text(l, "description"), itemCode, text(l, "unitType"), qty, unitPrice, discount,
                    net, rateBp, vat, code));
            docLines.add(new ReceivedDocument.Line(no, text(l, "description"), itemCode, null, qty,
                    text(l, "unitType"), unitPrice, discount, net, rateBp == 0 ? "E" : "S", code, rateBp, vat, null));
        }
        long net = minor(dec(d, "netAmount"));
        long vat = 0;
        for (JsonNode t : d.path("taxTotals")) {
            if ("T1".equalsIgnoreCase(text(t, "taxType"))) {
                vat += minor(dec(t, "amount"));
            }
        }
        List<String> refs = new ArrayList<>();
        d.path("references").forEach(r -> refs.add(r.isString() ? r.asString() : text(r, "uuid")));
        JsonNode issuer = d.path("issuer");
        JsonNode receiver = d.path("receiver");
        ReceivedDocument document = new ReceivedDocument("ETA_JSON", text(d, "internalID"), uuid,
                issued.toLocalDate(), issued.toLocalTime().format(DateTimeFormatter.ISO_LOCAL_TIME),
                text(d, "documentType"), null,
                new ReceivedDocument.Party(text(issuer, "name"), text(issuer, "id"), null,
                        text(issuer.path("address"), "regionCity"), text(issuer.path("address"), "country")),
                new ReceivedDocument.Party(text(receiver, "name"), text(receiver, "id"), null,
                        text(receiver.path("address"), "regionCity"), text(receiver.path("address"), "country")),
                currency, net, vat, net + vat, null, docLines);
        return new Parsed(uuid, text(d, "submissionUUID"), text(d, "longId"), text(d, "internalID"),
                documentType(text(d, "documentType")), text(d, "documentTypeVersion"), status, text(issuer, "id"),
                Optional.ofNullable(text(issuer, "name")).orElse(""), text(receiver, "id"), text(receiver, "name"),
                issued.toLocalDate(), receivedAt, currency, net, vat, net + vat, lines, refs,
                text(d, "salesOrderReference"), document);
    }

    static long minor(BigDecimal amount) {
        return amount == null ? 0 : amount.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
    }

    private static BigDecimal dec(JsonNode node, String field) {
        JsonNode v = node.path(field);
        if (v.isMissingNode() || v.isNull()) {
            return null;
        }
        return v.isNumber() ? v.decimalValue() : new BigDecimal(v.asString().strip());
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asString();
    }
}
