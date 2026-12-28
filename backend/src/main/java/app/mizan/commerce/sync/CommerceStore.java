package app.mizan.commerce.sync;

import app.mizan.commerce.OrderStatus;
import app.mizan.commerce.PaymentMethod;
import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.ShipmentStatus;
import app.mizan.commerce.sync.Pricing.OrderFacts;
import app.mizan.commerce.sync.Pricing.OrderLineFacts;
import app.mizan.commerce.sync.ShipmentRow.LineRow;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** JDBC access to commerce's own tables for the sync (orders, lines, shipments, shipment lines). */
@Repository
public class CommerceStore {

    /** The columns of a sales order that the sync reads. */
    public record OrderRow(UUID id, UUID entityId, String externalId, String orderNumber, OrderStatus status,
            boolean referenceOnly, String currency, PaymentMethod paymentMethod, long totalMinor,
            long shippingGrossMinor, long shippingVatMinor, String shippingTaxCode, Instant sourceUpdatedAt,
            LocalDate orderedOn, int version) {
    }

    /** Where a shipment lives, read without a lock. */
    public record ShipmentLocation(UUID shipmentId, UUID orderId, UUID entityId) {
    }

    /** A FORWARD/other shipment of an order as the order-status projection and 7.6 need it. */
    public record SiblingShipment(UUID id, ShipmentKind kind, ShipmentStatus status, Long codDueMinor,
            Long expectedCodMinor) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;

