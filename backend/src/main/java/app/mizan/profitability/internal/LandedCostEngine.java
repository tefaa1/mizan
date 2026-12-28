package app.mizan.profitability.internal;

import app.mizan.commerce.LandedCostApplication;
import app.mizan.commerce.LandedCostApplication.LandedCostRow;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.profitability.internal.LandedCostCalculator.Base;
import app.mizan.profitability.internal.LandedCostCalculator.CostLine;
import app.mizan.profitability.internal.LandedCostCalculator.GoodsLine;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code profitability.events-posted} for BillApproved, CreditNoteApproved and BillVoided (docs/spec/r2c.md 5.3):
 * recomputes the bill's consignment from all its approved, not voided bills and enqueues
 * {@code commerce.apply-landed-cost}. Skips are logged ({@code landed_cost.skipped}).
 */
@Service
public class LandedCostEngine {

    static final String APPLY_JOB = "commerce.apply-landed-cost";
    static final Set<String> TRIGGERS = Set.of("BillApproved", "CreditNoteApproved", "BillVoided");
    static final List<String> SNAPSHOT_STATES = MarginStore.SPEND_STATES;
    private static final Logger log = LoggerFactory.getLogger(LandedCostEngine.class);

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final JobQueue jobs;

    LandedCostEngine(JdbcClient jdbc, JsonMapper json, JobQueue jobs) {
        this.jdbc = jdbc;
        this.json = json;
        this.jobs = jobs;
    }

    private record Trigger(UUID eventId, String type, LocalDate documentDate, UUID sourceId, String payload) {
    }

    private record Decided(String consignment, LocalDate on) {
    }

    private record Bill(UUID id, String number, String kind, LocalDate billDate, String currency) {
    }

