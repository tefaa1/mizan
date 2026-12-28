package app.mizan.commerce;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.commerce.catalog.LandedCostJob;
import app.mizan.commerce.refunds.RefundService;
import app.mizan.commerce.web.RefundDto;
import app.mizan.commerce.web.RefundLineDto;
import app.mizan.commerce.web.RefundUpsertRequest;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.webhooks.WebhookProcessor;
import app.mizan.seed.generator.GeneratedWorld.WebhookEvent;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Commerce R2 (docs/spec/r2a.md 12.2 RefundWebhookIT and RefundLifecycleIT; r2c 2.5 payments, 3.2 landed cost; r2b
 * 3.5 goods in transit) on a fresh tenant shaped like the seed. Upstream rows (users, approval policy, gateway party)
 * are inserted directly (SPEC 4.1).
 */
@app.mizan.platform.tenancy.PlatformDataTest
class CommerceR2IT {

    static final String DELIVERED = CommerceSyncIT.LEGIT_EDIT;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    List<WebhookProcessor> processors;

    @Autowired
    List<ApprovalSubjectHandler> handlers;

    @Autowired
    RefundService refunds;

    @Autowired
    LandedCostJob landed;

    @Autowired
    JsonMapper json;

    TransactionTemplate transactions;
    CommerceTestWorld t;
    UUID finance;
    UUID order;
    UUID orderLine;

    @BeforeEach
    void world() {
        transactions = new TransactionTemplate(transactionManager);
        t = CommerceTestWorld.create("RF" + Integer.toString((int) (Math.random() * 900) + 100), transactions,
                processors);
        createUser(t.tenant, "system", "System");
        finance = createUser(t.tenant, "fm", "Finance Manager");
        owner().sql("""
                        insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from,
                                                     state, rules)
                        values (:id, :t, :e, 'REFUND', 1, date '2016-01-01', 'ACTIVE',
                                cast('{"levels": [{"level": 1, "permission": "refunds:approve"}],
                                       "autoApproveCeilingMinor": 0}' as jsonb))
                        """).param("id", Ids.newId()).param("t", t.tenant).param("e", t.entity).update();
        assertThat(t.replay(CommerceTestWorld.eventsOf(List.of(DELIVERED)))).isEmpty();
        Map<String, Object> row = sql(s -> jdbc.sql("""
                        select o.id as order_id, l.id as line_id
                        from commerce.shipment s join commerce.sales_order o on o.id = s.order_id
                        join commerce.sales_order_line l on l.order_id = o.id
                        where s.awb_normalized = :awb order by l.line_no limit 1
                        """).param("awb", DELIVERED).query().singleRow());
        order = (UUID) row.get("order_id");
        orderLine = (UUID) row.get("line_id");
    }

