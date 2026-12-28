package app.mizan.commerce.sync;

import app.mizan.commerce.GatewayRefundIssued;
import app.mizan.commerce.OrdersChanged;
import app.mizan.commerce.PaymentCaptured;
import app.mizan.commerce.refunds.RefundService;
import app.mizan.commerce.support.CommerceRejected;
import app.mizan.commerce.support.CommerceRetryLater;
import app.mizan.commerce.support.JsonFields;
import app.mizan.commerce.web.RefundLineDto;
import app.mizan.commerce.web.RefundUpsertRequest;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Store payments and refunds (docs/spec/r2c.md 2.5 "One refund topic, two owners", 9.5; r2a 7.5): Shopify
 * {@code orders/paid} appends gateway CAPTURE entries to {@code sales_order.payments} and submits
 * {@code PaymentCaptured}; {@code refunds/create} appends REFUND entries for a prepaid order, then either submits
 * {@code GatewayRefundIssued} (no delivered FORWARD shipment) or creates R2a's REQUESTED customer refund. A replayed
 * webhook is a no-op: the order row is locked and a {@code transactionRef} already in the array is skipped.
 *
 * <p>Payload shapes (mock, Shopify-like): {@code orders/paid} {@code {id, gateway, payment_type, transactions[{id,
 * kind (capture|sale), amount, processed_at}]}}; {@code refunds/create} {@code {id, order_id, created_at, note,
 * refund_line_items[{line_item_id, quantity, restock_type}], shipping{amount}, transactions[{id, kind (refund),
 * gateway, amount, parent_id, processed_at}]}}. Amounts are decimal strings in the order currency.
 */
@Service
public class StorePayments {

    public static final String ORDERS_CHANGED = "profitability.orders-changed";

    private final JdbcClient jdbc;
    private final CommerceSync sync;
    private final RefundService refunds;
    private final BusinessEvents events;
    private final Parties parties;
    private final LegalEntities entities;
    private final AuditLog audit;
    private final JobQueue jobs;
    private final JsonMapper json;
    private final AppClock clock;

    StorePayments(JdbcClient jdbc, CommerceSync sync, RefundService refunds, BusinessEvents events, Parties parties,
            LegalEntities entities, AuditLog audit, JobQueue jobs, JsonMapper json, AppClock clock) {
        this.clock = clock;
        this.jdbc = jdbc;
        this.sync = sync;
        this.refunds = refunds;
        this.events = events;
        this.parties = parties;
        this.entities = entities;
        this.audit = audit;
        this.jobs = jobs;
        this.json = json;
    }

    private record Order(UUID id, UUID entityId, String orderNumber, String currency, String paymentMethod,
            String status, boolean referenceOnly, JsonNode payments) {
    }

    /** {@code orders/paid}. */
    public void applyPaid(JsonNode body, CommerceSync.Source source) {
        String channel = channelOf(source);
        Order order = lockOrder(sync.entityOfConnector(source.connectorId()), channel,
                JsonFields.requiredText(body, "id"));
        String gateway = JsonFields.requiredText(body, "gateway").toUpperCase(Locale.ROOT);
        Party provider = parties.findByCode(gateway)
                .orElseThrow(() -> new CommerceRejected("gateway_unknown", "No party with code " + gateway));
        String instrument = instrument(JsonFields.text(body, "payment_type"));
        LegalEntity entity = entities.find(order.entityId).orElseThrow();
        List<Map<String, Object>> added = new ArrayList<>();
        for (JsonNode tx : body.path("transactions")) {
            String kind = JsonFields.text(tx, "kind");
            if (kind != null && !Set.of("capture", "sale").contains(kind.toLowerCase(Locale.ROOT))) {
                continue;
            }
            String ref = JsonFields.requiredText(tx, "id");
            if (hasRef(order, ref)) {
                continue;
            }
            Instant at = Optional.ofNullable(JsonFields.instant(tx, "processed_at")).orElse(clock.instant());
            added.add(entry("CAPTURE", provider, instrument, ref, null, minor(tx, order.currency), order.currency, at,
                    at.atZone(entity.zoneId()).toLocalDate(), source));
        }
        if (added.isEmpty()) {
            return;
        }
        append(order, added, provider.id(), instrument);
        for (Map<String, Object> e : added) {
            if (order.referenceOnly) {
                continue;
            }
            String ref = (String) e.get("transactionRef");
            events.submit(new BusinessEventDraft(order.entityId, "PaymentCaptured",
                    "PaymentCaptured:" + gateway + ":" + ref, (LocalDate) e.get("occurredOnDate"), "commerce", "order",
                    order.id, new PaymentCaptured(order.id, order.orderNumber, provider.id(), gateway, ref,
                    instrument, (LocalDate) e.get("occurredOnDate"), (Long) e.get("amountMinor"))));
        }
        audit.recordForEntity(order.entityId, "commerce.payment_captured", "order", order.id.toString(),
                "Payment captured for order " + order.orderNumber, Map.of("count", added.size(), "gateway", gateway));
        ordersChanged(order.entityId, order.id);
    }