    @Transactional
    public void eventsPosted(UUID entity, Collection<UUID> eventIds) {
        if (eventIds.isEmpty()) {
            return;
        }
        List<Trigger> triggers = jdbc.sql("""
                        select id, event_type, document_date, source_id, payload::text from ledger.v_business_event
                        where id in (:ids) and event_type in (:types) order by document_date, id
                        """)
                .param("ids", eventIds).param("types", TRIGGERS)
                .query((rs, n) -> new Trigger(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, LocalDate.class), rs.getObject(4, UUID.class), rs.getString(5)))
                .list();
        for (Trigger t : triggers) {
            JsonNode payload = json.readTree(t.payload());
            UUID billId = OrderMarginCalculator.uuid(payload.path("billId"));
            if (billId == null) {
                billId = t.sourceId();
            }
            // the approval or void date, never the bill date of the event: a new cost is not retroactive (r2c 5.3)
            Decided bill = jdbc.sql("""
                            select consignment_ref, coalesce(voided_on, approved_on) as decided_on
                            from payables.v_bill where id = :b and entity_id = :e
                            """)
                    .param("b", billId).param("e", entity)
                    .query((rs, n) -> new Decided(rs.getString(1), rs.getObject(2, LocalDate.class)))
                    .optional().orElse(null);
            if (bill != null && bill.consignment() != null && !bill.consignment().isBlank()) {
                recompute(entity, bill.consignment(), t.eventId(),
                        bill.on() == null ? t.documentDate() : bill.on());
            }
        }
    }

    void recompute(UUID entity, String consignment, UUID triggerEventId, LocalDate effectiveFrom) {
        String functional = jdbc.sql("select functional_currency from legal_entity where id = :e").param("e", entity)
                .query(String.class).single();
        List<Bill> bills = new ArrayList<>();
        for (Bill b : jdbc.sql("""
                        select id, number, kind, bill_date, currency from payables.v_bill
                        where entity_id = :e and consignment_ref = :c and approved_on is not null and voided_on is null
                        order by bill_date, id
                        """)
                .param("e", entity).param("c", consignment)
                .query((rs, n) -> new Bill(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, LocalDate.class), rs.getString(5)))
                .list()) {
            if (functional.equals(b.currency())) {
                bills.add(b);
            } else {
                skipped(consignment, "currency " + b.currency() + " on bill " + b.number());
            }
        }
        List<GoodsLine> goods = new ArrayList<>();
        List<CostLine> costs = new ArrayList<>();
        LocalDate firstGoodsDate = null;
        for (Bill b : bills) {
            var lines = jdbc.sql("""
                            select line_no, sku, quantity, net_minor, cost_component from payables.v_bill_line
                            where bill_id = :b order by line_no
                            """)
                    .param("b", b.id())
                    .query((rs, n) -> new Object[] {rs.getInt(1), rs.getString(2), rs.getBigDecimal(3), rs.getLong(4),
                            rs.getString(5)})
                    .list();
            for (Object[] l : lines) {
                String component = (String) l[4];
                long net = (Long) l[3];
                if ("GOODS".equals(component) && l[1] != null) {
                    if ("CREDIT_NOTE".equals(b.kind())) {
                        skipped(consignment, "credit note " + b.number() + " has a goods line");
                        return;
                    }
                    if (!Set.of("INVOICE", "DEBIT_NOTE").contains(b.kind())) {
                        continue;
                    }
                    BigDecimal qty = (BigDecimal) l[2];
                    if (qty.stripTrailingZeros().scale() > 0) {
                        skipped(consignment, "fractional goods quantity on " + b.number());
                        return;
                    }
                    goods.add(new GoodsLine(b.id(), b.number(), (Integer) l[0], (String) l[1], qty.longValueExact(),
                            net));
                    if (firstGoodsDate == null) {
                        firstGoodsDate = b.billDate();
                    }
                } else if (component != null && LandedCostCalculator.COST_COMPONENTS.contains(component)) {
                    costs.add(new CostLine(b.id(), b.number(), b.kind(), component,
                            "CREDIT_NOTE".equals(b.kind()) ? -net : net));
                }
            }
        }
        if (goods.isEmpty()) {
            return;
        }
        Map<String, Base> bases = new LinkedHashMap<>();
        for (GoodsLine g : goods) {
            if (!bases.containsKey(g.sku())) {
                bases.put(g.sku(), base(entity, g.sku(), consignment, firstGoodsDate));
            }
        }
        var result = LandedCostCalculator.compute(consignment, goods, costs, bases);
        if (result.skipped() != null) {
            skipped(consignment, result.skipped());
            return;
        }
        List<LandedCostRow> rows = result.rows().stream()
                .map(r -> new LandedCostRow(r.sku(), r.newCostMinor(), r.previousCostMinor(), r.previousCostRowId(),
                        r.onHandQty(), r.consignmentQty(), r.landedUnitCostMinor(), json.valueToTree(r.components())))
                .toList();
        jobs.enqueue(APPLY_JOB, new LandedCostApplication(entity, consignment, triggerEventId, effectiveFrom, rows));
    }

    private Base base(UUID entity, String sku, String consignment, LocalDate on) {
        var cost = jdbc.sql("""
                        select h.id, h.unit_cost_minor from commerce.v_product_cost_history h
                        where h.entity_id = :e and h.sku = :s and h.effective_from <= :d
                          and h.consignment_ref is distinct from :c
                        order by h.effective_from desc, h.revision desc limit 1
                        """)
                .param("e", entity).param("s", sku).param("d", on).param("c", consignment)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getLong(2)}).optional();
        if (cost.isEmpty()) {
            return Base.NONE;
        }
        var snapshot = jdbc.sql("""
                        select s.id, s.period_end from intake.v_statement s
                        where s.entity_id = :e and s.kind = 'STOCK_SNAPSHOT' and s.state in (:states)
                          and s.period_end <= :d
                        order by s.period_end desc, s.revision desc, s.id desc limit 1
                        """)
                .param("e", entity).param("states", SNAPSHOT_STATES).param("d", on)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class)})
                .optional();
        long onHand = 0;
        if (snapshot.isPresent()) {
            onHand = jdbc.sql("""
                            select coalesce(sum((l.payload ->> 'qtyOnHand')::numeric), 0)::bigint
                            from intake.v_statement_line l where l.statement_id = :s and l.payload ->> 'sku' = :sku
                            """)
                    .param("s", snapshot.get()[0]).param("sku", sku).query(Long.class).single();
        }
        return new Base((Long) cost.get()[1], (UUID) cost.get()[0], onHand,
                snapshot.map(s -> (UUID) s[0]).orElse(null), snapshot.map(s -> (LocalDate) s[1]).orElse(null));
    }

    private void skipped(String consignment, String reason) {
        log.info("landed_cost.skipped consignment={} reason={}", consignment, reason);
    }
}
