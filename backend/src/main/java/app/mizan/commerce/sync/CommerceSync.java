package app.mizan.commerce.sync;

import static app.mizan.commerce.support.JsonFields.intValue;
import static app.mizan.commerce.support.JsonFields.malformed;
import static app.mizan.commerce.support.JsonFields.requiredInstant;
import static app.mizan.commerce.support.JsonFields.requiredText;
import static app.mizan.commerce.support.JsonFields.trimmed;

import app.mizan.commerce.Awb;
import app.mizan.commerce.CommerceEvent;
import app.mizan.commerce.CommerceEvents;
import app.mizan.commerce.OrderStatus;
import app.mizan.commerce.PaymentMethod;
import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.ShipmentStatus;
import app.mizan.commerce.catalog.JdbcProductCatalog;
import app.mizan.commerce.pii.CustomerPii;
import app.mizan.commerce.pii.PiiCipher;
import app.mizan.commerce.support.CommerceRejected;
import app.mizan.commerce.support.CommerceRetryLater;
import app.mizan.commerce.support.TaxCodes;
import app.mizan.commerce.sync.CommerceStore.OrderLineRef;
import app.mizan.commerce.sync.CommerceStore.OrderRow;
import app.mizan.commerce.sync.CommerceStore.ShipmentLocation;
import app.mizan.commerce.sync.CommerceStore.SiblingShipment;
import app.mizan.commerce.sync.History.QtyLine;
import app.mizan.commerce.sync.History.StatusEntry;
import app.mizan.commerce.sync.ShipmentMachine.Outcome;
import app.mizan.commerce.sync.ShipmentMachine.Result;
import app.mizan.commerce.sync.ShipmentRow.LineRow;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.commerce.OrdersChanged;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.party.PartyKind;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.webhooks.ConnectorKind;
import app.mizan.platform.webhooks.ConnectorView;
import app.mizan.platform.webhooks.Connectors;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The commerce sync (docs/spec/commerce.md 6-9): applies store and courier events to orders and shipments, freezes the
 * final amounts and submits the business events, and imports the cut-over backfill. Every method joins the caller's
 * transaction (the webhook job's, the backfill's, the sweep's) and expects the tenant and the entities bound.
 *
 * <p>Locks: always the order row first, then the shipment row, so the events of one order serialise and two
 * processors never deadlock (8.1).
 */
@Service
public class CommerceSync {

    public static final String CHANNEL = "SHOPIFY";
    public static final String SALLA = "SALLA";

    private final CommerceStore store;
    private final JdbcClient jdbc;
    private final JdbcProductCatalog catalog;
    private final TaxCodes taxCodes;
    private final PiiCipher pii;
    private final AuditLog audit;
    private final BusinessEvents businessEvents;
    private final LegalEntities entities;
    private final Connectors connectors;
    private final Parties parties;
    private final JsonMapper json;
    private final JobQueue jobs;

    CommerceSync(CommerceStore store, JdbcClient jdbc, JdbcProductCatalog catalog, TaxCodes taxCodes, PiiCipher pii,
            AuditLog audit, BusinessEvents businessEvents, LegalEntities entities, Connectors connectors,
            Parties parties, JsonMapper json, JobQueue jobs) {
        this.jobs = jobs;
        this.store = store;
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.taxCodes = taxCodes;
        this.pii = pii;
        this.audit = audit;
        this.businessEvents = businessEvents;
        this.entities = entities;
        this.connectors = connectors;
        this.parties = parties;
        this.json = json;
    }

    /** Provenance of the event being applied (audit data). */
    public record Source(UUID connectorId, UUID inboxId, String providerEventId, String topic) {

        static Source backfill() {
            return new Source(null, null, null, "backfill");
        }
    }

    // =================================================================================================================
    // Store: orders

    /** {@code orders/create}, {@code orders/updated}, {@code orders/cancelled} (8.2). */
    public void applyOrder(JsonNode body, Source source) {
        UUID entityId = entityOfConnector(source.connectorId());
        LegalEntity entity = entity(entityId);
        ShopifyOrder parsed = parse(body, entity);
        boolean cancelTopic = "orders/cancelled".equals(source.topic());
        Optional<OrderRow> existing = store.lockOrder(entityId, channelOf(source.connectorId()), parsed.externalId());
        OrderRow order;
        if (existing.isEmpty()) {
            boolean referenceOnly = entity.cutOverDate() != null && parsed.orderedOn().isBefore(entity.cutOverDate());
            insertOrder(entityId, parsed, "WEBHOOK", source.connectorId(), source.inboxId(), referenceOnly);
            order = store.lockOrder(entityId, channelOf(source.connectorId()), parsed.externalId()).orElseThrow();
            Map<String, Object> data = data(source);
            data.put("orderNumber", parsed.orderNumber());
            data.put("referenceOnly", order.referenceOnly());
            data.put("totalMinor", parsed.totalMinor());
            audit.recordForEntity(entityId, "commerce.order_received", "order", order.id().toString(),
                    "Order " + parsed.orderNumber() + " received", data);
            if (!cancelTopic) {
                recomputeOrderStatus(order);
                return;
            }
        } else {
            order = existing.get();
        }
        boolean newer = parsed.updatedAt().isAfter(order.sourceUpdatedAt());
        boolean cancelNow = cancelTopic && order.status() != OrderStatus.CANCELLED
                && !parsed.updatedAt().isBefore(order.sourceUpdatedAt());
        if (!newer && !cancelNow) {
            return; // stale: the source-ordering guard
        }
        if (cancelTopic) {
            cancel(order, parsed, source);
            return;
        }
        List<SiblingShipment> shipments = store.shipmentsOfOrder(order.id());
        Map<String, Object> data = data(source);
        data.put("updatedAt", parsed.updatedAt().toString());
        if (shipments.isEmpty()) {
            replaceOrder(order, parsed, source);
            audit.recordForEntity(entityId, "commerce.order_updated", "order", order.id().toString(),
                    "Order " + order.orderNumber() + " updated by the store", data);
        } else {
            jdbc.sql("""
                            update commerce.sales_order
                            set tags = string_to_array(:tags, chr(31)), note = :note, source_updated_at = :updatedAt,
                                last_inbox_id = :inbox, version = version + 1, updated_at = :now
                            where id = :id
                            """)
                    .param("tags", String.join("\u001f", parsed.tags()))
                    .param("note", parsed.note())
                    .param("updatedAt", Timestamp.from(parsed.updatedAt()))
                    .param("inbox", source.inboxId())
                    .param("now", store.now())
                    .param("id", order.id())
                    .update();
            audit.recordForEntity(entityId, "commerce.order_edit_ignored", "order", order.id().toString(),
                    "Store edit of " + order.orderNumber() + " after fulfillment ignored", data);
        }
    }

    private void cancel(OrderRow order, ShopifyOrder parsed, Source source) {
        Instant cancelledAt = parsed.cancelledAt() != null ? parsed.cancelledAt() : parsed.updatedAt();
        jdbc.sql("""
                        update commerce.sales_order
                        set status = 'CANCELLED', cancelled_at = :cancelledAt, cancel_reason = :reason,
                            source_updated_at = :updatedAt, last_inbox_id = :inbox, version = version + 1,
                            updated_at = :now
                        where id = :id
                        """)
                .param("cancelledAt", Timestamp.from(cancelledAt))
                .param("reason", parsed.cancelReason())
                .param("updatedAt", Timestamp.from(parsed.updatedAt()))
                .param("inbox", source.inboxId())
                .param("now", store.now())
                .param("id", order.id())
                .update();
        List<String> cancelled = new ArrayList<>();
        List<String> continuing = new ArrayList<>();
        for (SiblingShipment s : store.shipmentsOfOrder(order.id())) {
            ShipmentRow row = store.lockShipment(s.id()).orElseThrow();
            if (row.status == ShipmentStatus.CREATED) {
                row.status = ShipmentStatus.CANCELLED;
                row.lastInboxId = source.inboxId();
                store.saveShipment(row);
                cancelled.add(row.awbNormalized);
                audit.recordForEntity(order.entityId(), "commerce.shipment_status_changed", "shipment",
                        row.id.toString(), "Shipment " + row.awbNormalized + " cancelled with its order",
                        Map.of("from", "CREATED", "to", "CANCELLED"));
            } else if (row.status != ShipmentStatus.CANCELLED) {
                continuing.add(row.awbNormalized);
            }
        }
        Map<String, Object> data = data(source);
        data.put("reason", parsed.cancelReason());
        data.put("awbs", cancelled);
        audit.recordForEntity(order.entityId(), "commerce.order_cancelled", "order", order.id().toString(),
                "Order " + order.orderNumber() + " cancelled", data);
        if (!continuing.isEmpty()) {
            Map<String, Object> after = data(source);
            after.put("reason", parsed.cancelReason());
            after.put("awbs", continuing);
            audit.recordForEntity(order.entityId(), "commerce.order_cancelled_after_pickup", "order",
                    order.id().toString(), "Order " + order.orderNumber() + " cancelled after pickup", after);
        }
        if (order.status() != OrderStatus.CANCELLED) {
            audit.recordForEntity(order.entityId(), "commerce.order_status_changed", "order", order.id().toString(),
                    "Order " + order.orderNumber() + " is CANCELLED",
                    Map.of("from", order.status().name(), "to", "CANCELLED"));
        }
    }

    // =================================================================================================================
    // Store: fulfillments

    /** {@code fulfillments/create} (8.2). */
    public void applyFulfillment(JsonNode body, Source source) {
        String orderExternalId = requiredText(body, "order_id");
        String awb = requiredText(body, "tracking_number");
        String awbNormalized = Awb.normalize(awb);
        if (awbNormalized == null) {
            throw malformed("tracking_number", "has no letters or digits");
        }
        UUID entityId = entityOfOrder(orderExternalId, source.connectorId());
        OrderRow order = store.lockOrder(entityId, channelOf(source.connectorId()), orderExternalId)
                .orElseThrow(() -> new CommerceRetryLater("order " + orderExternalId + " not received yet"));
        String name = trimmed(body, "name");
        String trackingCompany = trimmed(body, "tracking_company");
        List<JsonNode> items = new ArrayList<>();
        JsonNode lineItems = body.get("line_items");
        if (lineItems != null && lineItems.isArray()) {
            lineItems.forEach(items::add);
        }
        Optional<UUID> existingId = store.shipmentIdByAwb(entityId, awbNormalized);
        boolean created = false;
        if (existingId.isEmpty()) {
            ShipmentRow fresh = new ShipmentRow();
            fresh.id = Ids.newId();
            fresh.entityId = entityId;
            fresh.orderId = order.id();
            fresh.connectorId = source.connectorId();
            fresh.awb = awb;
            fresh.awbNormalized = awbNormalized;
            fresh.kind = name != null && name.endsWith(".1") ? ShipmentKind.FORWARD
                    : items.isEmpty() ? ShipmentKind.RETURN_PICKUP : ShipmentKind.EXCHANGE;
            fresh.status = ShipmentStatus.CREATED;
            if (fresh.kind != ShipmentKind.FORWARD) {
                fresh.relatedShipmentId = store.latestForward(order.id()).orElse(null);
            }
            fresh.providerPartyId = providerOf(trackingCompany, source.connectorId()).orElse(null);
            fresh.currency = order.currency();
            if (fresh.kind == ShipmentKind.FORWARD) {
                fresh.initialCodMinor = order.paymentMethod() == PaymentMethod.COD
                        ? order.totalMinor() - deposits(store.shipmentsOfOrder(order.id())) : 0L;
            }
            fresh.referenceOnly = order.referenceOnly();
            fresh.lastInboxId = source.inboxId();
            if (!store.insertShipment(fresh)) {
                throw new CommerceRetryLater("shipment " + awbNormalized + " was created concurrently");
            }
            existingId = Optional.of(fresh.id);
            created = true;
        }
        ShipmentRow row = store.lockShipment(existingId.get()).orElseThrow();
        if (!row.orderId.equals(order.id())) {
            throw new CommerceRejected("awb_belongs_to_another_order",
                    "AWB " + awbNormalized + " belongs to another order than " + order.orderNumber());
        }
        if (row.out().isEmpty() && !items.isEmpty()) {
            List<OrderLineRef> orderLines = store.orderLines(order.id());
            for (JsonNode item : items) {
                String itemId = trimmed(item, "id");
                String sku = Optional.ofNullable(trimmed(item, "sku")).map(s -> s.toUpperCase(Locale.ROOT))
                        .orElse(null);
                Integer qty = intValue(item, "quantity");
                if (qty == null || qty < 1) {
                    throw malformed("quantity", "must be positive");
                }
                OrderLineRef ol = orderLines.stream().filter(l -> itemId != null && itemId.equals(l.externalId()))
                        .findFirst()
                        .orElseGet(() -> row.kind == ShipmentKind.FORWARD ? orderLines.stream()
                                .filter(l -> l.sku().equalsIgnoreCase(sku)).findFirst().orElse(null) : null);
                addOutLine(row, ol, sku != null ? sku : ol != null ? ol.sku() : "UNKNOWN", qty);
            }
        }
        if (row.connectorId == null) {
            row.connectorId = source.connectorId();
        }
        if (row.providerPartyId == null) {
            row.providerPartyId = providerOf(trackingCompany, source.connectorId()).orElse(null);
        }
        row.lastInboxId = source.inboxId();
        store.saveShipment(row);
        if (created) {
            Map<String, Object> data = data(source);
            data.put("awb", awbNormalized);
            data.put("kind", row.kind.name());
            audit.recordForEntity(entityId, "commerce.shipment_created", "shipment", row.id.toString(),
                    "Shipment " + awbNormalized + " created", data);
        }
        recomputeOrderStatus(store.lockOrder(order.id()).orElseThrow());
    }

    // =================================================================================================================
    // Courier feed

    /** {@code shipments/status} (8.3). */
    public void applyCourierStatus(JsonNode body, Source source) {
        CourierEvent.Status ev = CourierEvent.status(body);
        if (ev.orderExternalId() == null) {
            throw malformed("order.id", "is required");
        }
        UUID entityId = entityOfOrder(ev.orderExternalId(), source.connectorId());
        OrderRow order = store.lockOrder(entityId, channelOf(source.connectorId()), ev.orderExternalId())
                .orElseThrow(() -> new CommerceRetryLater("order " + ev.orderExternalId() + " not received yet"));
        LegalEntity entity = entity(entityId);
        Optional<UUID> existingId = store.shipmentIdByAwb(entityId, ev.awbNormalized());
        boolean created = false;
        if (existingId.isEmpty()) {
            ShipmentRow fresh = new ShipmentRow();
            fresh.id = Ids.newId();
            fresh.entityId = entityId;
            fresh.orderId = order.id();
            fresh.connectorId = source.connectorId();
            fresh.awb = ev.awb();
            fresh.awbNormalized = ev.awbNormalized();
            fresh.kind = ev.kind();
            fresh.status = ShipmentStatus.CREATED;
            fresh.currency = ev.currency() != null ? ev.currency() : order.currency();
            fresh.initialCodMinor = ev.codAmountMinor();
            fresh.referenceOnly = order.referenceOnly();
            fresh.lastInboxId = source.inboxId();
            if (!store.insertShipment(fresh)) {
                throw new CommerceRetryLater("shipment " + ev.awbNormalized() + " was created concurrently");
            }
            existingId = Optional.of(fresh.id);
            created = true;
        }
        ShipmentRow row = store.lockShipment(existingId.get()).orElseThrow();
        if (!row.orderId.equals(order.id())) {
            throw new CommerceRejected("awb_belongs_to_another_order",
                    "AWB " + ev.awbNormalized() + " belongs to another order than " + order.orderNumber());
        }
        if (created) {
            Map<String, Object> data = data(source);
            data.put("awb", row.awbNormalized);
            data.put("kind", row.kind.name());
            audit.recordForEntity(entityId, "commerce.shipment_created", "shipment", row.id.toString(),
                    "Shipment " + row.awbNormalized + " created from the courier feed", data);
        }
        if (row.statusHistory.stream().anyMatch(e -> e.seq() == ev.sequence())) {
            return; // replay of a status event already recorded
        }
        enrichFromCourier(row, order, ev, source, entityId);
        StatusEntry entry = new StatusEntry(ev.sequence(), ev.status(), ev.occurredAt(), ev.codAmountMinor(),
                source.providerEventId(), false, null, ev.collectedCodMinor(), ev.refusalFeeMinor(),
                ev.returnReason(), ev.lines(), ev.returnedLines());
        Outcome outcome = ShipmentMachine.apply(row, entry, entity.zoneId());
        if (outcome.result() == Result.APPLIED) {
            if (ev.governorate() != null) {
                row.governorate = ev.governorate();
            }
            if (ev.city() != null) {
                row.city = ev.city();
            }
            if (ev.zone() != null) {
                row.zone = ev.zone();
            }
            if (ev.declaredWeightGrams() != null) {
                row.declaredWeightGrams = ev.declaredWeightGrams();
            }
        }
        if (source.connectorId() != null) {
            row.connectorId = source.connectorId();
        }
        row.lastInboxId = source.inboxId();
        row.codHistory = new ArrayList<>(History.rebuild(row.initialCodMinor, row.codHistory, row.statusHistory));
        auditOutcome(row, outcome, entry, source);
        if (row.status.isFinal() && !row.frozen()) {
            settle(row, order, entity, false);
        }
        store.saveShipment(row);
        recomputeOrderStatus(store.lockOrder(order.id()).orElseThrow());
    }

    /** {@code shipments/cod_changed} (8.3). */
    public void applyCodChanged(JsonNode body, Source source) {
        CourierEvent.CodChanged ev = CourierEvent.codChanged(body);
        List<ShipmentLocation> found = store.locate(ev.awbNormalized());
        if (found.isEmpty()) {
            throw new CommerceRetryLater("shipment " + ev.awbNormalized() + " not received yet");
        }
        Optional<UUID> preferred = connectorEntity(source.connectorId());
        ShipmentLocation location = found.stream()
                .filter(l -> preferred.isPresent() && l.entityId().equals(preferred.get()))
                .findFirst().orElse(found.getFirst());
        OrderRow order = store.lockOrder(location.orderId()).orElseThrow();
        ShipmentRow row = store.lockShipment(location.shipmentId()).orElseThrow();
        if (row.codHistory.stream().anyMatch(c -> c.seq() == ev.sequence() && !c.derived())) {
            return; // replay
        }
        LegalEntity entity = entity(row.entityId);
        row.codHistory.add(new History.CodEntry(ev.sequence(), ev.source(), ev.oldMinor(), ev.newMinor(),
                ev.occurredAt(), ev.reason(), source.providerEventId()));
        if (row.initialCodMinor == null) {
            row.initialCodMinor = ev.oldMinor();
        }
        row.codHistory = new ArrayList<>(History.rebuild(row.initialCodMinor, row.codHistory, row.statusHistory));
        row.lastInboxId = source.inboxId();
        Map<String, Object> data = data(source);
        data.put("seq", ev.sequence());
        data.put("old", ev.oldMinor());
        data.put("new", ev.newMinor());
        data.put("beforeOutForDelivery", History.beforeOutForDelivery(ev.sequence(), row.ofdSequence,
                row.finalSequence));
        audit.recordForEntity(row.entityId, "commerce.shipment_cod_changed", "shipment", row.id.toString(),
                "COD of " + row.awbNormalized + " changed", data);
        if (row.status.isFinal() && !row.frozen()) {
            settle(row, order, entity, false);
        }
        store.saveShipment(row);
    }

    private void enrichFromCourier(ShipmentRow row, OrderRow order, CourierEvent.Status ev, Source source,
            UUID entityId) {
        if (ev.kind() != row.kind && row.finalSequence == null) {
            Map<String, Object> data = data(source);
            data.put("seq", ev.sequence());
            data.put("from", row.kind.name());
            data.put("to", ev.kind().name());
            audit.recordForEntity(entityId, "commerce.shipment_kind_corrected", "shipment", row.id.toString(),
                    "Kind of " + row.awbNormalized + " corrected by the courier feed", data);
            row.kind = ev.kind();
        }
        UUID provider = party(ev.providerCode());
        UUID carrier = party(ev.carrierCode());
        if (row.providerPartyId != null && !row.providerPartyId.equals(provider)
                || row.carrierPartyId != null && !row.carrierPartyId.equals(carrier)) {
            Map<String, Object> data = data(source);
            data.put("provider", ev.providerCode());
            data.put("carrier", ev.carrierCode());
            audit.recordForEntity(entityId, "commerce.shipment_party_changed", "shipment", row.id.toString(),
                    "Parties of " + row.awbNormalized + " set by the courier feed", data);
        }
        row.providerPartyId = provider;
        row.carrierPartyId = carrier;
        if (row.initialCodMinor == null) {
            if (ev.codAmountMinor() == null) {
                throw malformed("codAmountMinor", "is required");
            }
            row.initialCodMinor = ev.codAmountMinor();
        }
        List<OrderLineRef> orderLines = null;
        if (row.out().isEmpty() && !ev.lines().isEmpty()) {
            orderLines = store.orderLines(order.id());
            List<OrderLineRef> pool = new ArrayList<>(orderLines);
            for (QtyLine q : ev.lines()) {
                OrderLineRef ol = null;
                if (row.kind == ShipmentKind.FORWARD) {
                    ol = pool.stream().filter(l -> l.sku().equalsIgnoreCase(q.sku())).findFirst().orElse(null);
                    if (ol != null) {
                        pool.remove(ol);
                    }
                }
                addOutLine(row, ol, q.sku(), q.quantity());
            }
        }
        if (row.back().isEmpty() && !ev.returnedLines().isEmpty()) {
            if (orderLines == null) {
                orderLines = store.orderLines(order.id());
            }
            for (QtyLine q : ev.returnedLines()) {
                OrderLineRef ol = orderLines.stream().filter(l -> l.sku().equalsIgnoreCase(q.sku())).findFirst()
                        .orElse(null);
                UUID productId = ol != null && ol.productId() != null ? ol.productId()
                        : catalog.resolveOrCreate(q.sku(), q.sku(), null, null);
                row.lines.add(LineRow.of(Ids.newId(), row.nextLineNo(), "BACK", ol == null ? null : ol.id(),
                        productId, q.sku(), q.quantity(),
                        ol == null ? 0 : Pricing.proRata(ol.grossMinor(), q.quantity(), ol.qty()),
                        ol == null ? null : ol.taxCode(), ol == null ? null : ol.vatRateBp()));
            }
        }
        if (ev.relatedAwb() != null) {
            if (row.relatedAwb == null) {
                row.relatedAwb = ev.relatedAwb();
            }
            if (row.relatedShipmentId == null) {
                store.shipmentIdByAwb(entityId, Awb.normalize(ev.relatedAwb()))
                        .filter(id -> !id.equals(row.id))
                        .ifPresent(id -> row.relatedShipmentId = id);
            }
        }
    }

    private void addOutLine(ShipmentRow row, OrderLineRef ol, String sku, int qty) {
        UUID productId = ol != null && ol.productId() != null ? ol.productId()
                : catalog.resolveOrCreate(sku, sku, null, null);
        long gross = ol == null ? 0 : Pricing.proRata(ol.grossMinor(), qty, ol.qty());
        row.lines.add(LineRow.of(Ids.newId(), row.nextLineNo(), "OUT", ol == null ? null : ol.id(), productId,
                sku.toUpperCase(Locale.ROOT), qty, gross, ol == null ? null : ol.taxCode(),
                ol == null ? null : ol.vatRateBp()));
    }

    private void auditOutcome(ShipmentRow row, Outcome outcome, StatusEntry entry, Source source) {
        Map<String, Object> data = data(source);
        data.put("seq", entry.seq());
        switch (outcome.result()) {
            case APPLIED -> {
                if (outcome.normalisedFrom() != null) {
                    Map<String, Object> normalised = data(source);
                    normalised.put("seq", entry.seq());
                    normalised.put("courierStatus", outcome.normalisedFrom());
                    normalised.put("status", outcome.to().name());
                    audit.recordForEntity(row.entityId, "commerce.shipment_status_normalised", "shipment",
                            row.id.toString(), "Status of " + row.awbNormalized + " set by the delivered quantities",
                            normalised);
                }
                if (outcome.from() != outcome.to()) {
                    data.put("from", outcome.from().name());
                    data.put("to", outcome.to().name());
                    audit.recordForEntity(row.entityId, "commerce.shipment_status_changed", "shipment",
                            row.id.toString(), "Shipment " + row.awbNormalized + " is " + outcome.to(), data);
                }
            }
            case REJECTED -> {
                data.put("status", entry.status());
                data.put("reason", outcome.reason());
                audit.recordForEntity(row.entityId, "commerce.shipment_event_rejected", "shipment", row.id.toString(),
                        "Courier event " + entry.seq() + " of " + row.awbNormalized + " not applied", data);
            }
            default -> {
            }
        }
    }

    // =================================================================================================================
    // Final amounts and the business event

    /** What {@link #settle} did. */
    public enum Settled {
        WAITING, BLOCKED, FROZEN
    }

    /**
     * Freezes the final amounts of a final shipment and submits its business event (6.1 step 3, 7, 8.4). Waits while a
     * courier sequence is missing unless {@code allowGap}. The caller saves the row.
     */
    Settled settle(ShipmentRow row, OrderRow order, LegalEntity entity, boolean allowGap) {
        List<Integer> missing = History.missingSequences(row.finalSequence, row.statusHistory, row.codHistory);
        if (!missing.isEmpty() && !allowGap) {
            return Settled.WAITING;
        }
        List<SiblingShipment> siblings = store.shipmentsOfOrder(order.id());
        boolean firstForward = siblings.stream().noneMatch(s -> !s.id().equals(row.id)
                && s.kind() == ShipmentKind.FORWARD && s.codDueMinor() != null
                && (s.status() == ShipmentStatus.DELIVERED || s.status() == ShipmentStatus.PARTIALLY_DELIVERED));
        List<LineRow> relatedOut = List.of();
        if (row.kind == ShipmentKind.EXCHANGE || row.kind == ShipmentKind.RETURN_PICKUP) {
            UUID related = row.relatedShipmentId != null ? row.relatedShipmentId
                    : store.latestForward(order.id()).orElse(null);
            if (related != null && !related.equals(row.id)) {
                relatedOut = store.lines(related).stream().filter(l -> l.direction.equals("OUT")).toList();
            }
        }
        LocalDate on = row.finalOn();
        String pack = entity.countryPack();
        Pricing.Context ctx = new Pricing.Context(store.orderFacts(order), firstForward, deposits(siblings),
                relatedOut, (product, date) -> catalog.unitCost(row.entityId, product, date), catalog::listPrice,
                taxCodes.standardRateBp(pack), taxCodes.standardCode(pack, on));
        List<LineSnapshot> snapshot = row.lines.stream().map(LineSnapshot::of).toList();
        Pricing.Result result = Pricing.price(row, ctx);
        if (result instanceof Pricing.Blocked blocked) {
            snapshot.forEach(LineSnapshot::restore);
            if ("invalid_payload".equals(blocked.reason())) {
                throw new CommerceRejected("posting_blocked", blocked.detail());
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("reason", blocked.reason());
            data.put("detail", blocked.detail());
            audit.recordForEntity(row.entityId, "commerce.posting_blocked", "shipment", row.id.toString(),
                    "Posting of " + row.awbNormalized + " blocked: " + blocked.reason(), data);
            return Settled.BLOCKED;
        }
        Pricing.Frozen frozen = (Pricing.Frozen) result;
        row.codDueMinor = frozen.codDueMinor();
        for (String sku : frozen.costMissing()) {
            audit.recordForEntity(row.entityId, "commerce.cost_missing", "shipment", row.id.toString(),
                    "No unit cost for " + sku + " on " + on, Map.of("sku", sku, "on", String.valueOf(on)));
        }
        if (!missing.isEmpty()) {
            audit.recordForEntity(row.entityId, "commerce.posted_with_gap", "shipment", row.id.toString(),
                    "Shipment " + row.awbNormalized + " priced with missing courier events",
                    Map.of("missing", missing));
        }
        CommerceEvent event = frozen.event();
        if (event != null) {
            businessEvents.submit(new BusinessEventDraft(row.entityId, event.eventType(), event.eventKey(),
                    event.documentDate(), CommerceEvents.SOURCE_MODULE, CommerceEvents.SOURCE_TYPE_SHIPMENT,
                    event.shipmentId(), json.valueToTree(event)));
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("eventType", event.eventType());
            data.put("eventKey", event.eventKey());
            data.put("amount", frozen.codDueMinor());
            audit.recordForEntity(row.entityId, "commerce.business_event_submitted", "shipment", row.id.toString(),
                    event.eventType() + " submitted for " + row.awbNormalized, data);
            ordersChanged(row.entityId, order.id());
        }
        return Settled.FROZEN;
    }

    /** The expected COD of the order's delivered cash collections (7.6). */
    private static long deposits(List<SiblingShipment> siblings) {
        return siblings.stream()
                .filter(s -> s.kind() == ShipmentKind.CASH_COLLECTION && s.status() == ShipmentStatus.DELIVERED)
                .mapToLong(s -> s.expectedCodMinor() == null ? 0 : s.expectedCodMinor())
                .sum();
    }

    /**
     * Re-prices one final, unfrozen shipment (the sweep, 8.4): with the sequence complete, or with a gap when
     * {@code allowGap}. Returns {@link Settled#FROZEN} also when there was nothing left to do.
     */
    public Settled resettle(UUID shipmentId, UUID orderId, boolean allowGap) {
        OrderRow order = store.lockOrder(orderId).orElseThrow();
        ShipmentRow row = store.lockShipment(shipmentId).orElseThrow();
        if (!row.status.isFinal() || row.frozen()) {
            return Settled.FROZEN;
        }
        Settled settled = settle(row, order, entity(row.entityId), allowGap);
        if (settled == Settled.FROZEN) {
            store.saveShipment(row);
        }
        return settled;
    }

    /** {@code last_event_on} of a shipment (the sweep's grace period). */
    public Optional<LocalDate> lastEventOn(UUID shipmentId) {
        return jdbc.sql("select last_event_on from commerce.shipment where id = :id")
                .param("id", shipmentId).query(LocalDate.class).optional();
    }

    /** Enqueues {@code profitability.orders-changed} (r2c 5.1), deduplicated per order while pending. */
    void ordersChanged(UUID entityId, UUID orderId) {
        jobs.enqueueOnce(StorePayments.ORDERS_CHANGED, entityId + ":" + orderId,
                new OrdersChanged(entityId, List.of(orderId)));
    }

    // =================================================================================================================
    // Order status

    /** Recomputes the order status projection (6.2) under the order row lock; audits a change. */
    void recomputeOrderStatus(OrderRow order) {
        if (order.status() == OrderStatus.CANCELLED) {
            return;
        }
        List<ShipmentStatus> forward = store.shipmentsOfOrder(order.id()).stream()
                .filter(s -> s.kind() == ShipmentKind.FORWARD && s.status() != ShipmentStatus.CANCELLED)
                .map(SiblingShipment::status).toList();
        OrderStatus status = orderStatus(forward);
        if (status != order.status()) {
            store.setOrderStatus(order.id(), status);
            audit.recordForEntity(order.entityId(), "commerce.order_status_changed", "order", order.id().toString(),
                    "Order " + order.orderNumber() + " is " + status,
                    Map.of("from", order.status().name(), "to", status.name()));
            ordersChanged(order.entityId(), order.id());
        }
    }

    /** The order status of its non-cancelled FORWARD shipments' statuses (6.2 rules 2-3). */
    public static OrderStatus orderStatus(List<ShipmentStatus> forward) {
        if (forward.isEmpty()) {
            return OrderStatus.OPEN;
        }
        if (forward.stream().anyMatch(s -> !s.isTerminal())) {
            return OrderStatus.SHIPPED;
        }
        if (forward.stream().allMatch(s -> s == ShipmentStatus.DELIVERED)) {
            return OrderStatus.DELIVERED;
        }
        if (forward.stream().allMatch(s -> s == ShipmentStatus.RETURNED)) {
            return OrderStatus.RETURNED;
        }
        if (forward.stream().allMatch(s -> s == ShipmentStatus.LOST)) {
            return OrderStatus.LOST;
        }
        if (forward.stream().anyMatch(s -> s == ShipmentStatus.DELIVERED || s == ShipmentStatus.PARTIALLY_DELIVERED)) {
            return OrderStatus.PARTIALLY_DELIVERED;
        }
        return OrderStatus.RETURNED;
    }

    // =================================================================================================================
    // Backfill (9)

    /** Outcome of importing one backfill record. */
    public enum Imported {
        ORDER_ONLY, WITH_SHIPMENT, ALREADY_PRESENT
    }

    /**
     * Imports one reference-only order and its final parcel (9). Throws {@link CommerceRejected} for a record that
     * cannot be imported; it validates before writing, so nothing of a rejected record is written.
     */
    public Imported importReference(UUID entityId, JsonNode orderBody, JsonNode shipmentBody) {
        LegalEntity entity = entity(entityId);
        ShopifyOrder parsed = parse(orderBody, entity);
        if (entity.cutOverDate() == null) {
            throw new CommerceRejected("no_cut_over_date", "the entity has no cut-over date");
        }
        if (!parsed.orderedOn().isBefore(entity.cutOverDate())) {
            throw new CommerceRejected("on_or_after_cut_over", "ordered on or after cut-over");
        }
        CourierEvent.Status ev = shipmentBody == null || shipmentBody.isNull() ? null
                : CourierEvent.status(shipmentBody);
        if (ev != null) {
            party(ev.providerCode());
            party(ev.carrierCode());
            if (ev.codAmountMinor() == null) {
                throw malformed("codAmountMinor", "is required");
            }
        }
        if (!insertOrder(entityId, parsed, "BACKFILL", null, null, true)) {
            return Imported.ALREADY_PRESENT;
        }
        OrderRow order = store.lockOrder(entityId, CHANNEL, parsed.externalId()).orElseThrow();
        if (ev == null || store.shipmentIdByAwb(entityId, ev.awbNormalized()).isPresent()) {
            recomputeOrderStatus(order);
            return Imported.ORDER_ONLY;
        }
        ShipmentRow fresh = new ShipmentRow();
        fresh.id = Ids.newId();
        fresh.entityId = entityId;
        fresh.orderId = order.id();
        fresh.awb = ev.awb();
        fresh.awbNormalized = ev.awbNormalized();
        fresh.kind = ev.kind();
        fresh.status = ShipmentStatus.CREATED;
        fresh.currency = ev.currency() != null ? ev.currency() : order.currency();
        fresh.initialCodMinor = ev.codAmountMinor();
        fresh.referenceOnly = true;
        store.insertShipment(fresh);
        ShipmentRow row = store.lockShipment(fresh.id).orElseThrow();
        enrichFromCourier(row, order, ev, Source.backfill(), entityId);
        List<StatusEntry> timeline = new ArrayList<>();
        JsonNode steps = shipmentBody.get("timeline");
        if (steps != null && steps.isArray()) {
            for (JsonNode step : steps) {
                int seq = step.path("sequence").asInt();
                if (seq == ev.sequence()) {
                    continue;
                }
                String status = step.path("status").asString().toUpperCase(Locale.ROOT).replace(' ', '_');
                timeline.add(new StatusEntry(seq, status, requiredInstant(step, "occurredAt"), null, null, false, null,
                        null, null, null, null, null));
            }
        }
        timeline.add(new StatusEntry(ev.sequence(), ev.status(), ev.occurredAt(), ev.codAmountMinor(), null, false,
                null, ev.collectedCodMinor(), ev.refusalFeeMinor(), ev.returnReason(), ev.lines(),
                ev.returnedLines()));
        timeline.sort(Comparator.comparingInt(StatusEntry::seq));
        for (StatusEntry step : timeline) {
            ShipmentMachine.apply(row, step, entity.zoneId());
        }
        row.governorate = ev.governorate();
        row.city = ev.city();
        row.zone = ev.zone();
        row.declaredWeightGrams = ev.declaredWeightGrams();
        row.codHistory = new ArrayList<>(History.rebuild(row.initialCodMinor, row.codHistory, row.statusHistory));
        if (row.status.isFinal()) {
            settle(row, order, entity, true);
        }
        store.saveShipment(row);
        recomputeOrderStatus(store.lockOrder(order.id()).orElseThrow());
        return Imported.WITH_SHIPMENT;
    }

    // =================================================================================================================
    // Shared helpers

    private ShopifyOrder parse(JsonNode body, LegalEntity entity) {
        return ShopifyOrder.parse(body, entity.zoneId(),
                (rate, on) -> taxCodes.requireCode(entity.countryPack(), rate, on));
    }

    /** Inserts an order and its lines ({@code on conflict do nothing}); false when it exists already. */
    private boolean insertOrder(UUID entityId, ShopifyOrder o, String sourceKind, UUID connectorId, UUID inboxId,
            boolean referenceOnly) {
        UUID id = Ids.newId();
        CustomerPii customer = o.customer();
        byte[] nameEnc = pii.encrypt(PiiCipher.NAME_FIELD, customer.name());
        byte[] phoneEnc = pii.encrypt(PiiCipher.PHONE_FIELD, customer.phone());
        Timestamp now = store.now();
        int inserted = jdbc.sql("""
                        insert into commerce.sales_order (id, tenant_id, entity_id, connector_id, source, channel,
                            external_id, order_number, ordered_at, ordered_on, payment_method, status, reference_only,
                            currency, subtotal_minor, discount_minor, shipping_gross_minor, shipping_vat_minor,
                            shipping_tax_code, tax_minor, total_minor, customer_external_id, customer_label,
                            customer_name_enc, customer_phone_enc, pii_key_id, customer_name_bidx, customer_phone_bidx,
                            ship_governorate, ship_city, tags, note, source_updated_at, last_inbox_id, version,
                            created_at, updated_at)
                        values (:id, :tenantId, :entityId, :connectorId, :source, :channel, :externalId, :orderNumber,
                                :orderedAt, :orderedOn, :paymentMethod, 'OPEN', :referenceOnly, :currency, :subtotal,
                                :discount, :shippingGross, :shippingVat, :shippingTaxCode, :tax, :total,
                                :customerExternalId, :label, decode(:nameEnc, 'hex'), decode(:phoneEnc, 'hex'),
                                :keyId, decode(:nameBidx, 'hex'), decode(:phoneBidx, 'hex'), :governorate, :city,
                                string_to_array(:tags, chr(31)), :note, :updatedAt, :inbox, 0, :now, :now)
                        on conflict (tenant_id, entity_id, channel, external_id) do nothing
                        """)
                .param("id", id)
                .param("tenantId", TenantContext.require())
                .param("entityId", entityId)
                .param("connectorId", connectorId)
                .param("source", sourceKind)
                .param("channel", channelOf(connectorId))
                .param("externalId", o.externalId())
                .param("orderNumber", o.orderNumber())
                .param("orderedAt", Timestamp.from(o.orderedAt()))
                .param("orderedOn", o.orderedOn())
                .param("paymentMethod", o.paymentMethod().name())
                .param("referenceOnly", referenceOnly)
                .param("currency", o.currency())
                .param("subtotal", o.subtotalMinor())
                .param("discount", o.discountMinor())
                .param("shippingGross", o.shippingGrossMinor())
                .param("shippingVat", o.shippingVatMinor())
                .param("shippingTaxCode", o.shippingTaxCode())
                .param("tax", o.taxMinor())
                .param("total", o.totalMinor())
                .param("customerExternalId", o.customerExternalId())
                .param("label", customer.label())
                .param("nameEnc", hex(nameEnc))
                .param("phoneEnc", hex(phoneEnc))
                .param("keyId", nameEnc == null && phoneEnc == null ? null : pii.keyId())
                .param("nameBidx", hex(pii.blindIndex(PiiCipher.NAME_FIELD, customer.normalizedName())))
                .param("phoneBidx", hex(pii.blindIndex(PiiCipher.PHONE_FIELD, customer.e164Phone())))
                .param("governorate", o.governorate())
                .param("city", o.city())
                .param("tags", String.join("\u001f", o.tags()))
                .param("note", o.note())
                .param("updatedAt", Timestamp.from(o.updatedAt()))
                .param("inbox", inboxId)
                .param("now", now)
                .update();
        if (inserted == 0) {
            return false;
        }
        insertLines(entityId, id, o, now);
        return true;
    }

    private void insertLines(UUID entityId, UUID orderId, ShopifyOrder o, Timestamp now) {
        for (ShopifyOrder.Line line : o.lines()) {
            UUID productId = catalog.resolveOrCreate(line.sku(), line.title(), line.grams(), line.taxCode());
            jdbc.sql("""
                            insert into commerce.sales_order_line (id, tenant_id, entity_id, order_id, line_no,
                                external_id, product_id, sku, title, qty, unit_price_minor, discount_minor, gross_minor,
                                vat_minor, net_minor, tax_code, vat_rate_bp, grams, created_at)
                            values (:id, :tenantId, :entityId, :orderId, :lineNo, :externalId, :productId, :sku,
                                    :title, :qty, :unitPrice, :discount, :gross, :vat, :net, :taxCode, :rate, :grams,
                                    :now)
                            """)
                    .param("id", Ids.newId())
                    .param("tenantId", TenantContext.require())
                    .param("entityId", entityId)
                    .param("orderId", orderId)
                    .param("lineNo", line.lineNo())
                    .param("externalId", line.externalId())
                    .param("productId", productId)
                    .param("sku", line.sku())
                    .param("title", line.title())
                    .param("qty", line.qty())
                    .param("unitPrice", line.unitPriceMinor())
                    .param("discount", line.discountMinor())
                    .param("gross", line.grossMinor())
                    .param("vat", line.vatMinor())
                    .param("net", line.netMinor())
                    .param("taxCode", line.taxCode())
                    .param("rate", line.vatRateBp())
                    .param("grams", line.grams())
                    .param("now", now)
                    .update();
        }
    }

    /** {@code orders/updated} before any shipment: replaces the header amounts and the lines. */
    private void replaceOrder(OrderRow order, ShopifyOrder o, Source source) {
        CustomerPii customer = o.customer();
        byte[] nameEnc = pii.encrypt(PiiCipher.NAME_FIELD, customer.name());
        byte[] phoneEnc = pii.encrypt(PiiCipher.PHONE_FIELD, customer.phone());
        Timestamp now = store.now();
        jdbc.sql("""
                        update commerce.sales_order
                        set payment_method = :paymentMethod, currency = :currency, subtotal_minor = :subtotal,
                            discount_minor = :discount, shipping_gross_minor = :shippingGross,
                            shipping_vat_minor = :shippingVat, shipping_tax_code = :shippingTaxCode, tax_minor = :tax,
                            total_minor = :total, customer_external_id = :customerExternalId, customer_label = :label,
                            customer_name_enc = decode(:nameEnc, 'hex'), customer_phone_enc = decode(:phoneEnc, 'hex'),
                            pii_key_id = :keyId, customer_name_bidx = decode(:nameBidx, 'hex'),
                            customer_phone_bidx = decode(:phoneBidx, 'hex'), ship_governorate = :governorate,
                            ship_city = :city, tags = string_to_array(:tags, chr(31)), note = :note,
                            source_updated_at = :updatedAt, last_inbox_id = :inbox, version = version + 1,
                            updated_at = :now
                        where id = :id
                        """)
                .param("paymentMethod", o.paymentMethod().name())
                .param("currency", o.currency())
                .param("subtotal", o.subtotalMinor())
                .param("discount", o.discountMinor())
                .param("shippingGross", o.shippingGrossMinor())
                .param("shippingVat", o.shippingVatMinor())
                .param("shippingTaxCode", o.shippingTaxCode())
                .param("tax", o.taxMinor())
                .param("total", o.totalMinor())
                .param("customerExternalId", o.customerExternalId())
                .param("label", customer.label())
                .param("nameEnc", hex(nameEnc))
                .param("phoneEnc", hex(phoneEnc))
                .param("keyId", nameEnc == null && phoneEnc == null ? null : pii.keyId())
                .param("nameBidx", hex(pii.blindIndex(PiiCipher.NAME_FIELD, customer.normalizedName())))
                .param("phoneBidx", hex(pii.blindIndex(PiiCipher.PHONE_FIELD, customer.e164Phone())))
                .param("governorate", o.governorate())
                .param("city", o.city())
                .param("tags", String.join("\u001f", o.tags()))
                .param("note", o.note())
                .param("updatedAt", Timestamp.from(o.updatedAt()))
                .param("inbox", source.inboxId())
                .param("now", now)
                .param("id", order.id())
                .update();
        jdbc.sql("delete from commerce.sales_order_line where order_id = :id").param("id", order.id()).update();
        insertLines(order.entityId(), order.id(), o, now);
    }

    private static String hex(byte[] bytes) {
        return bytes == null ? null : HexFormat.of().formatHex(bytes);
    }

    /** The sales channel of a connector's orders: SALLA for {@link ConnectorKind#SALLA_MOCK}, else SHOPIFY (r2c 9.5). */
    String channelOf(UUID connectorId) {
        return connectorId != null && connectors.find(connectorId)
                .filter(c -> c.kind() == ConnectorKind.SALLA_MOCK).isPresent() ? SALLA : CHANNEL;
    }

    /** Region and platform (ZATCA) invoice of a store order: plain facts without events (r2c 2.5, 9.5). */
    public void applyOrderFacts(String externalId, String region, String invoiceNumber, String invoiceUuid,
            Instant invoiceIssuedAt, Source source) {
        UUID entityId = entityOfConnector(source.connectorId());
        OrderRow order = store.lockOrder(entityId, channelOf(source.connectorId()), externalId)
                .orElseThrow(() -> new CommerceRetryLater("order " + externalId + " not received yet"));
        jdbc.sql("""
                        update commerce.sales_order
                        set ship_region = coalesce(:region, ship_region),
                            platform_invoice_number = coalesce(:number, platform_invoice_number),
                            platform_invoice_uuid = coalesce(:uuid, platform_invoice_uuid),
                            platform_invoice_issued_at = coalesce(cast(:issuedAt as timestamptz),
                                platform_invoice_issued_at)
                        where id = :id
                        """)
                .param("region", region).param("number", invoiceNumber).param("uuid", invoiceUuid)
                .param("issuedAt", invoiceIssuedAt == null ? null : Timestamp.from(invoiceIssuedAt))
                .param("id", order.id()).update();
    }

    /** The entity of a connector's store events: {@code config.entityId} when in scope, else the primary entity. */
    UUID entityOfConnector(UUID connectorId) {
        return connectorEntity(connectorId).orElseGet(() -> entities.primary().id());
    }

    private Optional<UUID> connectorEntity(UUID connectorId) {
        if (connectorId == null) {
            return Optional.empty();
        }
        return connectors.find(connectorId).map(ConnectorView::config)
                .map(c -> c.path("entityId").asString(""))
                .filter(s -> !s.isBlank())
                .map(UUID::fromString)
                .filter(EntityScope::contains);
    }

    /** The entity of an order's store id: the connector's entity when it has the order, else the first one. */
    private UUID entityOfOrder(String externalId, UUID connectorId) {
        List<UUID> candidates = store.entitiesOfOrder(channelOf(connectorId), externalId);
        if (candidates.isEmpty()) {
            throw new CommerceRetryLater("order " + externalId + " not received yet");
        }
        if (candidates.size() > 1) {
            Optional<UUID> preferred = connectorEntity(connectorId).filter(candidates::contains);
            if (preferred.isPresent()) {
                return preferred.get();
            }
            UUID primary = entities.primary().id();
            if (candidates.contains(primary)) {
                return primary;
            }
        }
        return candidates.getFirst();
    }

    private LegalEntity entity(UUID entityId) {
        return entities.find(entityId).orElseThrow(() -> new IllegalStateException("unknown entity " + entityId));
    }

    private UUID party(String code) {
        if (code == null) {
            throw malformed("provider", "is required");
        }
        return parties.findByCode(code).map(Party::id)
                .orElseThrow(() -> new CommerceRejected("unknown_party", "no party has the code " + code));
    }

    /**
     * The provider party of a fulfillment's {@code tracking_company}: the connector's {@code trackingCompanies} map,
     * else the PROVIDER whose English name (without a trailing parenthesis) matches.
     */
    private Optional<UUID> providerOf(String trackingCompany, UUID connectorId) {
        if (trackingCompany == null) {
            return Optional.empty();
        }
        if (connectorId != null) {
            String mapped = connectors.find(connectorId).map(ConnectorView::config)
                    .map(c -> c.path("trackingCompanies").path(trackingCompany).asString(""))
                    .orElse("");
            if (!mapped.isBlank()) {
                return parties.findByCode(mapped).map(Party::id);
            }
        }
        String wanted = trackingCompany.strip().toLowerCase(Locale.ROOT);
        return parties.list(PartyKind.PROVIDER).stream()
                .filter(p -> p.nameEn() != null
                        && p.nameEn().replaceAll("\\s*\\([^)]*\\)\\s*$", "").strip().toLowerCase(Locale.ROOT)
                        .equals(wanted))
                .map(Party::id)
                .findFirst();
    }

    private static Map<String, Object> data(Source source) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (source.providerEventId() != null) {
            data.put("providerEventId", source.providerEventId());
        }
        if (source.inboxId() != null) {
            data.put("inboxId", source.inboxId().toString());
        }
        if (source.topic() != null) {
            data.put("topic", source.topic());
        }
        return data;
    }

    /** A copy of a line's priced fields, restored when pricing is blocked. */
    private record LineSnapshot(LineRow line, UUID orderLineId, Integer deliveredQty, long grossMinor,
            long concessionMinor, Long deliveredGrossMinor, Long deliveredVatMinor, Long deliveredNetMinor,
            String taxCode, Integer vatRateBp, Long unitCostMinor, Long costMinor, boolean dirty) {

        static LineSnapshot of(LineRow l) {
            return new LineSnapshot(l, l.orderLineId, l.deliveredQty, l.grossMinor, l.concessionMinor,
                    l.deliveredGrossMinor, l.deliveredVatMinor, l.deliveredNetMinor, l.taxCode, l.vatRateBp,
                    l.unitCostMinor, l.costMinor, l.dirty);
        }

        void restore() {
            line.orderLineId = orderLineId;
            line.deliveredQty = deliveredQty;
            line.grossMinor = grossMinor;
            line.concessionMinor = concessionMinor;
            line.deliveredGrossMinor = deliveredGrossMinor;
            line.deliveredVatMinor = deliveredVatMinor;
            line.deliveredNetMinor = deliveredNetMinor;
            line.taxCode = taxCode;
            line.vatRateBp = vatRateBp;
            line.unitCostMinor = unitCostMinor;
            line.costMinor = costMinor;
            line.dirty = dirty;
        }
    }
}
