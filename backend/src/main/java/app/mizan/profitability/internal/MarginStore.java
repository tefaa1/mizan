package app.mizan.profitability.internal;

import app.mizan.platform.ids.Ids;
import app.mizan.profitability.internal.MarginModel.Charge;
import app.mizan.profitability.internal.MarginModel.Event;
import app.mizan.profitability.internal.MarginModel.Fee;
import app.mizan.profitability.internal.MarginModel.Line;
import app.mizan.profitability.internal.MarginModel.OrderInput;
import app.mizan.profitability.internal.MarginModel.Payment;
import app.mizan.profitability.internal.MarginModel.Row;
import app.mizan.profitability.internal.MarginModel.Shipment;
import app.mizan.profitability.internal.MarginModel.Source;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Reads the margin sources through the upstream views (r2c 3.1) and writes {@code profit.order_margin}. */
@Component
class MarginStore {

    static final List<String> ORDER_EVENTS = List.of("OrderDelivered", "PartialDelivery", "ExchangeDelivered",
            "RefusalFeeCollected", "ReturnPickupRefundPaidByCourier");
    static final List<String> SPEND_STATES = List.of("PUBLISHED", "MATCHED", "POSTED", "BANKED", "CLOSED");

    private final JdbcClient jdbc;
    private final JsonMapper json;

    MarginStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** A channel x day of ad spend. */
    record Day(String channel, LocalDate day) {
    }

    record OrderDay(UUID orderId, String orderNumber, String channel, LocalDate orderedOn) {
    }

    // --- commerce orders ------------------------------------------------------------------------------------------