    CommerceStore(JdbcClient jdbc, JsonMapper json, AppClock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    Timestamp now() {
        return Timestamp.from(clock.instant());
    }

    // --- orders -----------------------------------------------------------------------------------------------------

    private static final String ORDER_COLUMNS = """
            id, entity_id, external_id, order_number, status, reference_only, currency, payment_method, total_minor,
            shipping_gross_minor, shipping_vat_minor, shipping_tax_code, source_updated_at, ordered_on, version
            """;

    private static OrderRow order(ResultSet rs, int n) throws SQLException {
        return new OrderRow(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                rs.getString("external_id"), rs.getString("order_number"), OrderStatus.valueOf(rs.getString("status")),
                rs.getBoolean("reference_only"), rs.getString("currency").strip(),
                PaymentMethod.valueOf(rs.getString("payment_method")), rs.getLong("total_minor"),
                rs.getLong("shipping_gross_minor"), rs.getLong("shipping_vat_minor"),
                rs.getString("shipping_tax_code"), rs.getObject("source_updated_at", OffsetDateTime.class).toInstant(),
                rs.getObject("ordered_on", LocalDate.class), rs.getInt("version"));
    }

    /** The order of a store id in the entity, locked for update. */
    public Optional<OrderRow> lockOrder(UUID entityId, String channel, String externalId) {
        return jdbc.sql("select " + ORDER_COLUMNS + """
                         from commerce.sales_order
                        where entity_id = :entityId and channel = :channel and external_id = :externalId
                        for update
                        """)
                .param("entityId", entityId)
                .param("channel", channel)
                .param("externalId", externalId)
                .query(CommerceStore::order)
                .optional();
    }

    /** The order by id, locked for update. */
    public Optional<OrderRow> lockOrder(UUID orderId) {
        return jdbc.sql("select " + ORDER_COLUMNS + " from commerce.sales_order where id = :id for update")
                .param("id", orderId)
                .query(CommerceStore::order)
                .optional();
    }

    /** Entities (in scope) whose orders carry this store id, primary candidates first. */
    public List<UUID> entitiesOfOrder(String channel, String externalId) {
        return jdbc.sql("""
                        select entity_id from commerce.sales_order
                        where tenant_id = :tenantId and channel = :channel and external_id = :externalId
                        order by entity_id
                        """)
                .param("tenantId", TenantContext.require())
                .param("channel", channel)
                .param("externalId", externalId)
                .query(UUID.class)
                .list();
    }

    /** The lines of an order (by line number) as pricing reads them. */
    public OrderFacts orderFacts(OrderRow order) {
        Map<UUID, OrderLineFacts> lines = new LinkedHashMap<>();
        jdbc.sql("""
                        select id, sku, qty, gross_minor, vat_minor, tax_code, vat_rate_bp
                        from commerce.sales_order_line where order_id = :orderId order by line_no
                        """)
                .param("orderId", order.id())
                .query((rs, n) -> new OrderLineFacts(rs.getObject("id", UUID.class), rs.getString("sku"),
                        rs.getInt("qty"), rs.getLong("gross_minor"), rs.getLong("vat_minor"), rs.getString("tax_code"),
                        rs.getInt("vat_rate_bp")))
                .list()
                .forEach(l -> lines.put(l.id(), l));
        return new OrderFacts(order.id(), order.orderNumber(), order.paymentMethod(), order.currency(),
                order.shippingGrossMinor(), order.shippingVatMinor(), order.shippingTaxCode(), lines,
                prepaidBalance(order.id()), channel(order.id()));
    }

    /** Captured minus refunded gateway payments of a prepaid order (r2c 2.5). */
    long prepaidBalance(UUID orderId) {
        return jdbc.sql("select captured_minor - refunded_minor from commerce.sales_order where id = :id")
                .param("id", orderId).query(Long.class).optional().orElse(0L);
    }

    String channel(UUID orderId) {
        return jdbc.sql("select channel from commerce.sales_order where id = :id")
                .param("id", orderId).query(String.class).optional().orElse("SHOPIFY");
    }

    /** An order line with its store line id and product. */
    public record OrderLineRef(UUID id, int lineNo, String externalId, UUID productId, String sku, int qty,
            long grossMinor, String taxCode, int vatRateBp) {
    }

    public List<OrderLineRef> orderLines(UUID orderId) {
        return jdbc.sql("""
                        select id, line_no, external_id, product_id, sku, qty, gross_minor, tax_code, vat_rate_bp
                        from commerce.sales_order_line where order_id = :orderId order by line_no
                        """)
                .param("orderId", orderId)
                .query((rs, n) -> new OrderLineRef(rs.getObject("id", UUID.class), rs.getInt("line_no"),
                        rs.getString("external_id"), rs.getObject("product_id", UUID.class), rs.getString("sku"),
                        rs.getInt("qty"), rs.getLong("gross_minor"), rs.getString("tax_code"),
                        rs.getInt("vat_rate_bp")))
                .list();
    }

    public void setOrderStatus(UUID orderId, OrderStatus status) {
        jdbc.sql("""
                        update commerce.sales_order
                        set status = :status, version = version + 1, updated_at = :now
                        where id = :id
                        """)
                .param("status", status.name())
                .param("now", now())
                .param("id", orderId)
                .update();
    }

    /** The shipments of an order (any kind), oldest first. */
    public List<SiblingShipment> shipmentsOfOrder(UUID orderId) {
        return jdbc.sql("""
                        select s.id, s.kind, s.status, s.cod_due_minor, v.expected_cod_minor
                        from commerce.shipment s
                        join commerce.v_shipment v on v.id = s.id
                        where s.order_id = :orderId
                        order by s.id
                        """)
                .param("orderId", orderId)
                .query((rs, n) -> new SiblingShipment(rs.getObject("id", UUID.class),
                        ShipmentKind.valueOf(rs.getString("kind")), ShipmentStatus.valueOf(rs.getString("status")),
                        (Long) rs.getObject("cod_due_minor"), (Long) rs.getObject("expected_cod_minor")))
                .list();
    }

    // --- shipments --------------------------------------------------------------------------------------------------

    /** Shipments in scope with this normalised AWB (one per entity at most). */
    public List<ShipmentLocation> locate(String awbNormalized) {
        return jdbc.sql("""
                        select id, order_id, entity_id from commerce.shipment
                        where tenant_id = :tenantId and awb_normalized = :awb
                        order by entity_id
                        """)
                .param("tenantId", TenantContext.require())
                .param("awb", awbNormalized)
                .query((rs, n) -> new ShipmentLocation(rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class), rs.getObject("entity_id", UUID.class)))
                .list();
    }

    /** The id of the shipment with this AWB in the entity, without a lock. */
    public Optional<UUID> shipmentIdByAwb(UUID entityId, String awbNormalized) {
        return jdbc.sql("select id from commerce.shipment where entity_id = :entityId and awb_normalized = :awb")
                .param("entityId", entityId)
                .param("awb", awbNormalized)
                .query(UUID.class)
                .optional();
    }

    /** The latest FORWARD shipment of an order. */
    public Optional<UUID> latestForward(UUID orderId) {
        return jdbc.sql("""
                        select id from commerce.shipment
                        where order_id = :orderId and kind = 'FORWARD'
                        order by id desc limit 1
                        """)
                .param("orderId", orderId)
                .query(UUID.class)
                .optional();
    }