    /** {@code refunds/create} (Shopify) and {@code order.refunded} (Salla). */
    public void applyRefund(JsonNode body, CommerceSync.Source source) {
        String channel = channelOf(source);
        UUID entityId = sync.entityOfConnector(source.connectorId());
        Order order = lockOrder(entityId, channel, JsonFields.requiredText(body, "order_id"));
        String externalRefundId = JsonFields.requiredText(body, "id");
        LegalEntity entity = entities.find(order.entityId).orElseThrow();
        Instant at = Optional.ofNullable(JsonFields.instant(body, "created_at")).orElse(clock.instant());
        LocalDate refundedOn = at.atZone(entity.zoneId()).toLocalDate();
        // 1. gateway REFUND entries of a prepaid order
        List<Map<String, Object>> added = new ArrayList<>();
        String gatewayCode = null;
        String gatewayRef = null;
        Party provider = null;
        for (JsonNode tx : body.path("transactions")) {
            String kind = JsonFields.text(tx, "kind");
            if (kind != null && !"refund".equalsIgnoreCase(kind)) {
                continue;
            }
            String gateway = JsonFields.text(tx, "gateway");
            if (gateway == null || !"PREPAID".equals(order.paymentMethod)) {
                continue;
            }
            gatewayCode = gateway.toUpperCase(Locale.ROOT);
            final String code = gatewayCode;
            provider = parties.findByCode(code)
                    .orElseThrow(() -> new CommerceRejected("gateway_unknown", "No party with code " + code));
            gatewayRef = JsonFields.requiredText(tx, "id");
            if (hasRef(order, gatewayRef)) {
                continue;
            }
            Instant txAt = Optional.ofNullable(JsonFields.instant(tx, "processed_at")).orElse(at);
            added.add(entry("REFUND", provider, null, gatewayRef, JsonFields.requiredText(tx, "parent_id"),
                    minor(tx, order.currency), order.currency, txAt, txAt.atZone(entity.zoneId()).toLocalDate(),
                    source));
        }
        if (!added.isEmpty()) {
            append(order, added, provider.id(), null);
        }
        boolean delivered = jdbc.sql("""
                        select count(*) from commerce.shipment
                        where order_id = :o and kind = 'FORWARD' and not reference_only
                          and status in ('DELIVERED', 'PARTIALLY_DELIVERED')
                        """).param("o", order.id).query(Long.class).single() > 0;
        if (!delivered) {
            // 2a. not delivered: the gateway gives the prepayment back (r2c GatewayRefundIssued)
            String reason = switch (order.status) {
                case "CANCELLED" -> "CANCELLED";
                case "RETURNED" -> "RTO";
                default -> "UNDELIVERED";
            };
            for (Map<String, Object> e : added) {
                if (order.referenceOnly) {
                    continue;
                }
                String ref = (String) e.get("transactionRef");
                events.submit(new BusinessEventDraft(order.entityId, "GatewayRefundIssued",
                        "GatewayRefundIssued:" + gatewayCode + ":" + ref, (LocalDate) e.get("occurredOnDate"),
                        "commerce", "order", order.id, new GatewayRefundIssued(order.id, order.orderNumber,
                        provider.id(), gatewayCode, ref, (String) e.get("parentTransactionRef"),
                        (LocalDate) e.get("occurredOnDate"), (Long) e.get("amountMinor"), reason)));
            }
            if (!added.isEmpty()) {
                audit.recordForEntity(order.entityId, "commerce.gateway_refund", "order", order.id.toString(),
                        "Gateway refund for undelivered order " + order.orderNumber, Map.of("reason", reason));
                ordersChanged(order.entityId, order.id);
            }
            return;
        }
        // 2b. delivered: R2a's REQUESTED refund (idempotent on the external refund id)
        boolean exists = jdbc.sql("""
                        select count(*) from commerce.customer_refund
                        where connector_id = :c and external_refund_id = :x
                        """).param("c", source.connectorId()).param("x", externalRefundId)
                .query(Long.class).single() > 0;
        if (exists) {
            return;
        }
        List<RefundLineDto> lines = new ArrayList<>();
        boolean restock = false;
        for (JsonNode item : body.path("refund_line_items")) {
            String lineItem = JsonFields.requiredText(item, "line_item_id");
            UUID orderLineId = jdbc.sql("""
                            select id from commerce.sales_order_line where order_id = :o and external_id = :x
                            """).param("o", order.id).param("x", lineItem).query(UUID.class).optional()
                    .orElseThrow(() -> new CommerceRejected("line_unknown", "Order line " + lineItem + " unknown"));
            Integer qty = JsonFields.intValue(item, "quantity");
            String restockType = JsonFields.text(item, "restock_type");
            boolean back = restockType != null && Set.of("return", "legacy_restock").contains(restockType);
            restock |= back;
            lines.add(new RefundLineDto(orderLineId, null, qty == null ? 0 : qty, 0, 0, null, back));
        }
        long shipping = JsonFields.moneyOrZero(body.path("shipping"), "amount", order.currency);
        if (lines.isEmpty() && shipping == 0) {
            return;
        }
        String method = gatewayRef != null ? "ORIGINAL_PAYMENT" : null;
        RefundUpsertRequest request = new RefundUpsertRequest(order.id, null, "RETURNED_GOODS", method,
                restock ? refundedOn : null, lines, shipping, null, null, null, null, null, gatewayCode, gatewayRef);
        refunds.create(order.entityId, Ids.newId(), request, systemUser(), RefundService.SOURCE_STORE,
                source.connectorId(), externalRefundId);
        ordersChanged(order.entityId, order.id);
    }

