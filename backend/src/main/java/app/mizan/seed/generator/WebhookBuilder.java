package app.mizan.seed.generator;

import app.mizan.seed.generator.GeneratedWorld.CodChange;
import app.mizan.seed.generator.GeneratedWorld.Customer;
import app.mizan.seed.generator.GeneratedWorld.Order;
import app.mizan.seed.generator.GeneratedWorld.OrderLine;
import app.mizan.seed.generator.GeneratedWorld.Shipment;
import app.mizan.seed.generator.GeneratedWorld.ShipmentLine;
import app.mizan.seed.generator.GeneratedWorld.StatusChange;
import app.mizan.seed.generator.GeneratedWorld.WebhookEvent;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Builds the November webhook stream (docs/spec/generator.md section 5): Shopify-shaped order and fulfillment topics
 * from {@code SHOPIFY_MOCK} and the courier feed topics from {@code COURIER_FEED_MOCK}, in replay order.
 */
public final class WebhookBuilder {

    public static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");
    static final String SHOPIFY = "SHOPIFY_MOCK";
    static final String COURIER = "COURIER_FEED_MOCK";
    static final Map<String, String> TRACKING_COMPANY = Map.of(
            "SWIFT", "Swift Courier", "NILE", "Nile Express", "SHIPHUB", "ShipHub");
    private static final List<String> TOPIC_RANK = List.of("orders/create", "orders/updated", "orders/cancelled",
            "fulfillments/create", "shipments/cod_changed", "shipments/status");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DateTimeFormatter OFFSET = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private WebhookBuilder() {
    }

    private record Draft(Instant at, int rank, int orderNumber, String awb, int sequence, String connector,
                         String topic, String idKey, ObjectNode body) {
    }

    static List<WebhookEvent> build(GeneratedWorld w, long seed) {
        Map<Long, Customer> customers = new HashMap<>();
        for (Customer c : w.customers()) {
            customers.put(c.id(), c);
        }
        Map<Long, Order> ordersById = new HashMap<>();
        for (Order o : w.orders()) {
            ordersById.put(o.id(), o);
        }
        List<Draft> drafts = new ArrayList<>();
        for (Order o : w.orders()) {
            if (o.referenceOnly()) {
                continue;
            }
            Customer c = customers.get(o.customerId());
            drafts.add(draft(o.orderedAt(), "orders/create", o.number(), null, 0, SHOPIFY, o.name(),
                    orderBody(o, c, false, false)));
            if (o.editedAt() != null) {
                drafts.add(draft(o.editedAt(), "orders/updated", o.number(), null, 0, SHOPIFY,
                        o.name() + "@" + o.editedAt(), orderBody(o, c, true, false)));
            }
            if (o.cancelledAt() != null) {
                drafts.add(draft(o.cancelledAt(), "orders/cancelled", o.number(), null, 0, SHOPIFY, o.name(),
                        orderBody(o, c, true, true)));
            }
        }
        for (Shipment s : w.shipments()) {
            if (s.referenceOnly()) {
                continue;
            }
            Order o = ordersById.get(s.orderId());
            if (!s.kind().equals("CASH_COLLECTION")) {
                drafts.add(draft(s.pickedUpAt().minusMinutes(30), "fulfillments/create", o.number(), s.awb(), 0,
                        SHOPIFY, s.awb(), fulfillmentBody(o, s)));
            }
            for (StatusChange st : s.timeline()) {
                drafts.add(draft(st.at(), "shipments/status", o.number(), s.awb(), st.sequence(), COURIER,
                        s.awb() + "#" + st.sequence(), statusBody(o, s, st)));
            }
            for (CodChange c : s.codChanges()) {
                drafts.add(draft(c.changedAt(), "shipments/cod_changed", o.number(), s.awb(), c.sequence(), COURIER,
                        s.awb() + "#" + c.sequence(), codChangedBody(s, c)));
            }
        }
        drafts.sort(Comparator.comparing(Draft::at).thenComparingInt(Draft::rank)
                .thenComparingInt(Draft::orderNumber)
                .thenComparing(d -> d.awb() == null ? "" : d.awb())
                .thenComparingInt(Draft::sequence));
        List<WebhookEvent> out = new ArrayList<>();
        for (Draft d : drafts) {
            String name = seed + "|" + d.connector() + "|" + d.topic() + "|" + d.idKey();
            UUID id = UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
            out.add(new WebhookEvent(out.size() + 1, d.connector(), id.toString(), d.topic(), d.at(), d.body()));
        }
        return out;
    }

    private static Draft draft(LocalDateTime local, String topic, int orderNumber, String awb, int sequence,
                               String connector, String idKey, ObjectNode body) {
        return new Draft(local.atZone(CAIRO).toInstant(), TOPIC_RANK.indexOf(topic), orderNumber, awb, sequence,
                connector, topic, idKey, body);
    }

