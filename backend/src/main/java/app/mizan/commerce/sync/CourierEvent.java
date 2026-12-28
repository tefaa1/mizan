package app.mizan.commerce.sync;

import static app.mizan.commerce.support.JsonFields.absent;
import static app.mizan.commerce.support.JsonFields.instant;
import static app.mizan.commerce.support.JsonFields.intValue;
import static app.mizan.commerce.support.JsonFields.longValue;
import static app.mizan.commerce.support.JsonFields.malformed;
import static app.mizan.commerce.support.JsonFields.requiredInstant;
import static app.mizan.commerce.support.JsonFields.requiredLong;
import static app.mizan.commerce.support.JsonFields.requiredText;
import static app.mizan.commerce.support.JsonFields.trimmed;

import app.mizan.commerce.Awb;
import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.sync.History.QtyLine;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;

/** Parsed courier-feed bodies (docs/spec/generator.md 5.2, docs/spec/commerce.md 8.3). Money is in minor units. */
public final class CourierEvent {

    private CourierEvent() {
    }

    /** A {@code shipments/status} body. */
    public record Status(String awb, String awbNormalized, String providerCode, String carrierCode, ShipmentKind kind,
            int sequence, String status, Instant occurredAt, String orderExternalId, String orderName,
            String governorate, String city, String zone, Integer declaredWeightGrams, String currency,
            Long codAmountMinor, Long collectedCodMinor, Long refusalFeeMinor, String returnReason,
            List<QtyLine> lines, List<QtyLine> returnedLines, String relatedAwb) {
    }

    /** A {@code shipments/cod_changed} body. */
    public record CodChanged(String awb, String awbNormalized, String providerCode, String carrierCode,
            ShipmentKind kind, int sequence, Instant occurredAt, String source, long oldMinor, long newMinor,
            String currency, String reason) {
    }

    public static Status status(JsonNode body) {
        String awb = requiredText(body, "awb");
        String normalized = Awb.normalize(awb);
        if (normalized == null) {
            throw malformed("awb", "has no letters or digits: " + awb);
        }
        JsonNode order = body.get("order");
        JsonNode destination = body.get("destination");
        String status = requiredText(body, "status").toUpperCase(Locale.ROOT).replace(' ', '_');
        return new Status(awb, normalized, requiredText(body, "provider").toUpperCase(Locale.ROOT),
                requiredText(body, "carrier").toUpperCase(Locale.ROOT), kind(body), sequence(body), status,
                requiredInstant(body, "occurredAt"),
                absent(order) ? null : trimmed(order, "id"), absent(order) ? null : trimmed(order, "name"),
                absent(destination) ? null : trimmed(destination, "governorate"),
                absent(destination) ? null : trimmed(destination, "city"),
                absent(destination) ? null : trimmed(destination, "zone"),
                intValue(body, "declaredWeightGrams"), currency(body), longValue(body, "codAmountMinor"),
                longValue(body, "collectedCodMinor"), longValue(body, "refusalFeeCollectedMinor"),
                trimmed(body, "returnReason"), qtyLines(body.get("lines"), true),
                qtyLines(body.get("returnedLines"), false), trimmed(body, "relatedAwb"));
    }

    public static CodChanged codChanged(JsonNode body) {
        String awb = requiredText(body, "awb");
        String normalized = Awb.normalize(awb);
        if (normalized == null) {
            throw malformed("awb", "has no letters or digits: " + awb);
        }
        String source = trimmed(body, "source");
        return new CodChanged(awb, normalized, upper(trimmed(body, "provider")), upper(trimmed(body, "carrier")),
                absent(body.get("kind")) ? null : kind(body), sequence(body), requiredInstant(body, "occurredAt"),
                source == null ? "COURIER_DASHBOARD" : source.toUpperCase(Locale.ROOT),
                requiredLong(body, "oldCodMinor"), requiredLong(body, "newCodMinor"), currency(body),
                trimmed(body, "reason"));
    }

    /** The occurred-at of any courier body, for ordering checks; {@code null} when absent. */
    static Instant occurredAt(JsonNode body) {
        return instant(body, "occurredAt");
    }

    private static int sequence(JsonNode body) {
        Integer sequence = intValue(body, "sequence");
        if (sequence == null || sequence < 1) {
            throw malformed("sequence", "must be a positive integer");
        }
        return sequence;
    }

    private static ShipmentKind kind(JsonNode body) {
        String kind = requiredText(body, "kind").toUpperCase(Locale.ROOT);
        try {
            return ShipmentKind.valueOf(kind);
        } catch (IllegalArgumentException e) {
            throw malformed("kind", "is not a shipment kind: " + kind);
        }
    }

    private static String currency(JsonNode body) {
        String currency = trimmed(body, "currency");
        return currency == null ? null : currency.toUpperCase(Locale.ROOT);
    }

    private static String upper(String value) {
        return value == null ? null : value.toUpperCase(Locale.ROOT);
    }

    private static List<QtyLine> qtyLines(JsonNode array, boolean delivered) {
        List<QtyLine> out = new ArrayList<>();
        if (absent(array)) {
            return out;
        }
        if (!array.isArray()) {
            throw malformed(delivered ? "lines" : "returnedLines", "is not an array");
        }
        for (JsonNode n : array) {
            String sku = requiredText(n, "sku").toUpperCase(Locale.ROOT);
            Integer quantity = intValue(n, "quantity");
            if (quantity == null || quantity < 1) {
                throw malformed("quantity", "must be positive for " + sku);
            }
            Integer deliveredQuantity = delivered ? intValue(n, "deliveredQuantity") : null;
            if (deliveredQuantity != null && (deliveredQuantity < 0 || deliveredQuantity > quantity)) {
                throw malformed("deliveredQuantity", "outside 0.." + quantity + " for " + sku);
            }
            out.add(new QtyLine(sku, quantity, deliveredQuantity));
        }
        return out;
    }
}