    Optional<OrderDay> orderDay(UUID entity, UUID orderId) {
        return jdbc.sql("""
                        select order_id, order_number, channel, ordered_on from commerce.v_order_attribute
                        where entity_id = :e and order_id = :o and not reference_only
                        """)
                .param("e", entity).param("o", orderId)
                .query((rs, n) -> new OrderDay(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, LocalDate.class)))
                .optional();
    }

    /** Non-reference-only orders of a channel and day, by order number (5.2). */
    List<OrderDay> ordersOfDay(UUID entity, Day day) {
        return jdbc.sql("""
                        select order_id, order_number, channel, ordered_on from commerce.v_order_attribute
                        where entity_id = :e and channel = :c and ordered_on = :d and not reference_only
                        order by order_number, order_id
                        """)
                .param("e", entity).param("c", day.channel()).param("d", day.day())
                .query((rs, n) -> new OrderDay(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, LocalDate.class)))
                .list();
    }

    List<UUID> ordersInRange(UUID entity, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        select order_id from commerce.v_order_attribute
                        where entity_id = :e and ordered_on between :f and :t order by order_id
                        """)
                .param("e", entity).param("f", from).param("t", to).query(UUID.class).list();
    }

    Optional<OrderInput> loadOrder(UUID entity, UUID orderId) {
        Optional<OrderHead> head = jdbc.sql("""
                        select a.order_id, a.order_number, a.channel, a.payment_method, a.payment_instrument,
                               a.ship_region, a.ordered_on, a.status, a.reference_only, o.currency,
                               coalesce(o.shipping_gross_minor, 0) - coalesce(o.shipping_vat_minor, 0)
                        from commerce.v_order_attribute a
                        join commerce.v_order o on o.id = a.order_id
                        where a.entity_id = :e and a.order_id = :o
                        """)
                .param("e", entity).param("o", orderId)
                .query((rs, n) -> new OrderHead(rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getObject(7, LocalDate.class), rs.getString(8), rs.getBoolean(9),
                        rs.getString(10), rs.getLong(11)))
                .optional();
        if (head.isEmpty()) {
            return Optional.empty();
        }
        OrderHead h = head.get();
        if (h.referenceOnly()) {
            return Optional.of(new OrderInput(orderId, h.number(), h.channel(), h.method(), h.instrument(),
                    h.region(), h.orderedOn(), h.status(), h.currency(), 0, true, List.of(), List.of(), List.of(),
                    List.of(), List.of(), MarginModel.AdShare.NONE));
        }
        List<Line> lines = jdbc.sql("""
                        select l.id, l.line_no, l.sku, l.qty, l.gross_minor, l.net_minor,
                               commerce.fn_unit_cost(:e, l.sku, :d)
                        from commerce.v_order_line l where l.order_id = :o order by l.line_no
                        """)
                .param("e", entity).param("o", orderId).param("d", h.orderedOn())
                .query((rs, n) -> new Line(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3), rs.getInt(4),
                        rs.getLong(5), rs.getLong(6), (Long) rs.getObject(7)))
                .list();
        List<Shipment> shipments = new ArrayList<>();
        jdbc.sql("""
                        select s.id, s.awb, s.kind, s.status, s.provider_party_id, s.carrier_party_id, s.picked_up_on,
                               s.delivered_on, s.returned_on, s.lost_on, s.zone, s.declared_weight_grams,
                               s.expected_cod_minor,
                               (select coalesce(sum(sl.gross_minor), 0) from commerce.v_shipment_line sl
                                where sl.shipment_id = s.id)
                        from commerce.v_shipment s where s.order_id = :o and s.entity_id = :e
                        order by s.created_at, s.awb
                        """)
                .param("e", entity).param("o", orderId)
                .query((ResultSet rs) -> {
                    Shipment s = new Shipment(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class),
                            rs.getObject(7, LocalDate.class), rs.getObject(8, LocalDate.class),
                            rs.getObject(9, LocalDate.class), rs.getObject(10, LocalDate.class), List.of());
                    String outcome = OrderMarginCalculator.estimateOutcome(s);
                    List<Fee> fees = outcome == null || s.providerPartyId() == null ? List.of()
                            : estimate(entity, s.providerPartyId(), s.carrierPartyId(), rs.getString(11),
                                    (Integer) rs.getObject(12), (Long) rs.getObject(13), rs.getLong(14), outcome,
                                    s.pickedUpOn());
                    shipments.add(new Shipment(s.id(), s.awb(), s.kind(), s.status(), s.providerPartyId(),
                            s.carrierPartyId(), s.pickedUpOn(), s.deliveredOn(), s.returnedOn(), s.lostOn(), fees));
                });
        List<Payment> payments = jdbc.sql("""
                        select kind, transaction_ref, provider_party_id, amount_minor, occurred_on
                        from commerce.v_payment_transaction where order_id = :o and entity_id = :e order by seq
                        """)
                .param("e", entity).param("o", orderId)
                .query((rs, n) -> new Payment(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getLong(4), rs.getObject(5, LocalDate.class), List.of()))
                .list().stream()
                .map(p -> "CAPTURE".equals(p.kind()) && p.providerPartyId() != null
                        ? new Payment(p.kind(), p.transactionRef(), p.providerPartyId(), p.amountMinor(),
                        p.occurredOn(), estimate(entity, p.providerPartyId(), null, null, null, null,
                        p.amountMinor(), "CAPTURE", p.occurredOn() == null ? h.orderedOn() : p.occurredOn()))
                        : p)
                .toList();
        List<Event> events = jdbc.sql("""
                        select event_type, event_key, payload::text from ledger.v_business_event
                        where status = 'POSTED' and event_type in (:types) and payload ->> 'orderId' = :o
                        order by event_key
                        """)
                .param("types", ORDER_EVENTS).param("o", orderId.toString())
                .query((rs, n) -> new Event(rs.getString(1), rs.getString(2), json.readTree(rs.getString(3))))
                .list();
        List<String> awbs = shipments.stream().map(Shipment::awb).filter(a -> a != null).toList();
        List<String> refs = payments.stream().map(Payment::transactionRef).filter(r -> r != null).toList();
        List<Charge> charges = jdbc.sql("""
                        select statement_line_id, statement_key, provider_kind, line_kind, awb, transaction_ref,
                               order_ref, sku, qty, fee_type, net_minor, cost_minor, amount_minor
                        from settlement.v_order_charge
                        where entity_id = :e and provider_kind is distinct from 'MARKETPLACE'
                          and (order_id = :o or awb in (:awbs) or transaction_ref in (:refs))
                        order by document_date, statement_key, statement_line_id, fee_type
                        """)
                .param("e", entity).param("o", orderId)
                .param("awbs", awbs.isEmpty() ? List.of(" ") : awbs)
                .param("refs", refs.isEmpty() ? List.of(" ") : refs)
                .query((rs, n) -> charge(rs))
                .list();
        return Optional.of(new OrderInput(orderId, h.number(), h.channel(), h.method(), h.instrument(), h.region(),
                h.orderedOn(), h.status(), h.currency(), h.shippingNet(), false, lines, shipments, payments, events,
                charges, MarginModel.AdShare.NONE));
    }

    private record OrderHead(String number, String channel, String method, String instrument, String region,
            LocalDate orderedOn, String status, boolean referenceOnly, String currency, long shippingNet) {
    }

    private List<Fee> estimate(UUID entity, UUID provider, UUID carrier, String zone, Integer weight, Long cod,
            long gross, String outcome, LocalDate on) {
        if (on == null) {
            return List.of();
        }
        return jdbc.sql("""
                        select fee_type, net_minor from settlement.fn_estimate_fees(:e, :p, :c, :z, :w, :cod, :g, :o, :d)
                        where fee_type is not null and net_minor is not null order by fee_type
                        """)
                .param("e", entity).param("p", provider).param("c", carrier).param("z", zone).param("w", weight)
                .param("cod", cod).param("g", gross).param("o", outcome).param("d", on)
                .query((rs, n) -> new Fee(rs.getString(1), rs.getLong(2)))
                .list();
    }

    private static Charge charge(ResultSet rs) throws SQLException {
        return new Charge(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), (Integer) rs.getObject(9),
                rs.getString(10), (Long) rs.getObject(11), (Long) rs.getObject(12), (Long) rs.getObject(13));
    }

    // --- ad spend ---------------------------------------------------------------------------------------------------

    /** Spend lines of a channel and day across every published AD_SPEND file of the entity (positive minor units). */
    List<Source> spendLines(UUID entity, Day day) {
        return jdbc.sql("""
                        select l.id, (l.payload ->> 'spendMinor')::bigint
                        from intake.v_statement_line l
                        join intake.v_statement s on s.id = l.statement_id
                        where s.entity_id = :e and s.kind = 'AD_SPEND' and s.state in (:states)
                          and l.payload ->> 'channel' = :c and (l.payload ->> 'spendDate')::date = :d
                        order by l.id
                        """)
                .param("e", entity).param("states", SPEND_STATES).param("c", day.channel()).param("d", day.day())
                .query((rs, n) -> new Source("AD_SPEND_LINE", rs.getObject(1, UUID.class).toString(), rs.getLong(2)))
                .list();
    }

    List<Day> spendDaysOfStatement(UUID statementId) {
        return jdbc.sql("""
                        select distinct l.payload ->> 'channel', (l.payload ->> 'spendDate')::date
                        from intake.v_statement_line l where l.statement_id = :s
                          and l.payload ->> 'channel' is not null and l.payload ->> 'spendDate' is not null
                        order by 1, 2
                        """)
                .param("s", statementId)
                .query((rs, n) -> new Day(rs.getString(1), rs.getObject(2, LocalDate.class)))
                .list();
    }

    List<Day> spendDaysInRange(UUID entity, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        select distinct l.payload ->> 'channel', (l.payload ->> 'spendDate')::date
                        from intake.v_statement_line l
                        join intake.v_statement s on s.id = l.statement_id
                        where s.entity_id = :e and s.kind = 'AD_SPEND' and s.state in (:states)
                          and (l.payload ->> 'spendDate')::date between :f and :t
                        order by 1, 2
                        """)
                .param("e", entity).param("states", SPEND_STATES).param("f", from).param("t", to)
                .query((rs, n) -> new Day(rs.getString(1), rs.getObject(2, LocalDate.class)))
                .list();
    }

    String functionalCurrency(UUID entity) {
        return jdbc.sql("select functional_currency from legal_entity where id = :e").param("e", entity)
                .query(String.class).single();
    }

    // --- marketplace ------------------------------------------------------------------------------------------------

    record MarketKey(UUID providerPartyId, String providerCode, String orderRef) {

        String orderKey() {
            return "MKT:" + providerCode + ":" + orderRef;
        }
    }

    List<MarketKey> marketKeys(UUID entity, String where, Object value, Object value2) {
        return jdbc.sql("""
                        select distinct c.provider_party_id, p.code, c.order_ref
                        from settlement.v_order_charge c join party p on p.id = c.provider_party_id
                        where c.entity_id = :e and c.provider_kind = 'MARKETPLACE' and c.order_ref is not null
                          and\s""" + where + " order by 2, 3")
                .param("e", entity).param("v", value).param("w", value2)
                .query((rs, n) -> new MarketKey(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)))
                .list();
    }

    List<Charge> marketCharges(UUID entity, MarketKey key) {
        return jdbc.sql("""
                        select statement_line_id, statement_key, provider_kind, line_kind, awb, transaction_ref,
                               order_ref, sku, qty, fee_type, net_minor, cost_minor, amount_minor
                        from settlement.v_order_charge
                        where entity_id = :e and provider_kind = 'MARKETPLACE' and provider_party_id = :p
                          and order_ref = :r
                        order by document_date, statement_key, statement_line_id, fee_type
                        """)
                .param("e", entity).param("p", key.providerPartyId()).param("r", key.orderRef())
                .query((rs, n) -> charge(rs)).list();
    }

    LocalDate marketOrderDate(UUID entity, MarketKey key) {
        return jdbc.sql("""
                        select min(document_date) from settlement.v_order_charge
                        where entity_id = :e and provider_kind = 'MARKETPLACE' and provider_party_id = :p
                          and order_ref = :r
                        """)
                .param("e", entity).param("p", key.providerPartyId()).param("r", key.orderRef())
                .query(LocalDate.class).optional().orElse(null);
    }

    // --- events -----------------------------------------------------------------------------------------------------

    record PostedEvent(UUID id, String eventType, UUID sourceId, String payload) {
    }

    List<PostedEvent> events(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        select id, event_type, source_id, payload::text from ledger.v_business_event
                        where id in (:ids) order by id
                        """)
                .param("ids", ids)
                .query((rs, n) -> new PostedEvent(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, UUID.class), rs.getString(4)))
                .list();
    }

    List<UUID> ordersOfAwbs(UUID entity, Collection<String> awbs) {
        if (awbs.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        select distinct order_id from commerce.v_shipment
                        where entity_id = :e and (awb in (:a) or awb_normalized in (:a))
                        """)
                .param("e", entity).param("a", awbs).query(UUID.class).list();
    }

    List<UUID> ordersOfShipments(UUID entity, Collection<UUID> shipments) {
        if (shipments.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("select distinct order_id from commerce.v_shipment where entity_id = :e and id in (:s)")
                .param("e", entity).param("s", shipments).query(UUID.class).list();
    }

    /** Orders touched by the charges of a statement (awb, transaction ref or order id). */
    List<UUID> ordersOfStatement(UUID entity, UUID statementId) {
        return jdbc.sql("""
                        select distinct s.order_id from settlement.v_order_charge c
                        join commerce.v_shipment s on s.entity_id = c.entity_id and s.awb = c.awb
                        where c.entity_id = :e and c.statement_id = :s
                        union
                        select distinct t.order_id from settlement.v_order_charge c
                        join commerce.v_payment_transaction t on t.entity_id = c.entity_id
                                                             and t.transaction_ref = c.transaction_ref
                        where c.entity_id = :e and c.statement_id = :s
                        union
                        select distinct c.order_id from settlement.v_order_charge c
                        where c.entity_id = :e and c.statement_id = :s and c.order_id is not null
                        """)
                .param("e", entity).param("s", statementId).query(UUID.class).list();
    }

    // --- writes -----------------------------------------------------------------------------------------------------

    /**
     * Rewrites the rows of one order key (5.1 step 2): deletes the grains no longer produced, upserts the rest on
     * {@code order_margin_grain_key}.
     */
    void replace(UUID entity, String orderKey, List<Row> rows, Instant now) {
        List<String> keep = rows.stream().map(r -> r.lineKey() + "|" + r.component()).toList();
        jdbc.sql("""
                        delete from profit.order_margin
                        where entity_id = :e and order_key = :k and (line_key || '|' || component) not in (:keep)
                        """)
                .param("e", entity).param("k", orderKey).param("keep", keep.isEmpty() ? List.of(" ") : keep)
                .update();
        for (Row r : rows) {
            jdbc.sql("""
                            insert into profit.order_margin (id, tenant_id, entity_id, order_key, order_id, order_number,
                                line_key, sku, component, provenance, amount_minor, currency, channel,
                                provider_party_id, carrier_party_id, payment_method, payment_class, region, outcome,
                                order_date, outcome_date, qty, delivered_qty, sources, computed_at)
                            select :id, le.tenant_id, le.id, :k, :oid, :onum, :lk, :sku, :comp, :prov, :amt, :cur, :ch,
                                   :pp, :cp, :pm, :pc, :reg, :out, :od, :outd, :qty, :dq, cast(:src as jsonb), :now
                            from legal_entity le where le.id = :e
                            on conflict on constraint order_margin_grain_key do update set
                                order_id = excluded.order_id, order_number = excluded.order_number, sku = excluded.sku,
                                provenance = excluded.provenance, amount_minor = excluded.amount_minor,
                                currency = excluded.currency, channel = excluded.channel,
                                provider_party_id = excluded.provider_party_id,
                                carrier_party_id = excluded.carrier_party_id,
                                payment_method = excluded.payment_method, payment_class = excluded.payment_class,
                                region = excluded.region, outcome = excluded.outcome, order_date = excluded.order_date,
                                outcome_date = excluded.outcome_date, qty = excluded.qty,
                                delivered_qty = excluded.delivered_qty, sources = excluded.sources,
                                computed_at = excluded.computed_at
                            """)
                    .param("id", Ids.newId()).param("e", entity).param("k", orderKey).param("oid", r.orderId())
                    .param("onum", r.orderNumber()).param("lk", r.lineKey()).param("sku", r.sku())
                    .param("comp", r.component()).param("prov", r.provenance()).param("amt", r.amountMinor())
                    .param("cur", r.currency()).param("ch", r.channel()).param("pp", r.providerPartyId())
                    .param("cp", r.carrierPartyId()).param("pm", r.paymentMethod()).param("pc", r.paymentClass())
                    .param("reg", r.region()).param("out", r.outcome()).param("od", r.orderDate())
                    .param("outd", r.outcomeDate()).param("qty", r.qty()).param("dq", r.deliveredQty())
                    .param("src", json.writeValueAsString(r.sources())).param("now", Timestamp.from(now))
                    .update();
        }
    }
}