    /** The shipment with its lines, locked for update. */
    public Optional<ShipmentRow> lockShipment(UUID shipmentId) {
        Optional<ShipmentRow> row = jdbc.sql("""
                        select id, entity_id, order_id, connector_id, awb, awb_normalized, kind, status,
                               provider_party_id, carrier_party_id, related_shipment_id, related_awb, currency,
                               initial_cod_minor, cod_history::text as cod_history,
                               status_history::text as status_history, final_cod_minor, cod_due_minor,
                               refusal_fee_minor, return_reason, declared_weight_grams, governorate, city, zone,
                               last_sequence, ofd_sequence, final_sequence, picked_up_on, out_for_delivery_on,
                               delivered_on, returned_on, lost_on, last_event_at, last_event_on, reference_only,
                               last_inbox_id, version
                        from commerce.shipment where id = :id
                        for update
                        """)
                .param("id", shipmentId)
                .query((rs, n) -> {
                    ShipmentRow s = new ShipmentRow();
                    s.id = rs.getObject("id", UUID.class);
                    s.entityId = rs.getObject("entity_id", UUID.class);
                    s.orderId = rs.getObject("order_id", UUID.class);
                    s.connectorId = rs.getObject("connector_id", UUID.class);
                    s.awb = rs.getString("awb");
                    s.awbNormalized = rs.getString("awb_normalized");
                    s.kind = ShipmentKind.valueOf(rs.getString("kind"));
                    s.status = ShipmentStatus.valueOf(rs.getString("status"));
                    s.providerPartyId = rs.getObject("provider_party_id", UUID.class);
                    s.carrierPartyId = rs.getObject("carrier_party_id", UUID.class);
                    s.relatedShipmentId = rs.getObject("related_shipment_id", UUID.class);
                    s.relatedAwb = rs.getString("related_awb");
                    s.currency = rs.getString("currency").strip();
                    s.initialCodMinor = (Long) rs.getObject("initial_cod_minor");
                    s.codHistory = new ArrayList<>(History.codFrom(json.readTree(rs.getString("cod_history"))));
                    s.statusHistory = new ArrayList<>(History.statusFrom(json.readTree(
                            rs.getString("status_history"))));
                    s.finalCodMinor = (Long) rs.getObject("final_cod_minor");
                    s.codDueMinor = (Long) rs.getObject("cod_due_minor");
                    s.refusalFeeMinor = (Long) rs.getObject("refusal_fee_minor");
                    s.returnReason = rs.getString("return_reason");
                    s.declaredWeightGrams = (Integer) rs.getObject("declared_weight_grams");
                    s.governorate = rs.getString("governorate");
                    s.city = rs.getString("city");
                    s.zone = rs.getString("zone");
                    s.lastSequence = rs.getInt("last_sequence");
                    s.ofdSequence = (Integer) rs.getObject("ofd_sequence");
                    s.finalSequence = (Integer) rs.getObject("final_sequence");
                    s.pickedUpOn = rs.getObject("picked_up_on", LocalDate.class);
                    s.outForDeliveryOn = rs.getObject("out_for_delivery_on", LocalDate.class);
                    s.deliveredOn = rs.getObject("delivered_on", LocalDate.class);
                    s.returnedOn = rs.getObject("returned_on", LocalDate.class);
                    s.lostOn = rs.getObject("lost_on", LocalDate.class);
                    OffsetDateTime last = rs.getObject("last_event_at", OffsetDateTime.class);
                    s.lastEventAt = last == null ? null : last.toInstant();
                    s.lastEventOn = rs.getObject("last_event_on", LocalDate.class);
                    s.referenceOnly = rs.getBoolean("reference_only");
                    s.lastInboxId = rs.getObject("last_inbox_id", UUID.class);
                    s.version = rs.getInt("version");
                    return s;
                })
                .optional();
        row.ifPresent(s -> s.lines = new ArrayList<>(lines(s.id)));
        return row;
    }