    static String cairo(LocalDateTime local) {
        return local.atZone(CAIRO).toOffsetDateTime().format(OFFSET);
    }

    private static String money(long minor) {
        return Amounts.plain(minor);
    }

    // ---------------------------------------------------------------- Shopify

    /** The Shopify-shaped order (REST Admin API order resource subset); edited = state after orders/updated. */
    static ObjectNode orderBody(Order o, Customer c, boolean edited, boolean cancelled) {
        List<OrderLine> lines = edited ? o.lines() : o.initialLines();
        long sub = lines.stream().mapToLong(OrderLine::grossMinor).sum();
        long list = lines.stream().mapToLong(l -> l.unitPriceMinor() * l.qty()).sum();
        long discount = lines.stream().mapToLong(OrderLine::discountMinor).sum();
        long shipping = sub >= Drafts.FREE_SHIPPING_FROM_MINOR ? 0 : Drafts.SHIPPING_MINOR;
        long shippingVat = Amounts.vatInGross(shipping, Drafts.VAT_BP);
        long tax = lines.stream().mapToLong(OrderLine::vatMinor).sum() + shippingVat;
        LocalDateTime updated = cancelled ? o.cancelledAt() : edited && o.editedAt() != null ? o.editedAt()
                : o.orderedAt();
        ObjectNode b = JSON.createObjectNode();
        b.put("id", o.id());
        b.put("admin_graphql_api_id", "gid://shopify/Order/" + o.id());
        b.put("name", o.name());
        b.put("order_number", o.number());
        b.put("email", c.email());
        b.put("phone", c.phone());
        b.put("created_at", cairo(o.orderedAt()));
        b.put("updated_at", cairo(updated));
        b.put("processed_at", cairo(o.orderedAt()));
        if (cancelled) {
            b.put("cancelled_at", cairo(o.cancelledAt()));
            b.put("cancel_reason", "customer");
        } else {
            b.putNull("cancelled_at");
            b.putNull("cancel_reason");
        }
        b.put("currency", "EGP");
        b.put("presentment_currency", "EGP");
        b.put("financial_status", cancelled ? "voided" : "pending");
        b.putNull("fulfillment_status");
        b.put("taxes_included", true);
        b.putArray("payment_gateway_names").add("Cash on Delivery (COD)");
        b.put("total_line_items_price", money(list));
        b.put("total_discounts", money(discount));
        b.put("subtotal_price", money(sub));
        b.put("total_shipping_price", money(shipping));
        b.put("total_tax", money(tax));
        b.put("total_price", money(sub + shipping));
        b.put("total_outstanding", money(cancelled ? 0 : sub + shipping));
        ArrayNode codes = b.putArray("discount_codes");
        if (o.discountCode() != null) {
            ObjectNode dc = codes.addObject();
            dc.put("code", o.discountCode());
            dc.put("amount", money(discount));
            dc.put("type", o.discountType());
        }
        b.put("tags", o.tags());
        if (o.note() == null) {
            b.putNull("note");
        } else {
            b.put("note", o.note());
        }
        ObjectNode cust = b.putObject("customer");
        cust.put("id", c.id());
        cust.put("first_name", c.firstName());
        cust.put("last_name", c.lastName());
        cust.put("email", c.email());
        cust.put("phone", c.phone());
        ObjectNode addr = b.putObject("shipping_address");
        addr.put("first_name", c.firstName());
        addr.put("last_name", c.lastName());
        addr.put("address1", c.address1());
        addr.put("city", c.city());
        addr.put("province", c.governorate());
        addr.put("country", "Egypt");
        addr.put("country_code", "EG");
        addr.put("phone", c.phone());
        ArrayNode items = b.putArray("line_items");
        for (OrderLine l : lines) {
            ObjectNode li = items.addObject();
            li.put("id", l.id());
            li.put("sku", l.sku());
            li.put("title", l.title());
            li.put("quantity", l.qty());
            li.put("price", money(l.unitPriceMinor()));
            li.put("total_discount", money(l.discountMinor()));
            li.put("grams", l.grams());
            li.put("taxable", true);
            li.put("requires_shipping", true);
            ArrayNode alloc = li.putArray("discount_allocations");
            if (l.discountMinor() != 0) {
                alloc.addObject().put("amount", money(l.discountMinor())).put("discount_application_index", 0);
            }
            taxLine(li.putArray("tax_lines"), l.vatMinor());
        }
        ArrayNode ship = b.putArray("shipping_lines");
        ObjectNode sl = ship.addObject();
        sl.put("code", "STANDARD");
        sl.put("title", shipping == 0 ? "Free delivery" : "Standard delivery");
        sl.put("price", money(shipping));
        taxLine(sl.putArray("tax_lines"), shippingVat);
        return b;
    }

    private static void taxLine(ArrayNode taxLines, long vatMinor) {
        ObjectNode t = taxLines.addObject();
        t.put("title", "VAT");
        t.put("rate", new BigDecimal("0.14"));
        t.put("price", money(vatMinor));
    }

