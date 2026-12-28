package app.mizan.commerce.refunds;

import app.mizan.commerce.RefundApproved;
import app.mizan.commerce.RefundCancelled;
import app.mizan.commerce.pii.PiiCipher;
import app.mizan.commerce.web.RefundDto;
import app.mizan.commerce.web.RefundLineDto;
import app.mizan.commerce.web.RefundUpsertRequest;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.money.Money;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Customer refunds (PRODUCT 4.1; docs/spec/r2a.md 2.6, 6.6 C1-C3, 7.5). Every method joins the caller's transaction
 * and expects the tenant and the refund's entity bound. The order row is locked first, then the refund row, so two
 * refunds of one order never over-refund a line.
 */
@Service
@Transactional
public class RefundService {

    public static final String SUBJECT = "refund";
    public static final String SOURCE_STORE = "STORE_WEBHOOK";
    public static final String SOURCE_FINANCE = "FINANCE";
    static final String PAYEE_NAME_FIELD = "refund_payee_name";
    static final String PAYEE_ACCOUNT_FIELD = "refund_payee_account";
    static final Set<String> REASONS = Set.of("RETURNED_GOODS", "DAMAGED", "WRONG_ITEM", "GOODWILL");
    static final Set<String> METHODS = Set.of("TRANSFER", "STORE_CREDIT", "ORIGINAL_PAYMENT");
    static final int DEFAULT_RETURN_WINDOW_DAYS = 14;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final PiiCipher cipher;
    private final AuditLog audit;
    private final AppClock clock;
    private final LegalEntities entities;
    private final Approvals approvals;
    private final BusinessEvents events;