    /** The lines of a shipment by line number. */
    public List<LineRow> lines(UUID shipmentId) {
        return jdbc.sql("""
                        select id, line_no, direction, order_line_id, product_id, sku, qty, delivered_qty, gross_minor,
                               concession_minor, delivered_gross_minor, delivered_vat_minor, delivered_net_minor,
                               tax_code, vat_rate_bp, unit_cost_minor, cost_minor
                        from commerce.shipment_line where shipment_id = :id order by line_no
                        """)
                .param("id", shipmentId)
                .query((rs, n) -> {
                    LineRow l = new LineRow();
                    l.id = rs.getObject("id", UUID.class);
                    l.lineNo = rs.getInt("line_no");
                    l.direction = rs.getString("direction");
                    l.orderLineId = rs.getObject("order_line_id", UUID.class);
                    l.productId = rs.getObject("product_id", UUID.class);
                    l.sku = rs.getString("sku");
                    l.qty = rs.getInt("qty");
                    l.deliveredQty = (Integer) rs.getObject("delivered_qty");
                    l.grossMinor = rs.getLong("gross_minor");
                    l.concessionMinor = rs.getLong("concession_minor");
                    l.deliveredGrossMinor = (Long) rs.getObject("delivered_gross_minor");
                    l.deliveredVatMinor = (Long) rs.getObject("delivered_vat_minor");
                    l.deliveredNetMinor = (Long) rs.getObject("delivered_net_minor");
                    l.taxCode = rs.getString("tax_code");
                    l.vatRateBp = (Integer) rs.getObject("vat_rate_bp");
                    l.unitCostMinor = (Long) rs.getObject("unit_cost_minor");
                    l.costMinor = (Long) rs.getObject("cost_minor");
                    return l;
                })
                .list();
    }

    /**
     * Inserts a new shipment row ({@code on conflict do nothing} on the entity's AWB); false when another transaction
     * created it first.
     */
    public boolean insertShipment(ShipmentRow s) {
        Timestamp now = now();
        int inserted = jdbc.sql("""
                        insert into commerce.shipment (id, tenant_id, entity_id, order_id, connector_id, awb, kind, status,
                                                       provider_party_id, carrier_party_id, related_shipment_id,
                                                       related_awb, currency, initial_cod_minor, reference_only,
                                                       last_inbox_id, version, created_at, updated_at)
                        values (:id, :tenantId, :entityId, :orderId, :connectorId, :awb, :kind, 'CREATED',
                                :provider, :carrier, :related, :relatedAwb, :currency, :initial, :referenceOnly,
                                :inbox, 0, :now, :now)
                        on conflict (tenant_id, entity_id, awb_normalized) do nothing
                        """)
                .param("id", s.id)
                .param("tenantId", TenantContext.require())
                .param("entityId", s.entityId)
                .param("orderId", s.orderId)
                .param("connectorId", s.connectorId)
                .param("awb", s.awb)
                .param("kind", s.kind.name())
                .param("provider", s.providerPartyId)
                .param("carrier", s.carrierPartyId)
                .param("related", s.relatedShipmentId)
                .param("relatedAwb", s.relatedAwb)
                .param("currency", s.currency)
                .param("initial", s.initialCodMinor)
                .param("referenceOnly", s.referenceOnly)
                .param("inbox", s.lastInboxId)
                .param("now", now)
                .update();
        return inserted == 1;
    }

    /** Writes every mutable column of the shipment and inserts its new lines; bumps the version. */
    public void saveShipment(ShipmentRow s) {
        Timestamp now = now();
        jdbc.sql("""
                        update commerce.shipment
                        set connector_id = :connectorId, kind = :kind, status = :status, provider_party_id = :provider,
                            carrier_party_id = :carrier, related_shipment_id = :related, related_awb = :relatedAwb,
                            initial_cod_minor = :initial, cod_history = cast(:cod as jsonb),
                            status_history = cast(:statuses as jsonb), final_cod_minor = :finalCod,
                            cod_due_minor = :codDue, refusal_fee_minor = :fee, return_reason = :reason,
                            declared_weight_grams = :weight, governorate = :governorate, city = :city, zone = :zone,
                            last_sequence = :lastSeq, ofd_sequence = :ofdSeq, final_sequence = :finalSeq,
                            picked_up_on = :pickedUp, out_for_delivery_on = :ofdOn, delivered_on = :deliveredOn,
                            returned_on = :returnedOn, lost_on = :lostOn, last_event_at = :lastAt,
                            last_event_on = :lastOn, last_inbox_id = :inbox, version = version + 1, updated_at = :now
                        where id = :id
                        """)
                .param("connectorId", s.connectorId)
                .param("kind", s.kind.name())
                .param("status", s.status.name())
                .param("provider", s.providerPartyId)
                .param("carrier", s.carrierPartyId)
                .param("related", s.relatedShipmentId)
                .param("relatedAwb", s.relatedAwb)
                .param("initial", s.initialCodMinor)
                .param("cod", json.writeValueAsString(History.codJson(s.codHistory)))
                .param("statuses", json.writeValueAsString(History.statusJson(s.statusHistory)))
                .param("finalCod", s.finalCodMinor)
                .param("codDue", s.codDueMinor)
                .param("fee", s.refusalFeeMinor)
                .param("reason", s.returnReason)
                .param("weight", s.declaredWeightGrams)
                .param("governorate", s.governorate)
                .param("city", s.city)
                .param("zone", s.zone)
                .param("lastSeq", s.lastSequence)
                .param("ofdSeq", s.ofdSequence)
                .param("finalSeq", s.finalSequence)
                .param("pickedUp", s.pickedUpOn)
                .param("ofdOn", s.outForDeliveryOn)
                .param("deliveredOn", s.deliveredOn)
                .param("returnedOn", s.returnedOn)
                .param("lostOn", s.lostOn)
                .param("lastAt", s.lastEventAt == null ? null : Timestamp.from(s.lastEventAt))
                .param("lastOn", s.lastEventOn)
                .param("inbox", s.lastInboxId)
                .param("now", now)
                .param("id", s.id)
                .update();
        s.version++;
        for (LineRow l : s.lines) {
            if (l.inserted) {
                insertLine(s, l, now);
                l.inserted = false;
                l.dirty = false;
            } else if (l.dirty) {
                updateLine(l, now);
                l.dirty = false;
            }
        }
    }

