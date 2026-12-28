package app.mizan.disputes.internal;

import app.mizan.disputes.ExceptionDraft;
import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.internal.Rows.ExceptionRow;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The four detectors of {@code disputes.detect} (docs/spec/disputes.md 9.11), each in its own transaction per entity:
 * DELIVERED_NOT_REMITTED, LOST_PARCEL, expiry (with the write-off proposal) and claim escalation.
 */
@Component
class Detectors {

    /** Business days after pick-up without a delivery or return before a parcel counts as lost (O-8). */
    static final int LOST_AFTER_BD = 15;

    /** What one detect run did. */
    record Result(int raised, int expired, int writeOffsProposed, int escalated) {

        Result plus(Result other) {
            return new Result(raised + other.raised, expired + other.expired,
                    writeOffsProposed + other.writeOffsProposed, escalated + other.escalated);
        }
    }

    private final DisputesStore store;
    private final Support support;
    private final ExceptionsService exceptions;
    private final ClaimsService claims;
    private final TransactionTemplate transactions;

    Detectors(DisputesStore store, Support support, ExceptionsService exceptions, ClaimsService claims,
            TransactionTemplate transactions) {
        this.store = store;
        this.support = support;
        this.exceptions = exceptions;
        this.claims = claims;
        this.transactions = transactions;
    }

    /** Runs every detector for every entity in scope. */
    Result detect(LocalDate asOf) {
        List<UUID> entities = transactions.execute(status -> store.jdbc()
                .sql("select id from legal_entity where id = any(:ids) order by id")
                .param("ids", app.mizan.platform.tenancy.EntityScope.current().toArray(UUID[]::new))
                .query(UUID.class).list());
        Result total = new Result(0, 0, 0, 0);
        for (UUID entityId : entities == null ? List.<UUID>of() : entities) {
            int dnr = inTx(() -> raise(deliveredNotRemitted(entityId, asOf)));
            int lost = inTx(() -> raise(lostParcels(entityId, asOf)));
            Result expiry = transactions.execute(status -> expire(entityId, asOf));
            int escalated = inTx(() -> claims.escalate(asOf, entityId));
            total = total.plus(new Result(dnr + lost, expiry.expired(), expiry.writeOffsProposed(), escalated));
        }
        return total;
    }

    private int inTx(java.util.function.IntSupplier work) {
        Integer result = transactions.execute(status -> work.getAsInt());
        return result == null ? 0 : result;
    }

    private int raise(List<ExceptionDraft> drafts) {
        return exceptions.raise(drafts).raised().size();
    }

    // --- 1. DELIVERED_NOT_REMITTED --------------------------------------------------------------------------------------

    List<ExceptionDraft> deliveredNotRemitted(UUID entityId, LocalDate asOf) {
        // items and lags are materialized and the shipment is found by its indexed AWB: with row security the planner
        // expects one row everywhere and would otherwise aggregate the lags again for every open item
        return store.jdbc().sql("""
                        with items as materialized (
                            select i.*, substr(i.item_key, length('SHIPMENT:') + 1) as awb_normalized
                            from ledger.v_open_item i
                            where i.entity_id = :entityId
                              and i.account_system_key = 'CASH_AT_COURIER'
                              and i.key_prefix = 'SHIPMENT'
                              and i.balance_minor > 0
                              and i.closed_on is null),
                             lags as materialized (
                            select distinct on (l.provider_party_id) l.provider_party_id,
                                   coalesce(l.threshold_bd, l.expected_lag_bd + coalesce(l.grace_bd, 0)) as threshold
                            from settlement.v_provider_lag l
                            where l.entity_id = :entityId)
                        select s.id as shipment_id, s.awb, s.awb_normalized, s.delivered_on, s.order_number,
                               s.status, oi.balance_minor, oi.currency, oi.opened_on, oi.item_key,
                               p.id as provider_id, p.code as provider_code, cal.calendar_id, lag.threshold,
                               platform_business_days_between(cal.calendar_id, s.delivered_on, :asOf) as age_bd
                        from items oi
                        join commerce.v_shipment s
                          on s.entity_id = :entityId and s.awb_normalized = oi.awb_normalized
                        join party p on p.id = coalesce(s.provider_party_id, oi.party_id)
                        cross join lateral (
                            select coalesce(
                                       (select t.calendar_id from settlement.v_contract_terms t
                                        where t.entity_id = oi.entity_id and t.provider_party_id = p.id
                                          and t.effective_from <= :asOf
                                          and (t.effective_to is null or t.effective_to >= :asOf)
                                        order by t.effective_from desc, t.version desc limit 1),
                                       platform_entity_calendar(oi.entity_id)) as calendar_id) cal
                        join lags lag on lag.provider_party_id = p.id
                        where s.delivered_on is not null
                          and s.delivered_on <= :asOf
                          and lag.threshold is not null
                          and platform_business_days_between(cal.calendar_id, s.delivered_on, :asOf) > lag.threshold
                          and not exists (select 1 from disputes.exception_item x
                                          where x.entity_id = oi.entity_id
                                            and x.evidence_key = 'DELIVERED_NOT_REMITTED:' || p.code || ':'
                                                                 || s.awb_normalized)
                        order by s.delivered_on, s.awb
                        """)
                .param("entityId", entityId).param("asOf", asOf)
                .query((rs, n) -> dnrDraft(entityId, rs))
                .list();
    }