    RefundService(JdbcClient jdbc, JsonMapper json, PiiCipher cipher, AuditLog audit, AppClock clock,
            LegalEntities entities, Approvals approvals, BusinessEvents events) {
        this.jdbc = jdbc;
        this.json = json;
        this.cipher = cipher;
        this.audit = audit;
        this.clock = clock;
        this.entities = entities;
        this.approvals = approvals;
        this.events = events;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Reads

    public PageResponse<RefundDto> list(UUID entityId, String state, UUID orderId, int page, int size) {
        String where = " where r.entity_id = :e" + (state == null ? "" : " and r.state = :state")
                + (orderId == null ? "" : " and r.order_id = :order");
        Map<String, Object> params = new HashMap<>();
        params.put("e", entityId);
        if (state != null) {
            params.put("state", state.toUpperCase(Locale.ROOT));
        }
        if (orderId != null) {
            params.put("order", orderId);
        }
        long total = jdbc.sql("select count(*) from commerce.customer_refund r" + where).params(params)
                .query(Long.class).single();
        List<RefundDto> rows = jdbc.sql(SELECT + where + " order by r.requested_on desc, r.number desc"
                        + " limit :limit offset :offset")
                .params(params).param("limit", size).param("offset", (long) page * size)
                .query(this::row).list().stream().map(Row::dto).toList();
        return PageResponse.of(rows, page, size, total);
    }

    public Optional<RefundDto> find(UUID entityId, UUID id) {
        return findRow(entityId, id, false).map(Row::dto);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Commands

    /** C2 create (REQUESTED). {@code connectorId}/{@code externalRefundId} only for store webhooks. */
    public RefundDto create(UUID entityId, UUID id, RefundUpsertRequest request, UUID userId, String source,
            UUID connectorId, String externalRefundId) {
        if (jdbc.sql("select count(*) from commerce.customer_refund where id = :id").param("id", id)
                .query(Long.class).single() > 0) {
            throw new DomainException("refund_exists", "A refund with this id already exists.",
                    HttpStatus.PRECONDITION_FAILED);
        }
        LegalEntity entity = entity(entityId);
        Priced priced = price(entity, null, request);
        LocalDate today = clock.today();
        String number = nextNumber(entity, today);
        Payee payee = payee(request);
        jdbc.sql("""
                        insert into commerce.customer_refund (id, tenant_id, entity_id, number, order_id, shipment_id,
                            source, connector_id, external_refund_id, reason, method, gateway_provider_code,
                            gateway_refund_ref, state, requested_on, returned_on, outside_return_window, lines,
                            shipping_refund_gross_minor, shipping_refund_net_minor, shipping_refund_vat_minor,
                            total_minor, currency, payee_kind, payee_name_ciphertext, payee_account_ciphertext,
                            payee_key_id, payee_hmac, payee_last4, payee_bank_name, payee_bic, requested_by,
                            version, created_at)
                        values (:id, :tenant, :entity, :number, :order, :shipment, :source, :connector, :external,
                            :reason, :method, :gwCode, :gwRef, 'REQUESTED', :today, :returnedOn, :outside,
                            cast(:lines as jsonb), :shipGross, :shipNet, :shipVat, :total, :currency, :payeeKind,
                            :payeeName, :payeeAccount, :keyId, :hmac, :last4, :bankName, :bic, :user, 0, :now)
                        """)
                .param("id", id).param("tenant", TenantContext.require()).param("entity", entityId)
                .param("number", number).param("order", priced.orderId).param("shipment", priced.shipmentId)
                .param("source", source).param("connector", connectorId).param("external", externalRefundId)
                .param("reason", priced.reason).param("method", priced.method)
                .param("gwCode", blankToNull(request.gatewayProviderCode()))
                .param("gwRef", blankToNull(request.gatewayRefundRef()))
                .param("today", today).param("returnedOn", request.returnedOn()).param("outside", priced.outside)
                .param("now", java.sql.Timestamp.from(clock.instant()))
                .param("lines", write(priced.lines)).param("shipGross", priced.shipGross)
                .param("shipNet", priced.shipNet).param("shipVat", priced.shipVat).param("total", priced.total())
                .param("currency", priced.currency).param("payeeKind", payee.kind).param("payeeName", payee.name)
                .param("payeeAccount", payee.account).param("keyId", payee.keyId).param("hmac", payee.hmac)
                .param("last4", payee.last4).param("bankName", payee.bankName).param("bic", payee.bic)
                .param("user", userId)
                .update();
        Row created = findRow(entityId, id, false).orElseThrow();
        audit.recordForEntity(entityId, actor(userId), "refund.requested", SUBJECT, id.toString(),
                "Refund " + number + " requested for order " + created.orderNumber, data(created));
        return created.dto();
    }

    /** C2 update with If-Match: REQUESTED only. */
    public RefundDto update(UUID entityId, UUID id, int version, RefundUpsertRequest request, UUID userId) {
        Row current = lock(entityId, id);
        checkVersion(current, version);
        if (!"REQUESTED".equals(current.state)) {
            throw conflict("refund_not_requested", "Only a REQUESTED refund can be changed.");
        }
        if (approvals.findPending(ApprovalSubjectTypes.REFUND, id).isPresent()) {
            throw conflict("approval_pending", "The refund is waiting for approval; cancel it to change it.");
        }
        LegalEntity entity = entity(entityId);
        Priced priced = price(entity, id, request);
        if (!priced.orderId.equals(current.orderId)) {
            throw unprocessable("order_changed", "A refund cannot move to another order.");
        }
        Payee payee = payee(request);
        boolean keepPayee = payee.account == null;
        jdbc.sql("""
                        update commerce.customer_refund
                        set reason = :reason, method = :method, gateway_provider_code = :gwCode,
                            gateway_refund_ref = :gwRef, returned_on = :returnedOn, outside_return_window = :outside,
                            lines = cast(:lines as jsonb), shipping_refund_gross_minor = :shipGross,
                            shipping_refund_net_minor = :shipNet, shipping_refund_vat_minor = :shipVat,
                            total_minor = :total, shipment_id = :shipment,
                            payee_kind = case when :keep then payee_kind else :payeeKind end,
                            payee_name_ciphertext = case when :keep then payee_name_ciphertext else :payeeName end,
                            payee_account_ciphertext = case when :keep then payee_account_ciphertext
                                else :payeeAccount end,
                            payee_key_id = case when :keep then payee_key_id else :keyId end,
                            payee_hmac = case when :keep then payee_hmac else :hmac end,
                            payee_last4 = case when :keep then payee_last4 else :last4 end,
                            payee_bank_name = case when :keep then payee_bank_name else :bankName end,
                            payee_bic = case when :keep then payee_bic else :bic end,
                            version = version + 1
                        where id = :id
                        """)
                .param("reason", priced.reason).param("method", priced.method)
                .param("gwCode", blankToNull(request.gatewayProviderCode()))
                .param("gwRef", blankToNull(request.gatewayRefundRef()))
                .param("returnedOn", request.returnedOn()).param("outside", priced.outside)
                .param("lines", write(priced.lines)).param("shipGross", priced.shipGross)
                .param("shipNet", priced.shipNet).param("shipVat", priced.shipVat).param("total", priced.total())
                .param("shipment", priced.shipmentId).param("keep", keepPayee).param("payeeKind", payee.kind)
                .param("payeeName", payee.name).param("payeeAccount", payee.account).param("keyId", payee.keyId)
                .param("hmac", payee.hmac).param("last4", payee.last4).param("bankName", payee.bankName)
                .param("bic", payee.bic).param("id", id)
                .update();
        Row updated = findRow(entityId, id, false).orElseThrow();
        audit.recordForEntity(entityId, actor(userId), "refund.updated", SUBJECT, id.toString(),
                "Refund " + updated.number + " changed", data(updated));
        return updated.dto();
    }

    /** C3: {@code to} SUBMITTED (opens the REFUND approval) or CANCELLED. */
    public RefundDto transition(UUID entityId, UUID id, int version, String to, String reason, UUID userId) {
        Row current = lock(entityId, id);
        checkVersion(current, version);
        String target = to == null ? "" : to.toUpperCase(Locale.ROOT);
        switch (target) {
            case "SUBMITTED" -> submit(current, userId);
            case "CANCELLED" -> cancel(current, reason, userId);
            default -> throw unprocessable("invalid_transition", "to must be SUBMITTED or CANCELLED.");
        }
        return findRow(entityId, id, false).orElseThrow().dto();
    }

    private void submit(Row r, UUID userId) {
        if (!"REQUESTED".equals(r.state)) {
            throw conflict("refund_not_requested", "Only a REQUESTED refund can be submitted.");
        }
        if (r.method == null) {
            throw unprocessable("method_required", "Choose how the customer is refunded before submitting.");
        }
        if ("TRANSFER".equals(r.method) && !r.hasPayee) {
            throw unprocessable("payee_required", "A TRANSFER refund needs the customer's bank account or wallet.");
        }
        if ("ORIGINAL_PAYMENT".equals(r.method) && (r.gatewayProviderCode == null || r.gatewayRefundRef == null)) {
            throw unprocessable("gateway_required",
                    "An ORIGINAL_PAYMENT refund needs the gateway and its refund reference.");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("number", r.number);
        payload.put("orderNumber", r.orderNumber);
        payload.put("method", r.method);
        payload.put("reason", r.reason);
        payload.put("outsideReturnWindow", r.outsideReturnWindow);
        payload.put("payeeLast4", r.payeeLast4);
        ApprovalRef ref = approvals.open(new OpenApproval(r.entityId, ApprovalSubjectTypes.REFUND, r.id, userId,
                Money.of(r.totalMinor, r.currency), "Refund " + r.number + " for order " + r.orderNumber,
                json.valueToTree(payload)));
        jdbc.sql("""
                        update commerce.customer_refund
                        set submitted_by = :user, approval_request_id = :request, version = version + 1
                        where id = :id
                        """)
                .param("user", userId).param("request", ref.requestId()).param("id", r.id).update();
        audit.recordForEntity(r.entityId, actor(userId), "refund.submitted", SUBJECT, r.id.toString(),
                "Refund " + r.number + " submitted for approval", data(r));
    }

    private void cancel(Row r, String reason, UUID userId) {
        switch (r.state) {
            case "REQUESTED" -> approvals.findPending(ApprovalSubjectTypes.REFUND, r.id)
                    .ifPresent(p -> approvals.cancel(p.id(), "refund cancelled"));
            case "APPROVED" -> {
                if (r.paymentId != null && Set.of("SENT", "PRESENTED", "CLEARED").contains(r.paymentState)) {
                    throw conflict("refund_payment_sent", "The refund payment was already sent.");
                }
                if (r.paymentId != null && "SCHEDULED".equals(r.paymentState)) {
                    throw conflict("refund_in_payment_run", "A payment run already includes this refund; take it out of "
                            + "the run first.");
                }
                LocalDate today = clock.today();
                events.submit(new BusinessEventDraft(r.entityId, "RefundCancelled", "RefundCancelled:" + r.id,
                        today, "commerce", SUBJECT, r.id,
                        new RefundCancelled(r.id, "RefundApproved:" + r.id, reason == null ? "cancelled" : reason)));
            }
            default -> throw conflict("refund_not_cancellable", "A " + r.state + " refund cannot be cancelled.");
        }
        moveState(r, "CANCELLED", reason);
        audit.recordForEntity(r.entityId, actor(userId), "refund.cancelled", SUBJECT, r.id.toString(),
                "Refund " + r.number + " cancelled", data(r));
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Approval and payment (handler and job)

    void checkPendingDecision(UUID refundId) {
        String state = jdbc.sql("select state from commerce.customer_refund where id = :id").param("id", refundId)
                .query(String.class).optional().orElse(null);
        if (!"REQUESTED".equals(state)) {
            throw conflict("refund_not_requested", "The refund is no longer waiting for approval.");
        }
    }

    /** The final decider approved: TRANSFER -> APPROVED, STORE_CREDIT -> STORE_CREDIT, ORIGINAL_PAYMENT -> PAID. */
    void approved(UUID refundId, UUID approverId) {
        Row r = lockAny(refundId);
        if (!"REQUESTED".equals(r.state)) {
            return;
        }
        LocalDate today = clock.today();
        String next;
        String creditKey;
        String itemKey;
        switch (r.method) {
            case "TRANSFER" -> {
                next = "APPROVED";
                creditKey = "REFUNDS_PAYABLE";
                itemKey = "REFUND:" + r.orderId;
            }
            case "STORE_CREDIT" -> {
                next = "STORE_CREDIT";
                creditKey = "STORE_CREDIT";
                itemKey = null;
            }
            case "ORIGINAL_PAYMENT" -> {
                next = "PAID";
                creditKey = "GATEWAY_CLEARING";
                itemKey = "PSPTX:" + r.gatewayProviderCode + ":" + r.gatewayRefundRef;
            }
            default -> throw new IllegalStateException("refund " + refundId + " has no method");
        }
        List<RefundApproved.Line> lines = r.lines.stream().map(l -> new RefundApproved.Line(l.sku, l.qty, l.netMinor,
                l.vatMinor, l.taxCode, l.restock, l.costMinor)).toList();
        events.submit(new BusinessEventDraft(r.entityId, "RefundApproved", "RefundApproved:" + r.id, today,
                "commerce", SUBJECT, r.id, new RefundApproved(r.id, r.number, r.orderId, r.orderNumber, r.shipmentId,
                r.method, creditKey, itemKey, r.totalMinor, lines, r.shipNet, r.shipVat)));
        jdbc.sql("""
                        update commerce.customer_refund
                        set state = :state, approved_on = :today,
                            paid_on = case when :state = 'PAID' then :today else paid_on end,
                            version = version + 1
                        where id = :id
                        """)
                .param("state", next).param("today", today).param("id", r.id).update();
        String action = switch (next) {
            case "APPROVED" -> "refund.approved";
            case "STORE_CREDIT" -> "refund.store_credit";
            default -> "refund.paid";
        };
        audit.recordForEntity(r.entityId, actor(approverId), action, SUBJECT, r.id.toString(),
                "Refund " + r.number + " " + next.toLowerCase(Locale.ROOT).replace('_', ' '), data(r));
    }

    void rejected(UUID refundId, UUID deciderId, String reason) {
        Row r = lockAny(refundId);
        if (!"REQUESTED".equals(r.state)) {
            return;
        }
        moveState(r, "CANCELLED", reason == null ? "rejected" : reason);
        audit.recordForEntity(r.entityId, actor(deciderId), "refund.cancelled", SUBJECT, r.id.toString(),
                "Refund " + r.number + " rejected", data(r));
    }

    /** {@code commerce.refund-payment-changed}: mirror the payment; SENT -> PAID; FAILED/CANCELLED -> APPROVED. */
    public void paymentChanged(UUID refundId, UUID paymentId, String paymentState, LocalDate changedOn) {
        Row r = lockAny(refundId);
        String state = paymentState == null ? "" : paymentState.toUpperCase(Locale.ROOT);
        boolean failed = Set.of("FAILED", "CANCELLED").contains(state);
        boolean sent = Set.of("SENT", "CLEARED").contains(state);
        jdbc.sql("""
                        update commerce.customer_refund
                        set payment_id = :payment, payment_state = :pstate, version = version + 1
                        where id = :id
                        """)
                .param("payment", failed ? null : paymentId).param("pstate", failed ? null : state)
                .param("id", r.id).update();
        if (sent && "APPROVED".equals(r.state)) {
            jdbc.sql("update commerce.customer_refund set state = 'PAID', paid_on = :on where id = :id")
                    .param("on", changedOn == null ? clock.today() : changedOn).param("id", r.id).update();
            audit.recordForEntity(r.entityId, Actor.system(), "refund.paid", SUBJECT, r.id.toString(),
                    "Refund " + r.number + " paid", data(r));
        } else if (failed && "PAID".equals(r.state) && "TRANSFER".equals(r.method)) {
            jdbc.sql("update commerce.customer_refund set state = 'APPROVED', paid_on = null where id = :id")
                    .param("id", r.id).update();
            audit.recordForEntity(r.entityId, Actor.system(), "refund.payment_failed", SUBJECT, r.id.toString(),
                    "Refund " + r.number + " payment " + state.toLowerCase(Locale.ROOT), data(r));
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Pricing

    private record Priced(UUID orderId, UUID shipmentId, String reason, String method, String currency,
            List<StoredLine> lines, long shipGross, long shipNet, long shipVat, boolean outside) {

        long total() {
            return lines.stream().mapToLong(StoredLine::grossMinor).sum() + shipGross;
        }
    }

    /** One element of {@code customer_refund.lines} (r2a 2.6). */
    record StoredLine(UUID orderLineId, String sku, int qty, long grossMinor, long netMinor, long vatMinor,
            String taxCode, boolean restock, long costMinor) {
    }

    private Priced price(LegalEntity entity, UUID refundId, RefundUpsertRequest request) {
        if (request.orderId() == null) {
            throw unprocessable("order_required", "orderId is required.");
        }
        String reason = request.reason() == null ? null : request.reason().toUpperCase(Locale.ROOT);
        if (reason == null || !REASONS.contains(reason)) {
            throw unprocessable("invalid_reason", "reason must be one of " + REASONS + ".");
        }
        String method = blankToNull(request.method());
        if (method != null) {
            method = method.toUpperCase(Locale.ROOT);
            if ("COURIER_CASH".equals(method)) {
                throw unprocessable("use_return_pickup",
                        "Cash refunds through the courier are a RETURN_PICKUP shipment, not a refund.");
            }
            if (!METHODS.contains(method)) {
                throw unprocessable("invalid_method", "method must be one of " + METHODS + ".");
            }
        }
        Map<String, Object> order = jdbc.sql("""
                        select id, currency, shipping_gross_minor, shipping_vat_minor
                        from commerce.sales_order where id = :id and entity_id = :e for update
                        """)
                .param("id", request.orderId()).param("e", entity.id()).query().listOfRows().stream().findFirst().orElse(null);
        if (order == null) {
            throw DomainException.notFound("order", request.orderId());
        }
        List<Map<String, Object>> shipments = jdbc.sql("""
                        select id, delivered_on from commerce.shipment
                        where order_id = :order and kind = 'FORWARD' and not reference_only
                          and status in ('DELIVERED', 'PARTIALLY_DELIVERED')
                        order by delivered_on, id
                        """)
                .param("order", request.orderId()).query().listOfRows();
        if (shipments.isEmpty()) {
            throw unprocessable("order_not_delivered", "The order has no delivered shipment to refund.");
        }
        Map<String, Object> shipment = shipments.getFirst();
        if (request.shipmentId() != null) {
            shipment = shipments.stream().filter(s -> request.shipmentId().equals(s.get("id"))).findFirst()
                    .orElseThrow(() -> unprocessable("order_not_delivered",
                            "The shipment is not a delivered shipment of the order."));
        }
        UUID shipmentId = (UUID) shipment.get("id");
        LocalDate deliveredOn = ((java.sql.Date) shipment.get("delivered_on")).toLocalDate();
        Map<String, Long> costs = new HashMap<>();
        jdbc.sql("select sku, unit_cost_minor from commerce.fn_sku_costs_at(:e, :d)")
                .param("e", entity.id()).param("d", deliveredOn)
                .query((rs, n) -> costs.put(rs.getString(1), rs.getLong(2))).list();
        List<StoredLine> lines = new ArrayList<>();
        boolean restock = false;
        for (RefundLineDto in : request.lines() == null ? List.<RefundLineDto>of() : request.lines()) {
            if (in.orderLineId() == null || in.qty() <= 0) {
                throw unprocessable("invalid_line", "Each line needs an order line and a quantity above 0.");
            }
            Map<String, Object> line = jdbc.sql("""
                            select l.sku, l.qty, l.gross_minor, l.vat_minor, l.tax_code,
                                   coalesce((select sum(case when sh.status = 'DELIVERED' then coalesce(sl.delivered_qty,
                                       sl.qty) else coalesce(sl.delivered_qty, 0) end)
                                             from commerce.shipment_line sl
                                             join commerce.shipment sh on sh.id = sl.shipment_id
                                             where sl.order_line_id = l.id and sl.direction = 'OUT'
                                               and sh.kind = 'FORWARD' and not sh.reference_only
                                               and sh.status in ('DELIVERED', 'PARTIALLY_DELIVERED')), 0) as delivered,
                                   coalesce((select sum((x ->> 'qty')::int)
                                             from commerce.customer_refund r, jsonb_array_elements(r.lines) x
                                             where r.order_id = l.order_id and r.state <> 'CANCELLED'
                                               and r.id::text is distinct from cast(:refund as text)
                                               and x ->> 'orderLineId' = l.id::text), 0) as refunded
                            from commerce.sales_order_line l
                            where l.id = :line and l.order_id = :order
                            """)
                    .param("line", in.orderLineId()).param("order", request.orderId()).param("refund", refundId == null ? null : refundId.toString())
                    .query().listOfRows().stream().findFirst().orElse(null);
            if (line == null) {
                throw unprocessable("invalid_line", "Line " + in.orderLineId() + " is not a line of the order.");
            }
            long available = ((Number) line.get("delivered")).longValue() - ((Number) line.get("refunded")).longValue();
            if (in.qty() > available) {
                throw new DomainException("quantity_exceeds_delivered", "Line " + line.get("sku") + " has only "
                        + available + " delivered units left to refund.", HttpStatus.UNPROCESSABLE_ENTITY,
                        Map.of("orderLineId", in.orderLineId(), "available", available));
            }
            int orderedQty = ((Number) line.get("qty")).intValue();
            long gross = share(((Number) line.get("gross_minor")).longValue(), in.qty(), orderedQty);
            long vat = share(((Number) line.get("vat_minor")).longValue(), in.qty(), orderedQty);
            String sku = (String) line.get("sku");
            long cost = costs.getOrDefault(sku, 0L) * in.qty();
            restock |= in.restock();
            lines.add(new StoredLine(in.orderLineId(), sku, in.qty(), gross, gross - vat, vat,
                    (String) line.get("tax_code"), in.restock(), cost));
        }
        long orderShipGross = ((Number) order.get("shipping_gross_minor")).longValue();
        long orderShipVat = ((Number) order.get("shipping_vat_minor")).longValue();
        long shipGross = request.shippingRefundGrossMinor();
        if (shipGross < 0 || shipGross > orderShipGross) {
            throw unprocessable("invalid_shipping_refund", "The shipping refund exceeds the order's shipping.");
        }
        long shipVat = orderShipGross == 0 ? 0 : share(orderShipVat, shipGross, orderShipGross);
        if (restock && request.returnedOn() == null) {
            throw unprocessable("returned_on_required", "A restocked line needs the date the goods came back.");
        }
        boolean outside = request.returnedOn() != null
                && ChronoUnit.DAYS.between(deliveredOn, request.returnedOn()) > returnWindowDays(entity);
        Priced priced = new Priced(request.orderId(), shipmentId, reason, method,
                ((String) order.get("currency")).strip(), lines, shipGross, shipGross - shipVat, shipVat, outside);
        if (priced.total() <= 0) {
            throw unprocessable("refund_empty", "A refund needs a line or a shipping refund.");
        }
        return priced;
    }

    /** {@code round_half_up(amount * part / whole)}. */
    static long share(long amount, long part, long whole) {
        return BigDecimal.valueOf(amount).multiply(BigDecimal.valueOf(part))
                .divide(BigDecimal.valueOf(whole), 0, RoundingMode.HALF_UP).longValueExact();
    }

    private static int returnWindowDays(LegalEntity entity) {
        JsonNode days = entity.settings() == null ? null : entity.settings().path("commerce").path("returnWindowDays");
        return days != null && days.isNumber() ? days.asInt() : DEFAULT_RETURN_WINDOW_DAYS;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Payee

    private record Payee(String kind, byte[] name, byte[] account, String keyId, byte[] hmac, String last4,
            String bankName, String bic) {
    }

    private Payee payee(RefundUpsertRequest request) {
        String account = blankToNull(request.payeeAccount());
        if (account == null) {
            return new Payee(null, null, null, null, null, null, null, null);
        }
        String kind = request.payeeKind() == null ? "BANK_ACCOUNT" : request.payeeKind().toUpperCase(Locale.ROOT);
        if (!Set.of("BANK_ACCOUNT", "WALLET").contains(kind)) {
            throw unprocessable("invalid_payee", "payeeKind must be BANK_ACCOUNT or WALLET.");
        }
        String normalized = account.replaceAll("\\s", "").toUpperCase(Locale.ROOT);
        String name = blankToNull(request.payeeName());
        return new Payee(kind, name == null ? null : cipher.encrypt(PAYEE_NAME_FIELD, name),
                cipher.encrypt(PAYEE_ACCOUNT_FIELD, normalized), cipher.keyId(),
                cipher.blindIndex(PAYEE_ACCOUNT_FIELD, normalized),
                normalized.length() <= 4 ? normalized : normalized.substring(normalized.length() - 4),
                blankToNull(request.payeeBankName()), blankToNull(request.payeeBic()));
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Rows

    private static final String SELECT = """
            select r.id, r.entity_id, r.number, r.order_id, o.order_number, r.shipment_id, r.source, r.state, r.method,
                   r.reason, r.requested_on, r.returned_on, r.outside_return_window, r.lines,
                   r.shipping_refund_gross_minor, r.shipping_refund_net_minor, r.shipping_refund_vat_minor,
                   r.total_minor, r.currency, r.payee_kind, r.payee_last4, r.payee_bank_name,
                   r.payee_account_ciphertext is not null as has_payee, r.gateway_provider_code,
                   r.gateway_refund_ref, r.approval_request_id, r.approved_on, r.payment_id, r.payment_state,
                   r.paid_on, r.cancel_reason, r.version
            from commerce.customer_refund r
            join commerce.sales_order o on o.id = r.order_id
            """;

    record Row(UUID id, UUID entityId, String number, UUID orderId, String orderNumber, UUID shipmentId,
            String source, String state, String method, String reason, LocalDate requestedOn, LocalDate returnedOn,
            boolean outsideReturnWindow, List<StoredLine> lines, long shipGross, long shipNet, long shipVat,
            long totalMinor, String currency, String payeeKind, String payeeLast4, String payeeBankName,
            boolean hasPayee, String gatewayProviderCode, String gatewayRefundRef, UUID approvalRequestId,
            LocalDate approvedOn, UUID paymentId, String paymentState, LocalDate paidOn, String cancelReason,
            int version) {

        RefundDto dto() {
            return new RefundDto(id, number, orderId, orderNumber, shipmentId, source, state, method, reason,
                    requestedOn, returnedOn, outsideReturnWindow, lines.stream().map(l -> new RefundLineDto(
                    l.orderLineId, l.sku, l.qty, l.netMinor, l.vatMinor, l.taxCode, l.restock)).toList(), shipGross,
                    totalMinor, currency, payeeKind, payeeLast4, payeeBankName, approvalRequestId, approvedOn,
                    paymentId, paymentState, paidOn, cancelReason, version);
        }
    }

    private Row row(ResultSet rs, int n) throws SQLException {
        List<StoredLine> lines = List.of(json.readValue(rs.getString("lines"), StoredLine[].class));
        return new Row(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class), rs.getString("number"),
                rs.getObject("order_id", UUID.class), rs.getString("order_number"),
                rs.getObject("shipment_id", UUID.class), rs.getString("source"), rs.getString("state"),
                rs.getString("method"), rs.getString("reason"), rs.getObject("requested_on", LocalDate.class),
                rs.getObject("returned_on", LocalDate.class), rs.getBoolean("outside_return_window"), lines,
                rs.getLong("shipping_refund_gross_minor"), rs.getLong("shipping_refund_net_minor"),
                rs.getLong("shipping_refund_vat_minor"), rs.getLong("total_minor"), rs.getString("currency").strip(),
                rs.getString("payee_kind"), rs.getString("payee_last4"), rs.getString("payee_bank_name"),
                rs.getBoolean("has_payee"), rs.getString("gateway_provider_code"), rs.getString("gateway_refund_ref"),
                rs.getObject("approval_request_id", UUID.class), rs.getObject("approved_on", LocalDate.class),
                rs.getObject("payment_id", UUID.class), rs.getString("payment_state"),
                rs.getObject("paid_on", LocalDate.class), rs.getString("cancel_reason"), rs.getInt("version"));
    }

    private Optional<Row> findRow(UUID entityId, UUID id, boolean lock) {
        return jdbc.sql(SELECT + " where r.id = :id" + (entityId == null ? "" : " and r.entity_id = :e")
                        + (lock ? " for update of r" : ""))
                .param("id", id).params(entityId == null ? Map.of() : Map.of("e", entityId))
                .query(this::row).optional();
    }

    private Row lock(UUID entityId, UUID id) {
        return findRow(entityId, id, true).orElseThrow(() -> DomainException.notFound("refund", id));
    }

    private Row lockAny(UUID id) {
        return findRow(null, id, true).orElseThrow(() -> DomainException.notFound("refund", id));
    }

    private void moveState(Row r, String state, String reason) {
        jdbc.sql("""
                        update commerce.customer_refund
                        set state = :state, cancel_reason = :reason, version = version + 1
                        where id = :id
                        """)
                .param("state", state).param("reason", reason).param("id", r.id).update();
    }

    private String nextNumber(LegalEntity entity, LocalDate today) {
        String prefix = "RFD-" + entity.code() + "-" + today.getYear() + "-";
        jdbc.sql("select pg_advisory_xact_lock(hashtext(:k))").param("k", "commerce.refund-number:" + entity.id())
                .query().singleRow();
        int last = jdbc.sql("""
                        select coalesce(max(substring(number from '([0-9]{6})$')::int), 0)
                        from commerce.customer_refund where entity_id = :e and number like :prefix
                        """)
                .param("e", entity.id()).param("prefix", prefix + "%").query(Integer.class).single();
        return prefix + String.format(Locale.ROOT, "%06d", last + 1);
    }

    private LegalEntity entity(UUID entityId) {
        return entities.find(entityId).orElseThrow(() -> DomainException.notFound("entity", entityId));
    }

    private static void checkVersion(Row r, int version) {
        if (r.version != version) {
            throw Problems.staleVersion(r.version);
        }
    }

    private String write(Object value) {
        return json.writeValueAsString(value);
    }

    private static Map<String, Object> data(Row r) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("number", r.number);
        data.put("orderId", r.orderId);
        data.put("method", r.method);
        data.put("totalMinor", r.totalMinor);
        data.put("currency", r.currency);
        return data;
    }

    private static Actor actor(UUID userId) {
        return userId == null ? Actor.system() : Actor.human(userId);
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    static DomainException conflict(String code, String message) {
        return DomainException.conflict(code, message);
    }

    static DomainException unprocessable(String code, String message) {
        return new DomainException(code, message, HttpStatus.UNPROCESSABLE_ENTITY);
    }
}