    private void insertLine(ShipmentRow s, LineRow l, Timestamp now) {
        jdbc.sql("""
                        insert into commerce.shipment_line (id, tenant_id, entity_id, shipment_id, line_no, direction,
                                                            order_line_id, product_id, sku, qty, delivered_qty,
                                                            gross_minor, concession_minor, delivered_gross_minor,
                                                            delivered_vat_minor, delivered_net_minor, tax_code,
                                                            vat_rate_bp, unit_cost_minor, cost_minor, created_at,
                                                            updated_at)
                        values (:id, :tenantId, :entityId, :shipmentId, :lineNo, :direction, :orderLineId, :productId,
                                :sku, :qty, :deliveredQty, :gross, :concession, :dGross, :dVat, :dNet, :taxCode, :rate,
                                :unitCost, :cost, :now, :now)
                        """)
                .param("id", l.id)
                .param("tenantId", TenantContext.require())
                .param("entityId", s.entityId)
                .param("shipmentId", s.id)
                .param("lineNo", l.lineNo)
                .param("direction", l.direction)
                .param("orderLineId", l.orderLineId)
                .param("productId", l.productId)
                .param("sku", l.sku)
                .param("qty", l.qty)
                .param("deliveredQty", l.deliveredQty)
                .param("gross", l.grossMinor)
                .param("concession", l.concessionMinor)
                .param("dGross", l.deliveredGrossMinor)
                .param("dVat", l.deliveredVatMinor)
                .param("dNet", l.deliveredNetMinor)
                .param("taxCode", l.taxCode)
                .param("rate", l.vatRateBp)
                .param("unitCost", l.unitCostMinor)
                .param("cost", l.costMinor)
                .param("now", now)
                .update();
    }

    private void updateLine(LineRow l, Timestamp now) {
        jdbc.sql("""
                        update commerce.shipment_line
                        set order_line_id = :orderLineId, delivered_qty = :deliveredQty, gross_minor = :gross,
                            concession_minor = :concession, delivered_gross_minor = :dGross,
                            delivered_vat_minor = :dVat, delivered_net_minor = :dNet, tax_code = :taxCode,
                            vat_rate_bp = :rate, unit_cost_minor = :unitCost, cost_minor = :cost, updated_at = :now
                        where id = :id
                        """)
                .param("orderLineId", l.orderLineId)
                .param("deliveredQty", l.deliveredQty)
                .param("gross", l.grossMinor)
                .param("concession", l.concessionMinor)
                .param("dGross", l.deliveredGrossMinor)
                .param("dVat", l.deliveredVatMinor)
                .param("dNet", l.deliveredNetMinor)
                .param("taxCode", l.taxCode)
                .param("rate", l.vatRateBp)
                .param("unitCost", l.unitCostMinor)
                .param("cost", l.costMinor)
                .param("now", now)
                .param("id", l.id)
                .update();
    }

    /** Final shipments of the entity whose amounts are not frozen yet (8.4). */
    public List<ShipmentLocation> unfrozenFinal(UUID entityId) {
        return jdbc.sql("""
                        select id, order_id, entity_id from commerce.shipment
                        where entity_id = :entityId and cod_due_minor is null
                          and status in ('DELIVERED', 'PARTIALLY_DELIVERED', 'RETURNED')
                        order by id
                        """)
                .param("entityId", entityId)
                .query((rs, n) -> new ShipmentLocation(rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class), rs.getObject("entity_id", UUID.class)))
                .list();
    }

    static String[] textArray(Array array) throws SQLException {
        return array == null ? new String[0] : (String[]) array.getArray();
    }
}
