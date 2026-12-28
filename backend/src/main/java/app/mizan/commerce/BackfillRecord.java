package app.mizan.commerce;

import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * One line of {@code backfill-orders.jsonl}: a Shopify-shaped order body and the final {@code shipments/status} body of
 * its parcel with a {@code timeline} array ({@code [{sequence, status, occurredAt}]}), docs/spec/generator.md 5.3.
 *
 * @param shipment {@code null} for an order that never shipped (cancelled before pickup)
 */
public record BackfillRecord(JsonNode order, JsonNode shipment) {

    public BackfillRecord {
        Objects.requireNonNull(order, "order");
    }
}