    static ObjectNode fulfillmentBody(Order o, Shipment s) {
        ObjectNode b = JSON.createObjectNode();
        int index = s.kind().equals("FORWARD") ? 1 : 2;
        b.put("id", o.id() * 10 + index);
        b.put("order_id", o.id());
        b.put("name", o.name() + "." + index);
        b.put("status", "success");
        b.put("created_at", cairo(s.pickedUpAt().minusMinutes(30)));
        b.put("service", "manual");
        b.put("tracking_company", TRACKING_COMPANY.get(s.providerCode()));
        b.put("tracking_number", s.awb());
        b.putArray("tracking_numbers").add(s.awb());
        b.putNull("shipment_status");
        ArrayNode items = b.putArray("line_items");
        List<ShipmentLine> lines = s.lines();
        for (int i = 0; i < lines.size(); i++) {
            ShipmentLine l = lines.get(i);
            ObjectNode li = items.addObject();
            OrderLine ol = o.lines().stream().filter(x -> x.sku().equals(l.sku())).findFirst().orElse(null);
            if (ol == null) {
                li.putNull("id");
            } else {
                li.put("id", ol.id());
            }
            li.put("sku", l.sku());
            li.put("quantity", l.qty());
        }
        return b;
    }

    // ---------------------------------------------------------------- courier feed

    static ObjectNode statusBody(Order o, Shipment s, StatusChange st) {
        boolean last = st.sequence() == s.timeline().get(s.timeline().size() - 1).sequence();
        long codNow = s.initialCodMinor();
        for (CodChange c : s.codChanges()) {
            if (c.sequence() < st.sequence()) {
                codNow = c.newMinor();
            }
        }
        ObjectNode b = shipmentHeader(s);
        b.put("sequence", st.sequence());
        b.put("status", st.status());
        b.put("occurredAt", cairo(st.at()));
        ObjectNode ord = b.putObject("order");
        ord.put("id", o.id());
        ord.put("name", o.name());
        ObjectNode dest = b.putObject("destination");
        dest.put("governorate", s.governorate());
        dest.put("city", s.city());
        dest.put("zone", s.zone());
        b.put("declaredWeightGrams", s.declaredWeightGrams());
        b.put("currency", "EGP");
        b.put("codAmountMinor", codNow);
        if (last) {
            b.put("collectedCodMinor", s.collectedCodMinor());
            b.put("refusalFeeCollectedMinor", s.refusalFeeMinor());
        } else {
            b.putNull("collectedCodMinor");
            b.putNull("refusalFeeCollectedMinor");
        }
        if (last && s.returnReason() != null) {
            b.put("returnReason", s.returnReason());
        } else {
            b.putNull("returnReason");
        }
        ArrayNode lines = b.putArray("lines");
        for (ShipmentLine l : s.lines()) {
            ObjectNode n = lines.addObject();
            n.put("sku", l.sku());
            n.put("quantity", l.qty());
            if (last) {
                n.put("deliveredQuantity", s.status().equals("RETURNED") ? 0 : l.deliveredQty());
            } else {
                n.putNull("deliveredQuantity");
            }
        }
        ArrayNode returned = b.putArray("returnedLines");
        for (ShipmentLine l : s.returnedLines()) {
            returned.addObject().put("sku", l.sku()).put("quantity", l.qty());
        }
        if (s.relatedAwb() == null) {
            b.putNull("relatedAwb");
        } else {
            b.put("relatedAwb", s.relatedAwb());
        }
        return b;
    }

    static ObjectNode codChangedBody(Shipment s, CodChange c) {
        ObjectNode b = shipmentHeader(s);
        b.put("sequence", c.sequence());
        b.put("occurredAt", cairo(c.changedAt()));
        b.put("source", c.source());
        b.put("oldCodMinor", c.oldMinor());
        b.put("newCodMinor", c.newMinor());
        b.put("currency", "EGP");
        b.put("reason", c.reason());
        return b;
    }

    private static ObjectNode shipmentHeader(Shipment s) {
        ObjectNode b = JSON.createObjectNode();
        b.put("awb", s.awb());
        b.put("provider", s.providerCode());
        b.put("carrier", s.carrierCode());
        b.put("kind", s.kind());
        return b;
    }

    /** The backfill snapshot of a reference-only shipment: its final status body plus the whole timeline. */
    static ObjectNode backfillShipment(Order o, Shipment s) {
        StatusChange last = s.timeline().get(s.timeline().size() - 1);
        ObjectNode b = statusBody(o, s, last);
        ArrayNode timeline = b.putArray("timeline");
        for (StatusChange st : s.timeline()) {
            timeline.addObject().put("sequence", st.sequence()).put("status", st.status())
                    .put("occurredAt", cairo(st.at()));
        }
        return b;
    }
}
