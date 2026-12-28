package app.mizan.commerce.web;

import app.mizan.commerce.Awb;
import app.mizan.commerce.MoneyState;
import app.mizan.commerce.OrderStatus;
import app.mizan.commerce.PaymentMethod;
import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.ShipmentStatus;
import app.mizan.commerce.support.Cursors;
import app.mizan.commerce.sync.History;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.CursorPage;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The read side of the commerce REST endpoints (docs/spec/commerce.md 11): commerce views, plus the ledger, settlement
 * and disputes views for the money journey. Every method runs in one read-only transaction.
 */
@Repository
@Transactional(readOnly = true)
class CommerceReads {

    private final JdbcClient jdbc;
    private final AppClock clock;
    private final JsonMapper json;
    private final Map<String, Boolean> present = new ConcurrentHashMap<>();

    CommerceReads(JdbcClient jdbc, AppClock clock, JsonMapper json) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.json = json;
    }

    // ------------------------------------------------------------------------------------------------- orders (11.1)

    record OrderFilter(OrderStatus status, PaymentMethod paymentMethod, String channel, Boolean referenceOnly,
            LocalDate from, LocalDate to, String q) {
    }

    CursorPage<OrderSummary> orders(UUID entityId, String cursor, int limit, OrderFilter f) {
        StringBuilder sql = new StringBuilder("""
                select o.id, o.order_number, o.external_id, o.channel, o.ordered_at, o.ordered_on, o.payment_method,
                       o.status, o.reference_only, o.currency, o.total_minor, o.customer_label, o.governorate, o.city,
                       f.id as f_id, f.awb as f_awb, f.kind as f_kind, f.status as f_status,
                       f.money_state as f_money_state,
                       (select count(*) from commerce.v_shipment s where s.order_id = o.id) as shipment_count
                from commerce.v_order o
                left join lateral (select s.id, s.awb, s.kind, s.status, s.money_state from commerce.v_shipment s
                                   where s.order_id = o.id and s.kind = 'FORWARD' order by s.id desc limit 1) f on true
                where o.entity_id = :entity
                """);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("entity", entityId);
        if (f.status() != null) {
            sql.append(" and o.status = :status");
            params.put("status", f.status().name());
        }
        if (f.paymentMethod() != null) {
            sql.append(" and o.payment_method = :pm");
            params.put("pm", f.paymentMethod().name());
        }
        if (f.channel() != null) {
            sql.append(" and o.channel = :channel");
            params.put("channel", f.channel());
        }
        if (f.referenceOnly() != null) {
            sql.append(" and o.reference_only = :ro");
            params.put("ro", f.referenceOnly());
        }
        if (f.from() != null) {
            sql.append(" and o.ordered_on >= :from");
            params.put("from", f.from());
        }
        if (f.to() != null) {
            sql.append(" and o.ordered_on <= :to");
            params.put("to", f.to());
        }
        if (f.q() != null && !f.q().isBlank()) {
            String qn = Awb.normalize(f.q());
            sql.append(" and (o.external_id = :q");
            params.put("q", f.q().strip());
            if (qn != null) {
                sql.append(" or o.order_number_normalized = :qn or exists (select 1 from commerce.v_shipment s"
                        + " where s.order_id = o.id and s.awb_normalized = :qn)");
                params.put("qn", qn);
            }
            sql.append(")");
        }
        if (cursor != null && !cursor.isEmpty()) {
            Cursors.OrderPosition pos = Cursors.parseOrder(cursor);
            sql.append(" and (o.ordered_at, o.id) < (:cursorAt, :cursorId)");
            params.put("cursorAt", Timestamp.from(pos.orderedAt()));
            params.put("cursorId", pos.id());
        }
        sql.append(" order by o.ordered_at desc, o.id desc limit :limit");
        params.put("limit", limit + 1);
        List<OrderSummary> rows = jdbc.sql(sql.toString()).params(params).query((rs, n) -> new OrderSummary(
                rs.getObject("id", UUID.class), rs.getString("order_number"), rs.getString("external_id"),
                rs.getString("channel"), instant(rs, "ordered_at"), rs.getObject("ordered_on", LocalDate.class),
                PaymentMethod.valueOf(rs.getString("payment_method")), OrderStatus.valueOf(rs.getString("status")),
                rs.getBoolean("reference_only"), rs.getString("currency"), rs.getLong("total_minor"),
                rs.getString("customer_label"), rs.getString("governorate"), rs.getString("city"),
                rs.getInt("shipment_count"),
                rs.getObject("f_id") == null ? null : new ShipmentRef(rs.getObject("f_id", UUID.class),
                        rs.getString("f_awb"), ShipmentKind.valueOf(rs.getString("f_kind")),
                        ShipmentStatus.valueOf(rs.getString("f_status")),
                        MoneyState.valueOf(rs.getString("f_money_state"))))).list();
        if (rows.size() > limit) {
            List<OrderSummary> page = rows.subList(0, limit);
            OrderSummary last = page.getLast();
            return CursorPage.of(List.copyOf(page), Cursors.order(last.orderedAt(), last.id()));
        }
        return CursorPage.last(rows);
    }

    // ------------------------------------------------------------------------------------------------- order (11.2)

    Optional<OrderDetail> order(UUID entityId, UUID id) {
        return jdbc.sql("""
                        select o.*, b.tags, b.note, b.version
                        from commerce.v_order o
                        join commerce.sales_order b on b.id = o.id
                        where o.id = :id and o.entity_id = :entity
                        """)
                .param("id", id).param("entity", entityId)
                .query((rs, n) -> new OrderDetail(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                        rs.getString("order_number"), rs.getString("external_id"), rs.getString("channel"),
                        rs.getString("source"), instant(rs, "ordered_at"), rs.getObject("ordered_on", LocalDate.class),
                        PaymentMethod.valueOf(rs.getString("payment_method")),
                        OrderStatus.valueOf(rs.getString("status")), rs.getBoolean("reference_only"),
                        rs.getString("currency"), rs.getLong("subtotal_minor"), rs.getLong("discount_minor"),
                        rs.getLong("shipping_gross_minor"), rs.getLong("shipping_vat_minor"), rs.getLong("tax_minor"),
                        rs.getLong("total_minor"), rs.getString("customer_label"), rs.getString("governorate"),
                        rs.getString("city"), textArray(rs.getArray("tags")), rs.getString("note"),
                        instant(rs, "cancelled_at"), rs.getString("cancel_reason"), List.of(), List.of(),
                        rs.getInt("version")))
                .optional()
                .map(o -> new OrderDetail(o.id(), o.entityId(), o.orderNumber(), o.externalId(), o.channel(),
                        o.source(), o.orderedAt(), o.orderedOn(), o.paymentMethod(), o.status(), o.referenceOnly(),
                        o.currency(), o.subtotalMinor(), o.discountMinor(), o.shippingGrossMinor(),
                        o.shippingVatMinor(), o.taxMinor(), o.totalMinor(), o.customerLabel(), o.governorate(),
                        o.city(), o.tags(), o.note(), o.cancelledAt(), o.cancelReason(), orderLines(id),
                        shipmentsOfOrder(entityId, id), o.version()));
    }

    private List<OrderLineDto> orderLines(UUID orderId) {
        return jdbc.sql("select * from commerce.v_order_line where order_id = :id order by line_no")
                .param("id", orderId)
                .query((rs, n) -> new OrderLineDto(rs.getObject("id", UUID.class), rs.getInt("line_no"),
                        rs.getString("sku"), rs.getObject("product_id", UUID.class), rs.getString("title"),
                        rs.getInt("qty"), rs.getLong("unit_price_minor"), rs.getLong("discount_minor"),
                        rs.getLong("gross_minor"), rs.getLong("net_minor"), rs.getLong("vat_minor"),
                        rs.getString("tax_code"), rs.getInt("vat_rate_bp"), rs.getInt("shipped_qty"),
                        rs.getInt("delivered_qty"), rs.getInt("returned_qty")))
                .list();
    }

    private List<ShipmentSummary> shipmentsOfOrder(UUID entityId, UUID orderId) {
        return jdbc.sql("select * from commerce.v_shipment where entity_id = :entity and order_id = :id order by id")
                .param("entity", entityId).param("id", orderId)
                .query((rs, n) -> shipment(rs)).list();
    }

    // ---------------------------------------------------------------------------------------------- shipments (11.3)

    record ShipmentFilter(ShipmentKind kind, ShipmentStatus status, MoneyState moneyState, UUID providerPartyId,
            UUID carrierPartyId, UUID orderId, Boolean referenceOnly, LocalDate from, LocalDate to, String q,
            String awb) {
    }

    CursorPage<ShipmentSummary> shipments(UUID entityId, String cursor, int limit, ShipmentFilter f) {
        StringBuilder sql = new StringBuilder("select * from commerce.v_shipment s where s.entity_id = :entity");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("entity", entityId);
        if (f.kind() != null) {
            sql.append(" and s.kind = :kind");
            params.put("kind", f.kind().name());
        }
        if (f.status() != null) {
            sql.append(" and s.status = :status");
            params.put("status", f.status().name());
        }
        if (f.moneyState() != null) {
            sql.append(" and s.money_state = :ms");
            params.put("ms", f.moneyState().name());
        }
        if (f.providerPartyId() != null) {
            sql.append(" and s.provider_party_id = :provider");
            params.put("provider", f.providerPartyId());
        }
        if (f.carrierPartyId() != null) {
            sql.append(" and s.carrier_party_id = :carrier");
            params.put("carrier", f.carrierPartyId());
        }
        if (f.orderId() != null) {
            sql.append(" and s.order_id = :orderId");
            params.put("orderId", f.orderId());
        }
        if (f.referenceOnly() != null) {
            sql.append(" and s.reference_only = :ro");
            params.put("ro", f.referenceOnly());
        }
        if (f.from() != null) {
            sql.append(" and s.picked_up_on >= :from");
            params.put("from", f.from());
        }
        if (f.to() != null) {
            sql.append(" and s.picked_up_on <= :to");
            params.put("to", f.to());
        }
        if (f.q() != null && !f.q().isBlank()) {
            String qn = Awb.normalize(f.q());
            sql.append(qn == null ? " and false" : " and (s.awb_normalized = :qn or s.order_number_normalized = :qn)");
            params.put("qn", qn);
        }
        if (f.awb() != null && !f.awb().isBlank()) {
            String an = Awb.normalize(f.awb());
            sql.append(an == null ? " and false" : " and s.awb_normalized = :awbn");
            params.put("awbn", an);
        }
        if (cursor != null && !cursor.isEmpty()) {
            sql.append(" and s.id < :cursorId");
            params.put("cursorId", Cursors.parseShipment(cursor));
        }
        sql.append(" order by s.id desc limit :limit");
        params.put("limit", limit + 1);
        List<ShipmentSummary> rows = jdbc.sql(sql.toString()).params(params).query((rs, n) -> shipment(rs)).list();
        if (rows.size() > limit) {
            List<ShipmentSummary> page = rows.subList(0, limit);
            return CursorPage.of(List.copyOf(page), Cursors.shipment(page.getLast().id()));
        }
        return CursorPage.last(rows);
    }

    private static ShipmentSummary shipment(ResultSet rs) throws SQLException {
        return new ShipmentSummary(rs.getObject("id", UUID.class), rs.getString("awb"),
                ShipmentKind.valueOf(rs.getString("kind")), ShipmentStatus.valueOf(rs.getString("status")),
                MoneyState.valueOf(rs.getString("money_state")), rs.getObject("order_id", UUID.class),
                rs.getString("order_number"), rs.getObject("provider_party_id", UUID.class),
                rs.getString("provider_code"), rs.getObject("carrier_party_id", UUID.class),
                rs.getString("carrier_code"), rs.getString("currency"), longOrNull(rs, "expected_cod_minor"),
                longOrNull(rs, "final_cod_minor"), longOrNull(rs, "cod_due_minor"),
                rs.getObject("picked_up_on", LocalDate.class), rs.getObject("out_for_delivery_on", LocalDate.class),
                rs.getObject("delivered_on", LocalDate.class), rs.getObject("returned_on", LocalDate.class),
                rs.getString("zone"), rs.getBoolean("reference_only"),
                rs.getObject("related_shipment_id", UUID.class));
    }

    // ------------------------------------------------------------------------------------------ money journey (11.4)

    private record ShipmentExtra(ShipmentSummary summary, String openItemKey, Long initialCodMinor,
            Long refusalFeeMinor, String returnReason, String eventType, String eventKey, LocalDate lostOn,
            LocalDate orderedOn) {
    }

    Optional<MoneyJourney> moneyJourney(UUID entityId, UUID id) {
        Optional<ShipmentExtra> found = jdbc.sql("""
                        select s.*, o.ordered_on as o_ordered_on
                        from commerce.v_shipment s join commerce.v_order o on o.id = s.order_id
                        where s.id = :id and s.entity_id = :entity
                        """)
                .param("id", id).param("entity", entityId)
                .query((rs, n) -> new ShipmentExtra(shipment(rs), rs.getString("open_item_key"),
                        longOrNull(rs, "initial_cod_minor"), longOrNull(rs, "refusal_fee_minor"),
                        rs.getString("return_reason"), rs.getString("business_event_type"),
                        rs.getString("business_event_key"), rs.getObject("lost_on", LocalDate.class),
                        rs.getObject("o_ordered_on", LocalDate.class)))
                .optional();
        if (found.isEmpty()) {
            return Optional.empty();
        }
        ShipmentExtra s = found.get();
        ShipmentSummary sh = s.summary();
        MoneyJourney.OrderRef order = jdbc.sql("select * from commerce.v_order where id = :id")
                .param("id", sh.orderId())
                .query((rs, n) -> new MoneyJourney.OrderRef(rs.getObject("id", UUID.class),
                        rs.getString("order_number"), rs.getObject("ordered_on", LocalDate.class),
                        PaymentMethod.valueOf(rs.getString("payment_method")), rs.getLong("total_minor"),
                        rs.getString("currency"), rs.getBoolean("reference_only")))
                .single();
        List<MoneyJourney.ShipmentLineDto> lines = jdbc.sql(
                        "select * from commerce.v_shipment_line where shipment_id = :id order by line_no")
                .param("id", id)
                .query((rs, n) -> new MoneyJourney.ShipmentLineDto(rs.getObject("id", UUID.class),
                        rs.getInt("line_no"), rs.getString("direction"), rs.getObject("order_line_id", UUID.class),
                        rs.getString("sku"), rs.getInt("qty"), intOrNull(rs, "delivered_qty"),
                        rs.getLong("gross_minor"), rs.getLong("concession_minor"),
                        longOrNull(rs, "delivered_gross_minor"), longOrNull(rs, "delivered_net_minor"),
                        longOrNull(rs, "delivered_vat_minor"), rs.getString("tax_code"),
                        longOrNull(rs, "unit_cost_minor"), longOrNull(rs, "cost_minor")))
                .list();
        List<MoneyJourney.CodChangeDto> codChanges = jdbc.sql(
                        "select * from commerce.v_cod_change where shipment_id = :id order by seq")
                .param("id", id)
                .query((rs, n) -> new MoneyJourney.CodChangeDto(rs.getInt("seq"), rs.getString("source"),
                        rs.getLong("old_minor"), rs.getLong("new_minor"), instant(rs, "changed_at"),
                        rs.getBoolean("before_out_for_delivery"), rs.getString("reason")))
                .list();
        String history = jdbc.sql("select status_history::text from commerce.shipment where id = :id")
                .param("id", id).query(String.class).single();
        List<MoneyJourney.StatusEventDto> timeline = new ArrayList<>();
        for (History.StatusEntry e : History.statusFrom(json.readTree(history))) {
            ShipmentStatus status;
            try {
                status = ShipmentStatus.valueOf(e.status());
            } catch (IllegalArgumentException ex) {
                continue;
            }
            timeline.add(new MoneyJourney.StatusEventDto(e.seq(), status, e.occurredAt(), e.codAmountMinor(),
                    e.applied()));
        }
        String key = s.openItemKey();
        MoneyJourney.BusinessEventRef event = businessEvent(entityId, s.eventType(), s.eventKey());
        List<MoneyJourney.JournalRef> journals = journals(entityId, key);
        List<MoneyJourney.OpenItemRef> openItems = openItems(entityId, key);
        List<MoneyJourney.SettlementRef> settlements = settlements(entityId, id);
        List<MoneyJourney.ExceptionRef> exceptions = exceptions(entityId, id);
        List<MoneyJourney.JourneyStep> steps = JourneySteps.build(sh, order, s.lostOn(), event, journals, openItems,
                settlements, exceptions, remitClearing(entityId, openItems));
        List<MoneyJourney.JourneyHop> hops = hops(entityId, sh, key);
        return Optional.of(new MoneyJourney(sh, order, key, s.initialCodMinor(), s.refusalFeeMinor(),
                s.returnReason(), steps, hops, lines, codChanges, timeline, event, journals, openItems, settlements,
                exceptions));
    }

    private boolean exists(String view) {
        return present.computeIfAbsent(view, v -> Boolean.TRUE.equals(jdbc.sql("select to_regclass(:v) is not null")
                .param("v", v).query(Boolean.class).single()));
    }

    private MoneyJourney.BusinessEventRef businessEvent(UUID entityId, String type, String key) {
        if (type == null || key == null) {
            return null;
        }
        if (!exists("ledger.v_business_event")) {
            return new MoneyJourney.BusinessEventRef(type, key, "NOT_SUBMITTED", null, null, null, null, null);
        }
        String journalJoin = exists("ledger.v_journal")
                ? "left join ledger.v_journal j on j.id = e.journal_id" : "left join (select null::uuid as id,"
                + " null::text as number) j on false";
        return jdbc.sql("select e.id, e.status, e.journal_id, e.document_date, e.last_error, j.number"
                        + " from ledger.v_business_event e " + journalJoin
                        + " where e.entity_id = :entity and e.event_key = :key")
                .param("entity", entityId).param("key", key)
                .query((rs, n) -> new MoneyJourney.BusinessEventRef(type, key, rs.getString("status"),
                        rs.getObject("id", UUID.class), rs.getObject("journal_id", UUID.class),
                        rs.getString("number"), rs.getObject("document_date", LocalDate.class),
                        rs.getString("last_error")))
                .optional()
                .orElseGet(() -> new MoneyJourney.BusinessEventRef(type, key, "NOT_SUBMITTED", null, null, null, null,
                        null));
    }

    private List<MoneyJourney.JournalRef> journals(UUID entityId, String key) {
        if (!exists("ledger.v_posting") || !exists("ledger.v_journal")) {
            return List.of();
        }
        return jdbc.sql("""
                        select j.id, j.number, j.document_date, j.source_module, j.source_type, j.description, j.late,
                               j.reversed_by_journal_id is not null as reversed,
                               sum(p.functional_amount_minor) as item_amount
                        from ledger.v_posting p
                        join ledger.v_journal j on j.id = p.journal_id
                        where p.entity_id = :entity and p.open_item_key = :key
                        group by j.id, j.number, j.document_date, j.source_module, j.source_type, j.description, j.late,
                                 j.reversed_by_journal_id
                        order by j.document_date, j.number nulls last, j.id
                        """)
                .param("entity", entityId).param("key", key)
                .query((rs, n) -> new MoneyJourney.JournalRef(rs.getObject("id", UUID.class), rs.getString("number"),
                        rs.getObject("document_date", LocalDate.class), rs.getString("source_module"),
                        rs.getString("source_type"), rs.getString("description"), rs.getLong("item_amount"),
                        rs.getBoolean("late"), rs.getBoolean("reversed")))
                .list();
    }

    private List<MoneyJourney.OpenItemRef> openItems(UUID entityId, String key) {
        if (!exists("ledger.v_open_item") || !exists("ledger.v_posting")) {
            return List.of();
        }
        return jdbc.sql("""
                        select i.* from ledger.v_open_item i
                        where i.entity_id = :entity
                          and (i.item_key = :key
                               or (i.key_prefix = 'REMIT' and exists (
                                   select 1 from ledger.v_posting p
                                   join ledger.v_posting rp on rp.journal_id = p.journal_id
                                   where p.entity_id = :entity and p.open_item_key = :key
                                     and p.functional_amount_minor < 0 and rp.open_item_key = i.item_key)))
                        order by case when i.item_key = :key then 0 else 1 end, i.opened_on, i.item_key
                        """)
                .param("entity", entityId).param("key", key)
                .query((rs, n) -> new MoneyJourney.OpenItemRef(rs.getString("item_key"), rs.getString("account_code"),
                        rs.getString("side"), rs.getLong("balance_minor"), rs.getLong("original_minor"),
                        rs.getString("currency"), rs.getObject("opened_on", LocalDate.class),
                        rs.getObject("last_movement_on", LocalDate.class), rs.getObject("closed_on", LocalDate.class),
                        rs.getObject("id", UUID.class)))
                .list();
    }

    /**
     * The hops of r2c 7.6, followed through open-item keys: DELIVERY (the journal that opened the shipment's key),
     * then WALLET_CREDIT and PAYOUT for a platform wallet or STATEMENT for a courier; for a prepaid order CAPTURE,
     * REFUND and PAYOUT; the last one is always BANK. The wallet credit shows the credit's own date (the statement
     * line's), the other hops their journal's document date.
     */
    private List<MoneyJourney.JourneyHop> hops(UUID entityId, ShipmentSummary sh, String key) {
        if (!exists("ledger.v_posting") || !exists("ledger.v_journal") || sh.referenceOnly()) {
            return List.of();
        }
        List<MoneyJourney.JourneyHop> hops = new ArrayList<>();
        Optional<Touch> delivery = touch(entityId, key, true, null, null);
        String payoutKey = null;
        if (delivery.isPresent()) {
            hops.add(delivery.get().hop("DELIVERY", sh.awb()));
            Optional<Touch> credit = touch(entityId, key, false, "settlement", null);
            // a wallet statement that pays out everything it credits leaves no WALLET line on its journal
            boolean wallet = walletProvider(sh.providerPartyId()) || credit.isPresent()
                    && keyOnJournal(entityId, credit.get().journalId(), "WALLET", true).isPresent();
            if (credit.isEmpty()) {
                hops.add(MoneyJourney.JourneyHop.pending(wallet ? "WALLET_CREDIT" : "STATEMENT"));
            } else {
                Touch c = credit.get();
                LocalDate creditedOn = wallet ? creditDate(entityId, sh.id()).orElse(c.on()) : c.on();
                hops.add(new MoneyJourney.JourneyHop(wallet ? "WALLET_CREDIT" : "STATEMENT",
                        MoneyJourney.HopState.DONE, creditedOn, Math.abs(c.amountMinor()), key, c.journalId(),
                        c.number(), null));
                payoutKey = wallet ? nextPayout(entityId, sh.providerPartyId(), creditedOn).orElse(null)
                        : keyOnJournal(entityId, c.journalId(), "REMIT", true).orElse(null);
            }
            if (wallet) {
                hops.add(opened(entityId, "PAYOUT", payoutKey));
            }
        } else {
            List<String> captures = jdbc.sql("""
                            select 'PSPTX:' || (e ->> 'providerCode') || ':' || (e ->> 'transactionRef')
                            from commerce.sales_order o, jsonb_array_elements(o.payments) e
                            where o.id = :order and e ->> 'kind' = 'CAPTURE'
                            """).param("order", sh.orderId()).query(String.class).list();
            if (captures.isEmpty()) {
                return List.of();
            }
            String capture = captures.getFirst();
            hops.add(touch(entityId, capture, true, null, null).map(t -> t.hop("CAPTURE", capture))
                    .orElse(MoneyJourney.JourneyHop.pending("CAPTURE")));
            payoutKey = touch(entityId, capture, false, "settlement", null)
                    .flatMap(t -> keyOnJournal(entityId, t.journalId(), "PAYOUT", true)).orElse(null);
            hops.add(opened(entityId, "PAYOUT", payoutKey));
        }
        String banked = payoutKey;
        hops.add(banked == null ? MoneyJourney.JourneyHop.pending("BANK")
                : touch(entityId, banked, false, null, null).map(t -> t.hop("BANK", banked))
                .orElse(MoneyJourney.JourneyHop.pending("BANK")));
        return hops;
    }

    /** One journal's net movement of an open-item key. */
    private record Touch(UUID journalId, String number, LocalDate on, long amountMinor, String key) {

        MoneyJourney.JourneyHop hop(String kind, String reference) {
            return new MoneyJourney.JourneyHop(kind, MoneyJourney.HopState.DONE, on, Math.abs(amountMinor), key,
                    journalId, number, reference);
        }
    }

    private MoneyJourney.JourneyHop opened(UUID entityId, String kind, String key) {
        return key == null ? MoneyJourney.JourneyHop.pending(kind)
                : touch(entityId, key, true, null, null).map(t -> t.hop(kind, key))
                .orElse(MoneyJourney.JourneyHop.pending(kind));
    }

    /** The first live journal that debits (or credits) the key. */
    private Optional<Touch> touch(UUID entityId, String key, boolean debit, String module, UUID except) {
        return jdbc.sql("""
                        select j.id, j.number, j.document_date, sum(p.functional_amount_minor) as amount
                        from ledger.v_posting p join ledger.v_journal j on j.id = p.journal_id
                        where p.entity_id = :entity and p.open_item_key = :key and j.reversed_by_journal_id is null
                          and (cast(:module as text) is null or j.source_module = :module)
                        group by j.id, j.number, j.document_date
                        having sum(p.functional_amount_minor) * :sign > 0
                        order by j.document_date, j.number nulls last limit 1
                        """)
                .param("entity", entityId).param("key", key).param("module", module).param("sign", debit ? 1 : -1)
                .query((rs, n) -> new Touch(rs.getObject("id", UUID.class), rs.getString("number"),
                        rs.getObject("document_date", LocalDate.class), rs.getLong("amount"), key))
                .optional();
    }

    private Optional<String> keyOnJournal(UUID entityId, UUID journalId, String prefix, boolean debit) {
        return jdbc.sql("""
                        select open_item_key from ledger.v_posting
                        where entity_id = :entity and journal_id = :journal and open_item_key like :prefix
                        group by open_item_key having bool_or(functional_amount_minor * :sign > 0)
                        order by 1 limit 1
                        """)
                .param("entity", entityId).param("journal", journalId).param("prefix", prefix + ":%")
                .param("sign", debit ? 1 : -1).query(String.class).optional();
    }

    private boolean walletProvider(UUID providerPartyId) {
        return providerPartyId != null && exists("settlement.v_contract_schedule") && jdbc.sql("""
                        select count(*) from settlement.v_contract_schedule
                        where provider_party_id = :p and provider_kind = 'PLATFORM_WALLET'
                        """).param("p", providerPartyId).query(Long.class).single() > 0;
    }

    private Optional<LocalDate> creditDate(UUID entityId, UUID shipmentId) {
        return jdbc.sql("""
                        select l.txn_date from settlement.v_settlement_line s
                        join intake.v_statement_line l on l.id = s.statement_line_id
                        where s.entity_id = :entity and s.shipment_id = :shipment and l.line_type = 'COD_CREDIT'
                          and s.superseded_by_statement_id is null
                        order by l.txn_date limit 1
                        """)
                .param("entity", entityId).param("shipment", shipmentId).query(LocalDate.class).optional();
    }

    /** The first payout of the provider dated on or after the credit (pooled wallet, r2c 7.6). */
    private Optional<String> nextPayout(UUID entityId, UUID providerPartyId, LocalDate creditedOn) {
        return jdbc.sql("""
                        select p.open_item_key from ledger.v_posting p
                        join ledger.v_journal j on j.id = p.journal_id
                        where p.entity_id = :entity and p.functional_amount_minor > 0
                          and j.reversed_by_journal_id is null and j.document_date >= :on
                          and p.open_item_key like 'PAYOUT:' || (select code from party where id = :provider) || ':%'
                        order by j.document_date, p.open_item_key limit 1
                        """)
                .param("entity", entityId).param("on", creditedOn).param("provider", providerPartyId)
                .query(String.class).optional();
    }

    /** The number of the latest journal on each REMIT item (its bank clearing once the item is closed). */
    private Map<String, String> remitClearing(UUID entityId, List<MoneyJourney.OpenItemRef> items) {
        Map<String, String> result = new LinkedHashMap<>();
        if (!exists("ledger.v_journal")) {
            return result;
        }
        for (MoneyJourney.OpenItemRef item : items) {
            if (!item.itemKey().startsWith("REMIT:") || item.closedOn() == null) {
                continue;
            }
            jdbc.sql("""
                            select coalesce(j.number, j.description) from ledger.v_posting p
                            join ledger.v_journal j on j.id = p.journal_id
                            where p.entity_id = :entity and p.open_item_key = :key
                            order by j.document_date desc, j.created_at desc limit 1
                            """)
                    .param("entity", entityId).param("key", item.itemKey())
                    .query(String.class).optional()
                    .ifPresent(ref -> result.put(item.itemKey(), ref));
        }
        return result;
    }

    private List<MoneyJourney.SettlementRef> settlements(UUID entityId, UUID shipmentId) {
        if (!exists("settlement.v_settlement_line")) {
            return List.of();
        }
        return jdbc.sql("""
                        select l.id, l.statement_id, l.statement_key, l.status, l.match_method, l.cod_collected_minor,
                               l.expected_cod_minor, l.variance_minor, l.exception_types
                        from settlement.v_settlement_line l
                        where l.entity_id = :entity and l.shipment_id = :id
                        order by l.statement_date, l.line_no
                        """)
                .param("entity", entityId).param("id", shipmentId)
                .query((rs, n) -> new MoneyJourney.SettlementRef(rs.getObject("id", UUID.class),
                        rs.getObject("statement_id", UUID.class), rs.getString("statement_key"),
                        rs.getString("status"), rs.getString("match_method"), longOrNull(rs, "cod_collected_minor"),
                        longOrNull(rs, "expected_cod_minor"), longOrNull(rs, "variance_minor"),
                        textArray(rs.getArray("exception_types"))))
                .list();
    }

    private List<MoneyJourney.ExceptionRef> exceptions(UUID entityId, UUID shipmentId) {
        if (!exists("disputes.v_exception")) {
            return List.of();
        }
        return jdbc.sql("""
                        select e.id, e.type, e.state, e.exposure_minor, e.claimable_minor, e.recovered_minor,
                               e.written_off_minor, e.trigger_date, e.deadline_date, e.claim_id
                        from disputes.v_exception e
                        where e.entity_id = :entity and e.shipment_id = :id
                        order by e.trigger_date, e.id
                        """)
                .param("entity", entityId).param("id", shipmentId)
                .query((rs, n) -> new MoneyJourney.ExceptionRef(rs.getObject("id", UUID.class), rs.getString("type"),
                        rs.getString("state"), rs.getLong("exposure_minor"), rs.getLong("claimable_minor"),
                        rs.getLong("recovered_minor"), rs.getLong("written_off_minor"),
                        rs.getObject("trigger_date", LocalDate.class), rs.getObject("deadline_date", LocalDate.class),
                        rs.getObject("claim_id", UUID.class)))
                .list();
    }

    // ----------------------------------------------------------------------------------------------- products (11.5)

    PageResponse<ProductDto> products(UUID entityId, String q, String category, Boolean active,
            boolean costs, String costSource, int page, int size) {
        StringBuilder where = new StringBuilder(" where true");
        Map<String, Object> params = new LinkedHashMap<>();
        if (q != null && !q.isBlank()) {
            where.append(" and (p.sku ilike :q or p.name_en ilike :q or p.name_ar ilike :q)");
            params.put("q", "%" + q.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        if (category != null) {
            where.append(" and p.category = :category");
            params.put("category", category);
        }
        if (active != null) {
            where.append(" and p.active = :active");
            params.put("active", active);
        }
        if (costSource != null) {
            where.append(" and exists (select 1 from commerce.v_product_cost_history h where h.product_id = p.id"
                    + " and h.entity_id = :entity and h.source = :costSource)");
            params.put("costSource", costSource);
            params.put("entity", entityId);
        }
        long total = jdbc.sql("select count(*) from commerce.v_product p" + where).params(params)
                .query(Long.class).single();
        Map<String, Object> all = new LinkedHashMap<>(params);
        all.put("entity", entityId);
        all.put("today", clock.today());
        all.put("offset", PageResponse.offset(page, size));
        all.put("size", size);
        List<ProductDto> items = jdbc.sql("""
                        select p.*, c.unit_cost_minor, c.currency as cost_currency,
                               c.effective_from as cost_effective_from
                        from commerce.v_product p
                        left join commerce.v_product_cost c on c.product_id = p.id and c.entity_id = :entity
                             and c.effective_from <= :today and (c.effective_to is null or c.effective_to >= :today)
                        """ + where + " order by p.sku offset :offset limit :size")
                .params(all)
                .query((rs, n) -> new ProductDto(rs.getObject("id", UUID.class), rs.getString("sku"),
                        rs.getString("name_en"), rs.getString("name_ar"), rs.getString("category"),
                        intOrNull(rs, "grams"), rs.getString("tax_code"), longOrNull(rs, "list_price_minor"),
                        rs.getString("currency"), rs.getBoolean("active"), longOrNull(rs, "unit_cost_minor"),
                        rs.getString("cost_currency"), rs.getObject("cost_effective_from", LocalDate.class), null))
                .list();
        if (costs && !items.isEmpty()) {
            items = withCosts(entityId, items);
        }
        return PageResponse.of(items, page, size, total);
    }

    /** {@code include=costs} (r2c 6.3): every cost revision of the page's products, oldest first. */
    private List<ProductDto> withCosts(UUID entityId, List<ProductDto> items) {
        Map<UUID, List<ProductDto.CostEntry>> history = new LinkedHashMap<>();
        items.forEach(p -> history.put(p.id(), new ArrayList<>()));
        jdbc.sql("""
                        select product_id, effective_from, revision, unit_cost_minor, source, consignment_ref,
                               components::text as components
                        from commerce.v_product_cost_history
                        where entity_id = :entity and product_id in (:products)
                        order by effective_from, revision
                        """)
                .param("entity", entityId).param("products", history.keySet())
                .query(rs -> {
                    String components = rs.getString("components");
                    history.get(rs.getObject("product_id", UUID.class)).add(new ProductDto.CostEntry(
                            rs.getObject("effective_from", LocalDate.class), rs.getInt("revision"),
                            rs.getLong("unit_cost_minor"), rs.getString("source"), rs.getString("consignment_ref"),
                            components == null ? null : json.readTree(components)));
                });
        return items.stream().map(p -> new ProductDto(p.id(), p.sku(), p.nameEn(), p.nameAr(), p.category(), p.grams(),
                p.taxCode(), p.listPriceMinor(), p.listPriceCurrency(), p.active(), p.unitCostMinor(),
                p.costCurrency(), p.costEffectiveFrom(), history.get(p.id()))).toList();
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    static DomainException orderNotFound() {
        return new DomainException("order_not_found", "No such order in this legal entity.", HttpStatus.NOT_FOUND);
    }

    static DomainException shipmentNotFound() {
        return new DomainException("shipment_not_found", "No such shipment in this legal entity.",
                HttpStatus.NOT_FOUND);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private static Long longOrNull(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column);
        return rs.wasNull() ? null : v;
    }

    private static Integer intOrNull(ResultSet rs, String column) throws SQLException {
        int v = rs.getInt(column);
        return rs.wasNull() ? null : v;
    }

    private static List<String> textArray(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        return Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
    }
}