    private ExceptionDraft dnrDraft(UUID entityId, ResultSet rs) throws SQLException {
        // the normalized AWB: the suffix of the SHIPMENT:{awb} ledger key that recoveries and write-offs post to (M4)
        String awb = rs.getString("awb_normalized");
        String providerCode = rs.getString("provider_code");
        long balance = rs.getLong("balance_minor");
        String currency = rs.getString("currency");
        LocalDate delivered = rs.getObject("delivered_on", LocalDate.class);
        int age = rs.getInt("age_bd");
        int threshold = rs.getInt("threshold");
        ObjectNode evidence = support.json.createObjectNode();
        evidence.put("ageBd", age);
        evidence.put("thresholdBd", threshold);
        evidence.put("summaryEn", "Delivered on " + delivered + " (" + age + " business days ago, threshold "
                + threshold + "), not remitted by " + providerCode);
        evidence.put("summaryAr", "تم التسليم في " + delivered + " (منذ " + age + " يوم عمل، الحد " + threshold
                + ") ولم يتم التحويل من " + providerCode);
        ArrayNode rows = evidence.putArray("rows");
        ObjectNode status = rows.addObject();
        status.put("source", "COURIER_STATUS");
        status.put("reference", awb);
        ObjectNode statusFields = status.putObject("fields");
        statusFields.put("AWB", awb);
        statusFields.put("Status", rs.getString("status"));
        statusFields.put("Delivered on", delivered.toString());
        if (rs.getString("order_number") != null) {
            statusFields.put("Order", rs.getString("order_number"));
        }
        ObjectNode item = rows.addObject();
        item.put("source", "OPEN_ITEM");
        item.put("reference", rs.getString("item_key"));
        ObjectNode itemFields = item.putObject("fields");
        itemFields.put("Open item key", rs.getString("item_key"));
        LocalDate opened = rs.getObject("opened_on", LocalDate.class);
        if (opened != null) {
            itemFields.put("Opened on", opened.toString());
        }
        itemFields.put("Balance", app.mizan.platform.money.Money.of(balance, currency).toMajor().toPlainString());
        return new ExceptionDraft(entityId, ExceptionType.DELIVERED_NOT_REMITTED,
                "DELIVERED_NOT_REMITTED:" + providerCode + ":" + awb, rs.getObject("provider_id", UUID.class),
                rs.getObject("shipment_id", UUID.class), awb, null, List.of(), balance, currency, delivered, evidence);
    }

    // --- 2. LOST_PARCEL -------------------------------------------------------------------------------------------------

