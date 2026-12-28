package app.mizan.tax.mock;

import app.mizan.tax.internal.EtaApi;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * In-process ETA mock shaped after the public SDK's Search Documents and raw document APIs (r2a 6.6 "Mock"): direction
 * RECEIVED (the taxpayer is the receiver) or SENT (the issuer), search by submission date (Africa/Cairo), at most 30
 * days per window (400 {@code window_too_wide}), 429 above the rate, paging by continuation token.
 */
@Component
public class MockEtaApi implements EtaApi {

    static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");

    private final EtaMockStore store;
    private final JsonMapper json;

    MockEtaApi(EtaMockStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    @Override
    public SearchPage search(String taxpayerId, String direction, LocalDate from, LocalDate to, int pageSize,
            String continuationToken) {
        if (store.throttle(taxpayerId)) {
            throw new EtaException(429, "rate_limited", 2);
        }
        if (from.isAfter(to) || ChronoUnit.DAYS.between(from, to) > 30) {
            throw new EtaException(400, "window_too_wide", 0);
        }
        boolean received = "RECEIVED".equalsIgnoreCase(direction);
        List<JsonNode> matching = store.all().stream()
                .filter(d -> taxpayerId.equals((received ? d.path("receiver") : d.path("issuer")).path("id")
                        .asString("")))
                .filter(d -> {
                    LocalDate submitted = submittedOn(d);
                    return !submitted.isBefore(from) && !submitted.isAfter(to);
                })
                .sorted(Comparator.comparing((JsonNode d) -> d.path("dateTimeReceived").asString(""))
                        .thenComparing(d -> d.path("uuid").asString("")))
                .toList();
        int offset = continuationToken == null || continuationToken.isBlank() ? 0
                : Integer.parseInt(continuationToken.replace("o:", ""));
        int size = Math.max(1, Math.min(pageSize, 100));
        List<JsonNode> page = matching.subList(Math.min(offset, matching.size()),
                Math.min(offset + size, matching.size())).stream().map(this::summary).toList();
        String next = offset + size < matching.size() ? "o:" + (offset + size) : null;
        return new SearchPage(page, next);
    }

    @Override
    public JsonNode raw(String taxpayerId, String uuid) {
        if (store.throttle(taxpayerId)) {
            throw new EtaException(429, "rate_limited", 2);
        }
        JsonNode document = store.find(uuid);
        if (document == null) {
            throw new EtaException(404, "not_found", 0);
        }
        return document;
    }

    static LocalDate submittedOn(JsonNode document) {
        String at = document.path("dateTimeReceived").asString(document.path("dateTimeIssued").asString(""));
        return Instant.from(OffsetDateTime.parse(at)).atZone(CAIRO).toLocalDate();
    }

    private JsonNode summary(JsonNode d) {
        ObjectNode s = json.createObjectNode();
        s.put("uuid", d.path("uuid").asString());
        s.put("submissionUUID", d.path("submissionUUID").asString(null));
        s.put("longId", d.path("longId").asString(null));
        s.put("internalId", d.path("internalID").asString(null));
        s.put("typeName", d.path("documentType").asString("I"));
        s.put("typeVersionName", d.path("documentTypeVersion").asString("1.0"));
        s.put("issuerId", d.path("issuer").path("id").asString(null));
        s.put("issuerName", d.path("issuer").path("name").asString(null));
        s.put("receiverId", d.path("receiver").path("id").asString(null));
        s.put("receiverName", d.path("receiver").path("name").asString(null));
        s.put("dateTimeIssued", d.path("dateTimeIssued").asString(null));
        s.put("dateTimeReceived", d.path("dateTimeReceived").asString(null));
        s.set("totalSales", d.path("totalSalesAmount"));
        s.set("totalDiscount", d.path("totalDiscountAmount"));
        s.set("netAmount", d.path("netAmount"));
        s.set("total", d.path("totalAmount"));
        s.put("status", d.path("status").asString("Valid"));
        return s;
    }
}