    /** Enqueues {@code profitability.orders-changed} for one order (r2c 5.1); deduplicated while pending. */
    public void ordersChanged(UUID entityId, UUID orderId) {
        jobs.enqueueOnce(ORDERS_CHANGED, entityId + ":" + orderId, new OrdersChanged(entityId, List.of(orderId)));
    }

    // ---------------------------------------------------------------------------------------------------------------

    private Order lockOrder(UUID entityId, String channel, String externalId) {
        return jdbc.sql("""
                        select id, entity_id, order_number, currency, payment_method, status, reference_only, payments
                        from commerce.sales_order
                        where entity_id = :e and channel = :c and external_id = :x
                        for update
                        """)
                .param("e", entityId).param("c", channel).param("x", externalId)
                .query((rs, n) -> new Order(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                        rs.getString("order_number"), rs.getString("currency").strip(),
                        rs.getString("payment_method"), rs.getString("status"), rs.getBoolean("reference_only"),
                        json.readTree(rs.getString("payments"))))
                .optional()
                .orElseThrow(() -> new CommerceRetryLater("order " + externalId + " not received yet"));
    }

    private static boolean hasRef(Order order, String ref) {
        for (JsonNode e : order.payments) {
            if (ref.equals(e.path("transactionRef").asString(""))) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Object> entry(String kind, Party provider, String instrument, String ref, String parent,
            long amount, String currency, Instant at, LocalDate on, CommerceSync.Source source) {
        if (amount <= 0) {
            throw new CommerceRejected("invalid_payload", "transaction " + ref + " has no positive amount");
        }
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("kind", kind);
        e.put("providerPartyId", provider.id().toString());
        e.put("providerCode", provider.code());
        e.put("paymentMethod", instrument);
        e.put("transactionRef", ref);
        if (parent != null) {
            e.put("parentTransactionRef", parent);
        }
        e.put("amountMinor", amount);
        e.put("currency", currency);
        e.put("occurredAt", at.toString());
        e.put("occurredOn", on.toString());
        e.put("sourceInboxId", source.inboxId() == null ? null : source.inboxId().toString());
        e.put("occurredOnDate", on);
        return e;
    }

    private void append(Order order, List<Map<String, Object>> added, UUID gatewayPartyId, String instrument) {
        List<Map<String, Object>> stored = added.stream().map(e -> {
            Map<String, Object> copy = new LinkedHashMap<>(e);
            copy.remove("occurredOnDate");
            return copy;
        }).toList();
        jdbc.sql("""
                        update commerce.sales_order
                        set payments = payments || cast(:added as jsonb),
                            gateway_party_id = coalesce(gateway_party_id, :gateway),
                            payment_instrument = case when payment_method = 'PREPAID'
                                then coalesce(payment_instrument, :instrument) else payment_instrument end,
                            version = version + 1
                        where id = :id
                        """)
                .param("added", json.writeValueAsString(stored)).param("gateway", gatewayPartyId)
                .param("instrument", instrument).param("id", order.id)
                .update();
    }

    private static long minor(JsonNode tx, String currency) {
        BigDecimal amount = JsonFields.decimal(tx, "amount");
        if (amount == null) {
            throw new CommerceRejected("invalid_payload", "transaction amount missing");
        }
        return amount.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
    }

    static String instrument(String paymentType) {
        if (paymentType == null) {
            return "CARD";
        }
        String t = paymentType.toUpperCase(Locale.ROOT);
        return switch (t) {
            case "WALLET", "BNPL", "CARD" -> t;
            case "TABBY", "TAMARA", "VALU" -> "BNPL";
            case "APPLE_PAY", "STC_PAY", "VODAFONE_CASH" -> "WALLET";
            default -> "CARD";
        };
    }

    private String channelOf(CommerceSync.Source source) {
        return sync.channelOf(source.connectorId());
    }

    private UUID systemUser() {
        return jdbc.sql("select id from app_user where tenant_id = :t and persona_key = 'system'")
                .param("t", TenantContext.require()).query(UUID.class).optional()
                .orElseThrow(() -> new IllegalStateException("the tenant has no system user"));
    }

}
