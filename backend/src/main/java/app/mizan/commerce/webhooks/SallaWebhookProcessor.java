package app.mizan.commerce.webhooks;

import static app.mizan.commerce.support.JsonFields.requiredInstant;
import static app.mizan.commerce.support.JsonFields.requiredText;
import static app.mizan.commerce.support.JsonFields.trimmed;

import app.mizan.commerce.support.JsonFields;
import app.mizan.commerce.sync.CommerceSync;
import app.mizan.commerce.sync.StorePayments;
import app.mizan.platform.webhooks.ConnectorKind;
import app.mizan.platform.webhooks.ConnectorView;
import app.mizan.platform.webhooks.Connectors;
import app.mizan.platform.webhooks.WebhookEnvelope;
import app.mizan.platform.webhooks.WebhookProcessor;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code SALLA_MOCK}: the Salla-shaped KSA store (docs/spec/r2c.md 9.5). A delivery is {@code {event, data}}; amounts
 * are decimal strings in SAR, VAT included. The processor only translates the shapes: orders, labels and payments then
 * go through the same {@link CommerceSync} and {@link StorePayments} as the other connectors, on channel SALLA. Runs in
 * the platform's {@code platform.process-webhook} transaction.
 *
 * <ul>
 *   <li>{@code order.created}, {@code order.updated}: {@code data{id, reference_id, date, updated_at, currency,
 *       payment_method (cod|card), status, items[{id, sku, name, quantity, price, tax_rate, tax}], amounts{sub_total,
 *       shipping, tax, total}, customer{id, first_name, last_name, mobile}, shipping_address{region, city}}}; status
 *       {@code canceled} cancels the order.</li>
 *   <li>{@code order.payment.updated}: {@code data{order_id, transaction_id, amount, method, paid_at}}.</li>
 *   <li>{@code shipment.created}, {@code shipment.updated}: {@code data{order_id, awb, carrier, sequence, status,
 *       occurred_at, region, city, zone, weight_grams, cod_amount, items[{sku, quantity}]}}.</li>
 *   <li>{@code order.refunded}: {@code data{id, order_id, transaction_id, parent_transaction_id, amount,
 *       refunded_at}}.</li>
 *   <li>{@code invoice.created}: {@code data{order_id, invoice_number, uuid, issued_at}}.</li>
 * </ul>
 */
@Component
class SallaWebhookProcessor implements WebhookProcessor {

    private final CommerceSync sync;
    private final StorePayments payments;
    private final Connectors connectors;
    private final JsonMapper json;

    SallaWebhookProcessor(CommerceSync sync, StorePayments payments, Connectors connectors, JsonMapper json) {
        this.sync = sync;
        this.payments = payments;
        this.connectors = connectors;
        this.json = json;
    }

    @Override
    public ConnectorKind connectorKind() {
        return ConnectorKind.SALLA_MOCK;
    }

    @Override
    public Set<String> topics() {
        return Set.of("order.created", "order.updated", "order.payment.updated", "shipment.created",
                "shipment.updated", "order.refunded", "invoice.created");
    }

    @Override
    public void process(WebhookEnvelope envelope) {
        JsonNode data = envelope.payload().path("data");
        String topic = envelope.topic();
        switch (topic) {
            case "order.created", "order.updated" -> {
                boolean cancelled = "canceled".equalsIgnoreCase(trimmed(data, "status"));
                CommerceSync.Source source = source(envelope, cancelled ? "orders/cancelled" : topic);
                sync.applyOrder(order(data, cancelled), source);
                String region = trimmed(data.path("shipping_address"), "region");
                if (region != null) {
                    sync.applyOrderFacts(requiredText(data, "id"), region, null, null, null, source);
                }
            }
            case "order.payment.updated" -> payments.applyPaid(paid(data, provider(envelope)), source(envelope, topic));
            case "shipment.created", "shipment.updated" ->
                    sync.applyCourierStatus(status(data, provider(envelope)), source(envelope, topic));
            case "order.refunded" -> payments.applyRefund(refund(data, provider(envelope)), source(envelope, topic));
            case "invoice.created" -> sync.applyOrderFacts(requiredText(data, "order_id"), null,
                    requiredText(data, "invoice_number"), trimmed(data, "uuid"), requiredInstant(data, "issued_at"),
                    source(envelope, topic));
            default -> {
            }
        }
    }

    private static CommerceSync.Source source(WebhookEnvelope envelope, String topic) {
        return new CommerceSync.Source(envelope.connectorId(), envelope.inboxId(), envelope.providerEventId(), topic);
    }

    /** The party code of the platform wallet ({@code config.providerCode}). */
    private String provider(WebhookEnvelope envelope) {
        return connectors.find(envelope.connectorId()).map(ConnectorView::config)
                .map(c -> c.path("providerCode").asString("")).filter(s -> !s.isBlank()).orElse("SALLA");
    }