    List<ExceptionDraft> lostParcels(UUID entityId, LocalDate asOf) {
        List<ExceptionDraft> drafts = new ArrayList<>();
        store.jdbc().sql("""
                        select s.id as shipment_id, s.awb, s.awb_normalized, s.picked_up_on, s.status, s.currency,
                               s.order_number,
                               p.id as provider_id, p.code as provider_code, cal.calendar_id,
                               platform_business_days_between(cal.calendar_id, s.picked_up_on, :asOf) as age_bd,
                               platform_add_business_days(cal.calendar_id, s.picked_up_on, :lostAfter) as lost_on,
                               (select coalesce(sum(coalesce(sl.cost_minor, sl.unit_cost_minor * sl.qty,
                                                    (select pc.unit_cost_minor * sl.qty
                                                     from commerce.v_product_cost pc
                                                     where pc.entity_id = sl.entity_id and pc.sku = sl.sku
                                                       and pc.effective_from <= s.picked_up_on
                                                       and (pc.effective_to is null
                                                            or pc.effective_to >= s.picked_up_on)
                                                     order by pc.effective_from desc limit 1), 0)), 0)
                                from commerce.v_shipment_line sl
                                where sl.shipment_id = s.id and sl.direction = 'OUT') as goods_minor
                        from commerce.v_shipment s
                        join party p on p.id = s.provider_party_id
                        cross join lateral (
                            select coalesce(
                                       (select t.calendar_id from settlement.v_contract_terms t
                                        where t.entity_id = s.entity_id and t.provider_party_id = p.id
                                          and t.effective_from <= :asOf
                                          and (t.effective_to is null or t.effective_to >= :asOf)
                                        order by t.effective_from desc, t.version desc limit 1),
                                       platform_entity_calendar(s.entity_id)) as calendar_id) cal
                        where s.entity_id = :entityId
                          and s.picked_up_on is not null
                          and s.picked_up_on <= :asOf
                          and s.delivered_on is null
                          and s.returned_on is null
                          and s.status not in ('CANCELLED', 'DELIVERED', 'PARTIALLY_DELIVERED', 'RETURNED')
                          and s.awb is not null
                          and platform_business_days_between(cal.calendar_id, s.picked_up_on, :asOf) > :lostAfter
                          and not exists (select 1 from disputes.exception_item x
                                          where x.entity_id = s.entity_id
                                            and x.evidence_key = 'LOST_PARCEL:' || p.code || ':' || s.awb_normalized)
                        order by s.picked_up_on, s.awb
                        """)
                .param("entityId", entityId).param("asOf", asOf).param("lostAfter", LOST_AFTER_BD)
                .query((rs, n) -> {
                    long goods = rs.getLong("goods_minor");
                    if (goods > 0) {
                        drafts.add(lostDraft(entityId, rs, goods));
                    }
                    return n;
                })
                .list();
        return drafts;
    }

    private ExceptionDraft lostDraft(UUID entityId, ResultSet rs, long goods) throws SQLException {
        // the normalized AWB: the suffix of the SHIPMENT:{awb} ledger key that recoveries and write-offs post to (M4)
        String awb = rs.getString("awb_normalized");
        String providerCode = rs.getString("provider_code");
        LocalDate pickedUp = rs.getObject("picked_up_on", LocalDate.class);
        int age = rs.getInt("age_bd");
        ObjectNode evidence = support.json.createObjectNode();
        evidence.put("ageBd", age);
        evidence.put("lostAfterBd", LOST_AFTER_BD);
        evidence.put("declaredValueMinor", goods);
        evidence.put("summaryEn", "Picked up on " + pickedUp + ", no delivery or return after " + age
                + " business days");
        evidence.put("summaryAr", "تم الاستلام في " + pickedUp + " دون تسليم أو مرتجع بعد " + age + " يوم عمل");
        ArrayNode rows = evidence.putArray("rows");
        ObjectNode status = rows.addObject();
        status.put("source", "COURIER_STATUS");
        status.put("reference", awb);
        ObjectNode fields = status.putObject("fields");
        fields.put("AWB", awb);
        fields.put("Status", rs.getString("status"));
        fields.put("Picked up on", pickedUp.toString());
        fields.put("Goods cost", app.mizan.platform.money.Money.of(goods, rs.getString("currency")).toMajor()
                .toPlainString());
        return new ExceptionDraft(entityId, ExceptionType.LOST_PARCEL, "LOST_PARCEL:" + providerCode + ":" + awb,
                rs.getObject("provider_id", UUID.class), rs.getObject("shipment_id", UUID.class), awb, null,
                List.of(), goods, rs.getString("currency"), rs.getObject("lost_on", LocalDate.class), evidence);
    }

    // --- 3. expiry ------------------------------------------------------------------------------------------------------

    private Result expire(UUID entityId, LocalDate asOf) {
        List<UUID> due = store.jdbc().sql("""
                        select e.id from disputes.exception_item e
                        where e.entity_id = :entityId and e.exposure_minor > 0 and e.deadline_date < :asOf
                          and (e.state = 'OPEN'
                               or (e.state = 'IN_CLAIM' and exists (
                                       select 1 from disputes.claim_line l join disputes.claim c on c.id = l.claim_id
                                       where l.exception_id = e.id and l.released is null and c.state = 'DRAFT')))
                        order by e.id
                        """)
                .param("entityId", entityId).param("asOf", asOf).query(UUID.class).list();
        int expired = 0;
        int proposed = 0;
        for (ExceptionRow e : store.lockExceptions(due)) {
            if (e.state() != app.mizan.disputes.ExceptionState.OPEN
                    && e.state() != app.mizan.disputes.ExceptionState.IN_CLAIM) {
                continue;
            }
            expired++;
            if (exceptions.expire(e, asOf)) {
                proposed++;
            }
        }
        return new Result(0, expired, proposed, 0);
    }
}