    @Test
    void aTransferRefundWalksRequestedApprovedPaidAndBack() {
        UUID id = Ids.newId();
        RefundDto created = sql(s -> refunds.create(t.entity, id, request(1, true, "TRANSFER", null), finance,
                RefundService.SOURCE_FINANCE, null, null));
        assertThat(created.state()).isEqualTo("REQUESTED");
        assertThat(created.number()).matches("RFD-RF[0-9]+-2026-000001");
        assertThat(created.totalMinor()).isPositive();
        assertThat(created.lines()).singleElement().satisfies(l -> assertThat(l.qty()).isEqualTo(1));

        // more than delivered
        assertThatThrownBy(() -> sql(s -> refunds.create(t.entity, Ids.newId(), request(99, false, null, null),
                finance, RefundService.SOURCE_FINANCE, null, null)))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo("quantity_exceeds_delivered"));
        // courier cash is a return pickup
        assertThatThrownBy(() -> sql(s -> refunds.create(t.entity, Ids.newId(), request(1, false, "COURIER_CASH",
                null), finance, RefundService.SOURCE_FINANCE, null, null)))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo("use_return_pickup"));

        // submit needs a payee for TRANSFER
        assertThatThrownBy(() -> sql(s -> refunds.transition(t.entity, id, 0, "SUBMITTED", null, finance)))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo("payee_required"));
        RefundDto withPayee = sql(s -> refunds.update(t.entity, id, 0, request(1, true, "TRANSFER",
                "EG380019000500000000263180002"), finance));
        assertThat(withPayee.payeeLast4()).isEqualTo("0002");
        assertThat(owner().sql("select payee_account_ciphertext is not null and payee_hmac is not null"
                + " from commerce.customer_refund where id = :id").param("id", id).query(Boolean.class).single())
                .isTrue();
        RefundDto submitted = sql(s -> refunds.transition(t.entity, id, withPayee.version(), "SUBMITTED", null,
                finance));
        assertThat(submitted.approvalRequestId()).isNotNull();
        assertThat(owner().sql("select state from approval_request where id = :id")
                .param("id", submitted.approvalRequestId()).query(String.class).single()).isEqualTo("PENDING");

        decide(id, true);
        RefundDto approved = sql(s -> refunds.find(t.entity, id)).orElseThrow();
        assertThat(approved.state()).isEqualTo("APPROVED");
        JsonNode event = json.readTree(owner().sql("""
                        select payload::text from ledger.business_event where tenant_id = :t and event_key = :k
                        """).param("t", t.tenant).param("k", "RefundApproved:" + id).query(String.class).single());
        assertThat(event.path("creditAccountKey").asString()).isEqualTo("REFUNDS_PAYABLE");
        assertThat(event.path("openItemKey").asString()).isEqualTo("REFUND:" + order);
        assertThat(event.path("lines").get(0).path("restock").asBoolean()).isTrue();

        UUID payment = Ids.newId();
        // M10: a refund inside a payment run cannot be cancelled under it
        sql(s -> {
            refunds.paymentChanged(id, payment, "SCHEDULED", LocalDate.of(2026, 12, 3));
            return null;
        });
        int scheduled = sql(s -> refunds.find(t.entity, id)).orElseThrow().version();
        assertThatThrownBy(() -> sql(s -> refunds.transition(t.entity, id, scheduled, "CANCELLED", "kept it", finance)))
                .hasMessageContaining("payment run");
        sql(s -> {
            refunds.paymentChanged(id, payment, "SENT", LocalDate.of(2026, 12, 3));
            return null;
        });
        assertThat(sql(s -> refunds.find(t.entity, id)).orElseThrow())
                .extracting(RefundDto::state, RefundDto::paidOn).containsExactly("PAID", LocalDate.of(2026, 12, 3));
        sql(s -> {
            refunds.paymentChanged(id, payment, "FAILED", LocalDate.of(2026, 12, 4));
            return null;
        });
        assertThat(sql(s -> refunds.find(t.entity, id)).orElseThrow())
                .extracting(RefundDto::state, RefundDto::paymentId).containsExactly("APPROVED", null);
        assertThat(audits()).contains("refund.requested", "refund.submitted", "refund.approved", "refund.paid",
                "refund.payment_failed");

        // an APPROVED refund without a sent payment cancels with a reversing event
        int version = sql(s -> refunds.find(t.entity, id)).orElseThrow().version();
        assertThat(sql(s -> refunds.transition(t.entity, id, version, "CANCELLED", "customer kept it", finance))
                .state()).isEqualTo("CANCELLED");
        assertThat(owner().sql("select count(*) from ledger.business_event where tenant_id = :t and event_key = :k")
                .param("t", t.tenant).param("k", "RefundCancelled:" + id).query(Long.class).single()).isEqualTo(1);
        // a stale version is refused
        assertThatThrownBy(() -> sql(s -> refunds.transition(t.entity, id, 0, "CANCELLED", null, finance)))
                .isInstanceOf(DomainException.class);
    }

    @Test
    void aStoreCreditRefundIsRejectedOrApproved() {
        UUID rejected = Ids.newId();
        sql(s -> refunds.create(t.entity, rejected, request(1, false, "STORE_CREDIT", null), finance,
                RefundService.SOURCE_FINANCE, null, null));
        sql(s -> refunds.transition(t.entity, rejected, 0, "SUBMITTED", null, finance));
        decide(rejected, false);
        assertThat(sql(s -> refunds.find(t.entity, rejected)).orElseThrow().state()).isEqualTo("CANCELLED");

        UUID credit = Ids.newId();
        sql(s -> refunds.create(t.entity, credit, request(1, false, "STORE_CREDIT", null), finance,
                RefundService.SOURCE_FINANCE, null, null));
        sql(s -> refunds.transition(t.entity, credit, 0, "SUBMITTED", null, finance));
        decide(credit, true);
        assertThat(sql(s -> refunds.find(t.entity, credit)).orElseThrow().state()).isEqualTo("STORE_CREDIT");
    }

    @Test
    void theStoreRefundWebhookCreatesOneRequestedRefund() {
        String externalOrder = sql(s -> jdbc.sql("select external_id from commerce.sales_order where id = :id")
                .param("id", order).query(String.class).single());
        String lineItem = sql(s -> jdbc.sql("select external_id from commerce.sales_order_line where id = :id")
                .param("id", orderLine).query(String.class).single());
        JsonNode body = json.readTree("""
                {"id": "RF-9001", "order_id": "%s", "created_at": "2026-12-02T10:00:00Z",
                 "refund_line_items": [{"line_item_id": "%s", "quantity": 1, "restock_type": "return"}]}
                """.formatted(externalOrder, lineItem));
        assertThat(t.deliver("SHOPIFY_MOCK", "rf-1", "refunds/create", body)).isNull();
        assertThat(t.deliver("SHOPIFY_MOCK", "rf-1-again", "refunds/create", body)).isNull();
        List<Map<String, Object>> rows = owner().sql("""
                        select source, state, external_refund_id, method, returned_on from commerce.customer_refund
                        where tenant_id = :t
                        """).param("t", t.tenant).query().listOfRows();
        assertThat(rows).singleElement().satisfies(r -> {
            assertThat(r.get("source")).isEqualTo("STORE_WEBHOOK");
            assertThat(r.get("state")).isEqualTo("REQUESTED");
            assertThat(r.get("external_refund_id")).isEqualTo("RF-9001");
            assertThat(r.get("method")).isNull();
            assertThat(r.get("returned_on")).isNotNull();
        });
    }

    @Test
    void prepaidCapturesAndUndeliveredRefundsPostAndReplaysAreNoOps() {
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar, settings, created_at)
                        values (:id, :t, 'PROVIDER', 'PAYMOB', 'Paymob', 'Paymob', '{}', now())
                        """).param("id", Ids.newId()).param("t", t.tenant).update();
        WebhookEvent create = CommerceTestWorld.world().webhooks().stream()
                .filter(e -> e.topic().equals("orders/create")).filter(e -> !e.body().path("id").asString()
                        .equals(sql(s -> jdbc.sql("select external_id from commerce.sales_order where id = :id")
                                .param("id", order).query(String.class).single())))
                .findFirst().orElseThrow();
        assertThat(t.deliver(create)).isNull();
        String external = create.body().path("id").asString();
        owner().sql("update commerce.sales_order set payment_method = 'PREPAID' where tenant_id = :t"
                + " and external_id = :x").param("t", t.tenant).param("x", external).update();
        JsonNode paid = json.readTree("""
                {"id": "%s", "gateway": "paymob", "payment_type": "card",
                 "transactions": [{"id": "KP-TX-1", "kind": "capture", "amount": "250.00",
                                   "processed_at": "2026-11-28T10:00:00Z"}]}
                """.formatted(external));
        assertThat(t.deliver("SHOPIFY_MOCK", "paid-1", "orders/paid", paid)).isNull();
        assertThat(t.deliver("SHOPIFY_MOCK", "paid-1b", "orders/paid", paid)).isNull();
        JsonNode refund = json.readTree("""
                {"id": "RF-1", "order_id": "%s", "created_at": "2026-11-29T10:00:00Z",
                 "transactions": [{"id": "KP-RF-1", "kind": "refund", "gateway": "paymob", "amount": "100.00",
                                   "parent_id": "KP-TX-1"}]}
                """.formatted(external));
        assertThat(t.deliver("SHOPIFY_MOCK", "refund-1", "refunds/create", refund)).isNull();
        Map<String, Object> o = owner().sql("""
                        select captured_minor, refunded_minor, payment_instrument, jsonb_array_length(payments) as n
                        from commerce.sales_order where tenant_id = :t and external_id = :x
                        """).param("t", t.tenant).param("x", external).query().singleRow();
        assertThat(o).containsEntry("captured_minor", 25_000L).containsEntry("refunded_minor", 10_000L)
                .containsEntry("payment_instrument", "CARD").containsEntry("n", 2);
        assertThat(owner().sql("select event_key from ledger.business_event where tenant_id = :t"
                        + " and event_type in ('PaymentCaptured', 'GatewayRefundIssued') order by event_key")
                .param("t", t.tenant).query(String.class).list())
                .containsExactly("GatewayRefundIssued:PAYMOB:KP-RF-1", "PaymentCaptured:PAYMOB:KP-TX-1");
        assertThat(owner().sql("select count(*) from work_item where tenant_id = :t"
                + " and type = 'profitability.orders-changed'").param("t", t.tenant).query(Long.class).single())
                .isPositive();
    }

    @Test
    void landedCostRowsFollowTheWeightedAverageAndReplaysAreNoOps() {
        String sku = sql(s -> jdbc.sql("select sku from commerce.sales_order_line where id = :id")
                .param("id", orderLine).query(String.class).single());
        UUID trigger = Ids.newId();
        JsonNode components = json.readTree("""
                {"consignmentRef": "CN-1", "goods": {"qty": 240, "unitCostMinor": 3000, "valueMinor": 720000},
                 "allocations": [{"component": "FREIGHT", "method": "QUANTITY", "componentNetMinor": 545000,
                                  "allocatedMinor": 218000},
                                 {"component": "CUSTOMS", "method": "VALUE", "componentNetMinor": 231000,
                                  "allocatedMinor": 156580}],
                 "landedValueMinor": 1094580, "newCostMinor": 4372, "rounding": "HALF_UP"}
                """);
        LandedCostApplication good = new LandedCostApplication(t.entity, "CN-1", trigger, LocalDate.of(2026, 11, 25),
                List.of(new LandedCostApplication.LandedCostRow(sku, 4372, 3840, null, 85, 240, 4561, components)));
        assertThat((int) sql(s -> landed.apply(good))).isEqualTo(1);
        assertThat((int) sql(s -> landed.apply(good))).isZero();
        assertThat((Long) sql(s -> jdbc.sql("select unit_cost_minor from commerce.fn_sku_costs_at(:e, date '2026-11-25')"
                + " where sku = :sku").param("e", t.entity).param("sku", sku).query(Long.class).single()))
                .isEqualTo(4372L);
        LandedCostApplication wrong = new LandedCostApplication(t.entity, "CN-2", Ids.newId(),
                LocalDate.of(2026, 11, 26),
                List.of(new LandedCostApplication.LandedCostRow(sku, 4000, 3840, null, 85, 240, 4561, components)));
        assertThatThrownBy(() -> sql(s -> landed.apply(wrong)))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("MZ030"));
        assertThatThrownBy(() -> owner().sql("update commerce.product_cost set note = 'x' where source = 'LANDED'"
                + " and tenant_id = :t").param("t", t.tenant).update())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("MZ008"));
    }

    @Test
    void goodsInTransitFollowTheShipmentDates() {
        Map<String, Object> s = owner().sql("""
                        select picked_up_on, delivered_on from commerce.shipment
                        where tenant_id = :t and awb_normalized = :awb
                        """).param("t", t.tenant).param("awb", DELIVERED).query().singleRow();
        LocalDate picked = ((java.sql.Date) s.get("picked_up_on")).toLocalDate();
        LocalDate delivered = ((java.sql.Date) s.get("delivered_on")).toLocalDate();
        List<String> during = sql(x -> jdbc.sql("select reason from commerce.fn_goods_in_transit(:e, :d)")
                .param("e", t.entity).param("d", picked).query(String.class).list());
        assertThat(during).isNotEmpty().allMatch("IN_TRANSIT"::equals);
        List<String> after = sql(x -> jdbc.sql("select reason from commerce.fn_goods_in_transit(:e, :d)")
                .param("e", t.entity).param("d", delivered).query(String.class).list());
        assertThat(after).isEmpty();
    }

    // ---------------------------------------------------------------------------------------------------------------

    RefundUpsertRequest request(int qty, boolean restock, String method, String account) {
        return new RefundUpsertRequest(order, null, "RETURNED_GOODS", method,
                restock ? LocalDate.of(2026, 12, 1) : null, List.of(new RefundLineDto(orderLine, null, qty, 0, 0,
                null, restock)), 0, account == null ? null : "BANK_ACCOUNT", account == null ? null : "Customer",
                account, account == null ? null : "NBE", null, null, null);
    }

    void decide(UUID refundId, boolean approve) {
        ApprovalSubjectHandler handler = handlers.stream()
                .filter(h -> h.subjectType().equals(ApprovalSubjectTypes.REFUND)).findFirst().orElseThrow();
        ApprovalRequestView view = new ApprovalRequestView(Ids.newId(), t.entity, ApprovalSubjectTypes.REFUND,
                refundId, finance, null, null, 1, 1, 0, null, "refund", null, null, null, 0, null, null);
        sql(s -> {
            handler.beforeDecision(view, finance, null);
            if (approve) {
                handler.onApproved(view, finance);
            } else {
                handler.onRejected(view, finance, "not eligible");
            }
            return null;
        });
    }

    List<String> audits() {
        return owner().sql("select action from audit_event where tenant_id = :t").param("t", t.tenant)
                .query(String.class).list();
    }

    <T> T sql(TransactionCallback<T> work) {
        return asSystem(transactions, t.tenant, work);
    }
}