    private ObjectNode order(JsonNode data, boolean cancelled) {
        ObjectNode o = json.createObjectNode();
        o.put("id", requiredText(data, "id"));
        o.put("name", requiredText(data, "reference_id"));
        o.put("created_at", requiredText(data, "date"));
        String updatedAt = trimmed(data, "updated_at");
        o.put("updated_at", updatedAt == null ? requiredText(data, "date") : updatedAt);
        o.put("currency", requiredText(data, "currency"));
        o.putArray("payment_gateway_names")
                .add("cod".equalsIgnoreCase(trimmed(data, "payment_method")) ? "Cash on Delivery (COD)" : "Salla Pay");
        ArrayNode lines = o.putArray("line_items");
        for (JsonNode item : data.path("items")) {
            ObjectNode line = lines.addObject();
            line.put("id", requiredText(item, "id"));
            line.put("sku", requiredText(item, "sku"));
            line.put("title", trimmed(item, "name"));
            line.put("quantity", JsonFields.intValue(item, "quantity"));
            line.put("price", requiredText(item, "price"));
            tax(line, item, "tax");
        }
        JsonNode amounts = data.path("amounts");
        copy(amounts, "sub_total", o, "subtotal_price");
        copy(amounts, "tax", o, "total_tax");
        copy(amounts, "total", o, "total_price");
        String shipping = trimmed(amounts, "shipping");
        if (shipping != null) {
            ObjectNode line = o.putArray("shipping_lines").addObject();
            line.put("price", shipping);
            tax(line, amounts, "shipping_tax");
        }
        JsonNode c = data.path("customer");
        ObjectNode customer = o.putObject("customer");
        copy(c, "id", customer, "id");
        copy(c, "first_name", customer, "first_name");
        copy(c, "last_name", customer, "last_name");
        copy(c, "mobile", customer, "phone");
        ObjectNode address = o.putObject("shipping_address");
        copy(data.path("shipping_address"), "region", address, "province");
        copy(data.path("shipping_address"), "city", address, "city");
        if (cancelled) {
            o.put("cancelled_at", o.get("updated_at").asString());
            o.put("cancel_reason", "customer");
        }
        return o;
    }

    private static void tax(ObjectNode line, JsonNode from, String member) {
        String amount = trimmed(from, member);
        if (amount != null) {
            ObjectNode tax = line.putArray("tax_lines").addObject();
            tax.put("rate", trimmed(from, "tax_rate") == null ? "0.15" : trimmed(from, "tax_rate"));
            tax.put("price", amount);
        }
    }

    private ObjectNode paid(JsonNode data, String provider) {
        ObjectNode o = json.createObjectNode();
        o.put("id", requiredText(data, "order_id"));
        o.put("gateway", provider);
        o.put("payment_type", trimmed(data, "method"));
        ObjectNode tx = o.putArray("transactions").addObject();
        tx.put("id", requiredText(data, "transaction_id"));
        tx.put("kind", "capture");
        tx.put("amount", requiredText(data, "amount"));
        tx.put("processed_at", requiredText(data, "paid_at"));
        return o;
    }

    private ObjectNode refund(JsonNode data, String provider) {
        ObjectNode o = json.createObjectNode();
        o.put("id", requiredText(data, "id"));
        o.put("order_id", requiredText(data, "order_id"));
        o.put("created_at", requiredText(data, "refunded_at"));
        ObjectNode tx = o.putArray("transactions").addObject();
        tx.put("id", requiredText(data, "transaction_id"));
        tx.put("parent_id", requiredText(data, "parent_transaction_id"));
        tx.put("kind", "refund");
        tx.put("gateway", provider);
        tx.put("amount", requiredText(data, "amount"));
        tx.put("processed_at", requiredText(data, "refunded_at"));
        return o;
    }

    private ObjectNode status(JsonNode data, String provider) {
        ObjectNode o = json.createObjectNode();
        o.put("awb", requiredText(data, "awb"));
        o.put("provider", provider);
        o.put("carrier", requiredText(data, "carrier"));
        o.put("kind", "FORWARD");
        o.put("sequence", JsonFields.intValue(data, "sequence"));
        o.put("status", requiredText(data, "status"));
        o.put("occurredAt", requiredText(data, "occurred_at"));
        o.put("currency", "SAR");
        o.putObject("order").put("id", requiredText(data, "order_id"));
        ObjectNode to = o.putObject("destination");
        copy(data, "region", to, "governorate");
        copy(data, "city", to, "city");
        copy(data, "zone", to, "zone");
        Integer grams = JsonFields.intValue(data, "weight_grams");
        if (grams != null) {
            o.put("declaredWeightGrams", grams);
        }
        long cod = JsonFields.moneyOrZero(data, "cod_amount", "SAR");
        o.put("codAmountMinor", cod);
        boolean delivered = "DELIVERED".equalsIgnoreCase(trimmed(data, "status"));
        if (delivered) {
            o.put("collectedCodMinor", cod);
        }
        String reason = trimmed(data, "return_reason");
        if (reason != null) {
            o.put("returnReason", reason);
        }
        ArrayNode lines = o.putArray("lines");
        for (JsonNode item : data.path("items")) {
            ObjectNode line = lines.addObject();
            line.put("sku", requiredText(item, "sku"));
            Integer quantity = JsonFields.intValue(item, "quantity");
            line.put("quantity", quantity);
            if (delivered) {
                line.put("deliveredQuantity", quantity);
            }
        }
        return o;
    }

    private static void copy(JsonNode from, String member, ObjectNode to, String as) {
        String value = trimmed(from, member);
        if (value != null) {
            to.put(as, value);
        }
    }
}
