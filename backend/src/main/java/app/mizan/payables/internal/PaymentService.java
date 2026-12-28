package app.mizan.payables.internal;

import app.mizan.banking.ItemsMatched;
import app.mizan.banking.ItemsUnmatched;
import app.mizan.commerce.RefundPaymentChanged;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.payables.AdvanceReturned;
import app.mizan.payables.PaymentFailed;
import app.mizan.payables.PaymentReleased;
import app.mizan.payables.SendRemittanceAdvice;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.money.Money;
import app.mizan.platform.party.Party;
import app.mizan.platform.security.Permission;
import app.mizan.platform.web.DomainException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

/** The payment state machine (r2a 7.2): requests, cash, cheque and failure events, bank-match clearing. */
@Service
public class PaymentService {

    static final Set<String> REQUEST_KINDS = Set.of("ADVANCE", "PREPAYMENT", "TAX");
    static final Set<String> METHODS = Set.of("TRANSFER", "CHEQUE", "CASH");

    /** A money account as payables needs it ({@code banking.v_money_account}). */
    record MoneyAccount(UUID id, String code, String kind, String name, String currency, UUID ledgerAccountId,
            String iban, String bic, String fileFormat, long floorMinor, Long firstChequeNumber, long statementBalance,
            String bankName) {
    }

    private final PaySupport s;
    private final Approvals approvals;
    private final BusinessEvents events;
    private final JobQueue jobs;
    private final PlatformSeams seams;

    PaymentService(PaySupport s, Approvals approvals, BusinessEvents events, JobQueue jobs, PlatformSeams seams) {
        this.s = s;
        this.approvals = approvals;
        this.events = events;
        this.jobs = jobs;
        this.seams = seams;
    }

    // --- reads ------------------------------------------------------------------------------------------------------

    Optional<PaymentRow> find(UUID id, boolean lock) {
        return s.jdbc.sql(PaymentRow.SELECT + " where p.id = :id" + (lock ? " for update of p" : ""))
                .param("id", id).query(PaymentRow::map).optional();
    }

    PaymentRow require(UUID id, boolean lock) {
        return find(id, lock).orElseThrow(() -> DomainException.notFound("Payment", id));
    }

    MoneyAccount moneyAccount(UUID id) {
        return s.jdbc.sql("""
                        select id, code, kind, name, currency, ledger_account_id, iban, bic, file_format,
                               payment_floor_minor, first_cheque_number,
                               coalesce(last_closing_balance_minor, opening_balance_minor) as statement_balance,
                               bank_name
                        from banking.v_money_account where id = :id
                        """)
                .param("id", id)
                .query((rs, n) -> new MoneyAccount(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getObject(6, UUID.class), rs.getString(7),
                        rs.getString(8), rs.getString(9), rs.getLong(10), (Long) rs.getObject(11), rs.getLong(12),
                        rs.getString(13)))
                .optional().orElseThrow(() -> DomainException.notFound("Money account", id));
    }

    // --- B11: payments outside bills --------------------------------------------------------------------------------

    /** Records a REQUESTED payment (ADVANCE, PREPAYMENT, TAX) and opens its approval. */
    @Transactional
    public UUID request(UUID entityId, String kind, String method, UUID partyId, String currency, long amountMinor,
            String purpose, LocalDate neededBy, String openItemKey, String accountKey) {
        return request(entityId, kind, method, partyId, currency, amountMinor, purpose, neededBy, openItemKey,
                accountKey, true);
    }

    /** As {@link #request}; system requests (payroll, tax returns) skip the open-item check (posting is async). */
    @Transactional
    public UUID request(UUID entityId, String kind, String method, UUID partyId, String currency, long amountMinor,
            String purpose, LocalDate neededBy, String openItemKey, String accountKey, boolean checkOpenItem) {
        if (!REQUEST_KINDS.contains(kind)) {
            throw PaySupport.unprocessable("invalid_kind", "Payments outside bills are ADVANCE, PREPAYMENT or TAX.");
        }
        if (amountMinor <= 0) {
            throw PaySupport.unprocessable("invalid_amount", "The amount must be positive.");
        }
        Party party = s.party(partyId);
        String m = method != null ? method
                : "ADVANCE".equals(kind) ? "CASH" : s.partyPayables(party).path("defaultMethod").asString("TRANSFER");
        if (!METHODS.contains(m)) {
            throw PaySupport.unprocessable("invalid_method", "Unknown method " + m + ".");
        }
        if ("ADVANCE".equals(kind) && party.kind().name().equals("EMPLOYEE")) {
            long max = s.entitySection(entityId, "expensePolicy").path("advanceMaxMinor").asLong(Long.MAX_VALUE);
            if (amountMinor > max) {
                throw PaySupport.unprocessable("advance_limit_exceeded", "The advance is above the policy limit.",
                        Map.of("maxMinor", max));
            }
        }
        if (("ADVANCE".equals(kind) || "PREPAYMENT".equals(kind))
                && (purpose == null || purpose.strip().length() < 5 || purpose.length() > 200 || neededBy == null)) {
            throw PaySupport.unprocessable("purpose_required", "Give a purpose (5 to 200 characters) and a date.");
        }
        String functional = s.entity(entityId).functionalCurrency();
        String payCurrency = currency != null ? currency
                : s.partyPayables(party).path("currency").asString(functional);
        if ("ADVANCE".equals(kind) && !functional.equals(payCurrency)) {
            throw PaySupport.unprocessable("invalid_currency", "Advances are paid in " + functional + ".");
        }
        ArrayNode allocations = s.array();
        if ("TAX".equals(kind)) {
            if (openItemKey == null || !openItemKey.matches("^(SI|SALTAX|TAX|WHT|TAXREF):\\S+$")) {
                throw PaySupport.unprocessable("open_item_required", "A tax payment names its open item.");
            }
            Optional<Long> open = s.jdbc.sql("""
                            select -balance_minor from ledger.v_open_item
                            where entity_id = :e and item_key = :k and closed_on is null
                            """).param("e", entityId).param("k", openItemKey).query(Long.class).optional();
            if (checkOpenItem && (open.isEmpty() || open.get() < amountMinor)) {
                throw PaySupport.unprocessable("amount_exceeds_open_item", "The amount exceeds the open item.",
                        Map.of("openMinor", open.orElse(0L)));
            }
            String account = accountKey;
            if (checkOpenItem) {
                // a request from outside: the payee and the account come from the open item, never from the caller
                Map<String, Object> item = s.jdbc.sql("""
                                select account_system_key, party_id from ledger.v_open_item
                                where entity_id = :e and item_key = :k and closed_on is null""")
                        .param("e", entityId).param("k", openItemKey).query().singleRow();
                if (!"TAX_AUTHORITY".equals(party.kind().name())
                        || item.get("party_id") != null && !item.get("party_id").equals(partyId)) {
                    throw PaySupport.unprocessable("invalid_party", "A tax payment goes to the authority it is owed to.");
                }
                account = (String) item.get("account_system_key");
            } else if (account == null) {
                account = "SUSPENSE";
            }
            allocations.addObject().putNull("billId").put("openItemKey", openItemKey).put("accountKey", account)
                    .put("amountMinor", amountMinor).put("discountMinor", 0).put("whtMinor", 0);
        }
        UUID id = Ids.newId();
        String number = s.nextNumber(entityId, "ADVANCE".equals(kind) ? "ADV" : "PAY", "payables.payment",
                s.today());
        UUID user = s.userId();
        try {
            s.jdbc.sql("""
                            insert into payables.payment (id, tenant_id, entity_id, number, kind, method, state,
                                party_id, currency, gross_minor, amount_minor, purpose, needed_by, end_to_end_id,
                                requested_by, allocations)
                            values (:id, :t, :e, :number, :kind, :method, 'REQUESTED', :party, :currency, :amount,
                                    :amount, :purpose, :neededBy, :e2e, :user, cast(:alloc as jsonb))
                            """)
                    .param("id", id).param("t", s.tenantId()).param("e", entityId).param("number", number)
                    .param("kind", kind).param("method", m).param("party", partyId)
                    .param("currency", payCurrency)
                    .param("amount", amountMinor).param("purpose", purpose == null ? null : purpose.strip())
                    .param("neededBy", neededBy != null ? neededBy : s.today())
                    .param("e2e", "TRANSFER".equals(m) ? number : null).param("user", user)
                    .param("alloc", s.write(allocations)).update();
        } catch (DuplicateKeyException e) {
            throw PaySupport.conflict("open_advance_exists", "An open advance for this purpose already exists.");
        }
        String type = "ADVANCE".equals(kind) && party.kind().name().equals("EMPLOYEE")
                ? ApprovalSubjectTypes.ADVANCE : ApprovalSubjectTypes.PAYMENT;
        Money amount = Money.of(amountMinor, payCurrency);
        ApprovalRef ref = approvals.open(new OpenApproval(entityId, type, id, user, amount,
                number + " " + party.nameEn() + " " + amount.format(),
                s.object().put("number", number).put("kind", kind).put("partyName", party.nameEn())
                        .put("purpose", purpose), party.id(), null));
        s.jdbc.sql("update payables.payment set approval_request_id = :r where id = :id")
                .param("r", ref.requestId()).param("id", id).update();
        s.audit(entityId, "payment.requested", "payment", id, "Requested " + kind + " " + number,
                PaySupport.data("number", number, "kind", kind, "amountMinor", amountMinor, "partyId", partyId));
        return id;
    }

    void approved(ApprovalRequestView request) {
        PaymentRow p = require(request.subjectId(), true);
        if (!"REQUESTED".equals(p.state())) {
            throw PaySupport.illegal("Payment", p.state(), "APPROVED");
        }
        s.jdbc.sql("""
                        update payables.payment set state = 'APPROVED', approved_on = :d, version = version + 1
                        where id = :id""").param("d", s.today()).param("id", p.id()).update();
        s.audit(p.entityId(), "payment.approved", "payment", p.id(), "Approved " + p.number(),
                PaySupport.data("from", "REQUESTED", "to", "APPROVED"));
    }

    void rejected(ApprovalRequestView request, String reason) {
        PaymentRow p = require(request.subjectId(), true);
        if (!"REQUESTED".equals(p.state())) {
            return;
        }
        s.jdbc.sql("update payables.payment set state = 'CANCELLED', failure_reason = :r, version = version + 1"
                + " where id = :id").param("r", reason).param("id", p.id()).update();
        s.audit(p.entityId(), "payment.cancelled", "payment", p.id(), "Rejected " + p.number() + ": " + reason,
                PaySupport.data("from", "REQUESTED", "to", "CANCELLED", "reason", reason));
    }

    // --- B12: events --------------------------------------------------------------------------------------------------

    @Transactional
    public void event(UUID id, String ifMatch, String type, LocalDate on, Long amountMinor, UUID moneyAccountId,
            String reason) {
        PaymentRow p = require(id, true);
        PaySupport.checkVersion(ifMatch, p.version());
        LocalDate date = on != null ? on : s.today();
        switch (type == null ? "" : type) {
            case "PAID_CASH" -> paidCash(p, moneyAccountId, date);
            case "REMAINDER_RETURNED" -> remainderReturned(p, moneyAccountId, amountMinor, date);
            case "PRESENTED" -> simple(p, Set.of("SENT"), "PRESENTED", "CHEQUE", "presented_on", date, null);
            case "BOUNCED" -> fail(p, Set.of("PRESENTED"), "BOUNCED", "CHEQUE", date, reason, "BOUNCED");
            case "FAILED" -> fail(p, Set.of("SENT"), "FAILED", "TRANSFER", date, reason, "REJECTED_BY_BANK");
            case "CANCELLED" -> {
                if ("REQUESTED".equals(p.state()) || "APPROVED".equals(p.state()) && p.runId() == null) {
                    cancelRequest(p, reason);
                } else {
                    fail(p, Set.of("SENT"), "CANCELLED", null, date, reason, "CANCELLED_BEFORE_DEBIT");
                }
            }
            default -> throw PaySupport.unprocessable("invalid_event", "Unknown payment event " + type + ".");
        }
    }

    /** A REQUESTED or APPROVED payment outside a run is cancelled, with its pending approval. */
    void cancelRequest(PaymentRow p, String reason) {
        s.jdbc.sql("""
                        update payables.payment set state = 'CANCELLED', failure_reason = :r,
                            version = version + 1 where id = :id""")
                .param("r", reason).param("id", p.id()).update();
        if (p.approvalRequestId() != null && "REQUESTED".equals(p.state())) {
            approvals.cancel(p.approvalRequestId(), "Payment cancelled");
        }
        s.audit(p.entityId(), "payment.cancelled", "payment", p.id(), "Cancelled " + p.number(),
                PaySupport.data("from", p.state(), "to", "CANCELLED", "reason", reason));
    }

    /** The number of the prepayment behind a SUPADV key (what a vendor can read), else the key itself. */
    String keyLabel(String openItemKey) {
        return !openItemKey.startsWith("SUPADV:") ? openItemKey
                : s.jdbc.sql("select number from payables.payment where id = :id")
                        .param("id", UUID.fromString(openItemKey.substring("SUPADV:".length())))
                        .query(String.class).optional().orElse(openItemKey);
    }

    /** What payments still in a run (not released) will take of a supplier prepayment. */
    long scheduledAgainst(String advanceKey) {
        return s.jdbc.sql("""
                        select coalesce(sum(abs(amount_minor)), 0) from payables.v_payment_allocation
                        where open_item_key = :k and payment_state = 'SCHEDULED'""")
                .param("k", advanceKey).query(Long.class).single();
    }

    /** Moves the settled part of every prepayment the payment nets: +1 at release, -1 when the payment fails. */
    void settlePrepayments(PaymentRow p, int sign) {
        for (JsonNode a : s.read(p.allocations())) {
            String key = a.path("openItemKey").asString("");
            if (key.startsWith("SUPADV:")) {
                s.jdbc.sql("""
                                update payables.payment set advance_settled_minor = advance_settled_minor + :a,
                                    version = version + 1 where id = :id""")
                        .param("a", sign * Math.abs(a.path("amountMinor").asLong()))
                        .param("id", UUID.fromString(key.substring("SUPADV:".length()))).update();
            }
        }
    }

    private void paidCash(PaymentRow p, UUID moneyAccountId, LocalDate date) {
        if (!"APPROVED".equals(p.state()) || !"CASH".equals(p.method())) {
            throw PaySupport.illegal("Payment", p.state(), "CLEARED");
        }
        UUID accountId = moneyAccountId != null ? moneyAccountId : p.moneyAccountId();
        if (accountId == null) {
            accountId = s.jdbc.sql("""
                            select id from banking.v_money_account where entity_id = :e and kind = 'CASH_BOX'
                              and currency = :c and state = 'ACTIVE' order by code limit 1""")
                    .param("e", p.entityId()).param("c", p.currency()).query(UUID.class).optional()
                    .orElseThrow(() -> PaySupport.unprocessable("cash_box_required", "Choose the cash box."));
        }
        MoneyAccount box = moneyAccount(accountId);
        if (!"CASH_BOX".equals(box.kind())) {
            throw PaySupport.unprocessable("money_account_not_cash_box", "Cash is paid from a cash box.");
        }
        s.requireWithinCap(Permission.CASH_MANAGE, p.entityId(), p.amountMinor(), p.currency());
        String voucher = s.nextNumber(p.entityId(), "CPV", "payables.payment_voucher", date);
        seams.moveCash(p.entityId(), box.code(), -p.amountMinor(), p.currency(), p.number());
        s.jdbc.sql("""
                        update payables.payment set state = 'CLEARED', money_account_id = :m, released_on = :d,
                            sent_at = :now, cleared_on = :d, version = version + 1,
                            vouchers = vouchers || jsonb_build_array(jsonb_build_object('number', cast(:v as text),
                                'kind', 'PAYMENT', 'amountMinor', :a, 'on', cast(:d as text)))
                        where id = :id
                        """)
                .param("m", box.id()).param("now", s.now()).param("d", date).param("v", voucher).param("a", p.amountMinor())
                .param("id", p.id()).update();
        PaymentRow fresh = require(p.id(), false);
        submitReleased(fresh, box, date);
        refreshBillsOf(fresh);
        s.audit(p.entityId(), "payment.paid_cash", "payment", p.id(), "Paid " + p.number() + " in cash, voucher "
                + voucher, PaySupport.data("from", "APPROVED", "to", "CLEARED", "voucher", voucher,
                "moneyAccountId", box.id()));
    }

    private void remainderReturned(PaymentRow p, UUID moneyAccountId, Long amountMinor, LocalDate date) {
        if (!"ADVANCE".equals(p.kind()) || !"CLEARED".equals(p.state())) {
            throw PaySupport.illegal("Payment", p.state(), "REMAINDER_RETURNED");
        }
        long amount = amountMinor == null ? p.advanceOpenMinor() : amountMinor;
        if (amount <= 0 || amount > p.advanceOpenMinor()) {
            throw PaySupport.unprocessable("amount_exceeds_open_advance", "More than the open advance.",
                    Map.of("openMinor", p.advanceOpenMinor()));
        }
        MoneyAccount box = moneyAccount(moneyAccountId != null ? moneyAccountId : p.moneyAccountId());
        String voucher = s.nextNumber(p.entityId(), "CRV", "payables.payment_voucher", date);
        seams.moveCash(p.entityId(), box.code(), amount, p.currency(), voucher);
        s.jdbc.sql("""
                        update payables.payment set advance_returned_minor = advance_returned_minor + :a,
                            version = version + 1,
                            vouchers = vouchers || jsonb_build_array(jsonb_build_object('number', cast(:v as text),
                                'kind', 'RECEIPT', 'amountMinor', :a, 'on', cast(:d as text)))
                        where id = :id
                        """)
                .param("a", amount).param("v", voucher).param("d", date).param("id", p.id()).update();
        events.submit(new BusinessEventDraft(p.entityId(), "AdvanceReturned",
                "AdvanceReturned:" + p.id() + ":" + voucher, date, "payables", "payment", p.id(),
                new AdvanceReturned(p.id(), p.partyId(), amount, box.id(), box.ledgerAccountId(), voucher, date)));
        s.audit(p.entityId(), "advance.remainder_returned", "payment", p.id(),
                "Returned " + Money.of(amount, p.currency()).format() + " of " + p.number() + ", receipt " + voucher,
                PaySupport.data("amountMinor", amount, "voucher", voucher));
    }

    private void simple(PaymentRow p, Set<String> from, String to, String method, String dateColumn,
            LocalDate date, String reason) {
        if (!from.contains(p.state()) || (method != null && !method.equals(p.method()))) {
            throw PaySupport.illegal("Payment", p.state(), to);
        }
        s.jdbc.sql("update payables.payment set state = :to, " + dateColumn + " = :d, failure_reason = "
                        + "coalesce(:r, failure_reason), version = version + 1 where id = :id")
                .param("to", to).param("d", date).param("r", reason).param("id", p.id()).update();
        s.audit(p.entityId(), "payment." + to.toLowerCase(), "payment", p.id(), p.number() + " " + to,
                PaySupport.data("from", p.state(), "to", to));
    }

    private void fail(PaymentRow p, Set<String> from, String to, String method, LocalDate date, String reason,
            String eventReason) {
        simple(p, from, to, method, "failed_on", date, reason == null ? eventReason : reason);
        events.submit(BusinessEventDraft.of(p.entityId(), "PaymentFailed", date, "payables", "payment", p.id(),
                new PaymentFailed(p.id(), p.number(), eventReason, date)));
        settlePrepayments(p, -1);
        PaymentRow fresh = require(p.id(), false);
        refreshBillsOf(fresh);
        if (p.runId() != null) {
            completeRun(p.runId());
        }
        if (p.refundId() != null) {
            refundChanged(fresh, date);
        }
    }

    // --- PaymentReleased ----------------------------------------------------------------------------------------------

    void submitReleased(PaymentRow p, MoneyAccount account, LocalDate releasedOn) {
        List<PaymentReleased.Allocation> allocations = new ArrayList<>();
        for (JsonNode a : s.read(p.allocations())) {
            allocations.add(new PaymentReleased.Allocation(a.path("openItemKey").asString(),
                    a.path("accountKey").asString(), p.currency(), a.path("amountMinor").asLong(),
                    a.path("discountMinor").asLong(0), a.path("whtMinor").asLong(0),
                    a.hasNonNull("whtBaseMinor") ? a.get("whtBaseMinor").asLong() : null,
                    a.path("whtTaxCode").asString(null),
                    a.hasNonNull("billId") ? UUID.fromString(a.get("billId").asString()) : null));
        }
        events.submit(BusinessEventDraft.of(p.entityId(), "PaymentReleased", releasedOn, "payables", "payment",
                p.id(), new PaymentReleased(p.id(), p.number(), p.kind(), p.method(), p.partyId(), p.runId(),
                        p.runNumber(), p.currency(), p.grossMinor(), p.discountMinor(), p.whtMinor(), p.amountMinor(),
                        account.id(), account.ledgerAccountId(), p.inTransitKey(), releasedOn, allocations,
                        p.advanceKey())));
        if (p.partyId() != null && !"CASH".equals(p.method())) {
            jobs.enqueue("payables.send-remittance-advice", new SendRemittanceAdvice(p.entityId(), p.id()));
        }
    }

    // --- bank matching ----------------------------------------------------------------------------------------------

    /** {@code payables.payments-matched}. Idempotent per match group. */
    @Transactional
    public void matched(ItemsMatched m) {
        for (ItemsMatched.Item item : m.items()) {
            String key = item.openItemKey();
            if (key.startsWith("PAY:")) {
                Optional<PaymentRow> p = s.jdbc.sql(PaymentRow.SELECT
                                + " where p.entity_id = :e and v.in_transit_key = :k for update of p")
                        .param("e", m.entityId()).param("k", key).query(PaymentRow::map).optional();
                if (p.isEmpty() || !Set.of("SENT", "PRESENTED").contains(p.get().state())) {
                    continue;
                }
                PaymentRow row = p.get();
                s.jdbc.sql("""
                                update payables.payment set state = 'CLEARED', cleared_on = :d, match_group_id = :g,
                                    version = version + 1 where id = :id""")
                        .param("d", m.valueDate()).param("g", m.matchGroupId()).param("id", row.id()).update();
                s.auditSystem(row.entityId(), "payment.cleared", "payment", row.id(), row.number() + " cleared",
                        PaySupport.data("from", row.state(), "to", "CLEARED", "matchGroupId", m.matchGroupId()));
                PaymentRow fresh = require(row.id(), false);
                refreshBillsOf(fresh);
                if (row.runId() != null) {
                    completeRun(row.runId());
                }
                if (row.refundId() != null) {
                    refundChanged(fresh, m.valueDate());
                }
            } else if (key.startsWith("BILL:") || key.startsWith("EMP:")) {
                UUID billId = UUID.fromString(key.substring(key.indexOf(':') + 1));
                int changed = s.jdbc.sql("""
                                update payables.bill set settled_externally_minor = settled_externally_minor + :a,
                                    external_settlements = external_settlements || jsonb_build_array(
                                        jsonb_build_object('matchGroupId', cast(:g as text), 'amountMinor', :a))
                                where id = :id and not external_settlements @> jsonb_build_array(
                                        jsonb_build_object('matchGroupId', cast(:g as text)))
                                """)
                        .param("a", Math.abs(item.amountMinor())).param("g", m.matchGroupId().toString())
                        .param("id", billId).update();
                if (changed > 0) {
                    refreshBill(billId, m.valueDate());
                }
            }
        }
    }

    /** {@code payables.payments-unmatched}: the reverse of {@link #matched}. */
    @Transactional
    public void unmatched(ItemsUnmatched m) {
        List<PaymentRow> cleared = s.jdbc.sql(PaymentRow.SELECT
                        + " where p.match_group_id = :g and p.state = 'CLEARED' and p.method <> 'CASH' for update of p")
                .param("g", m.matchGroupId()).query(PaymentRow::map).list();
        for (PaymentRow row : cleared) {
            s.jdbc.sql("""
                            update payables.payment set state = 'SENT', cleared_on = null, match_group_id = null,
                                version = version + 1 where id = :id""").param("id", row.id()).update();
            s.auditSystem(row.entityId(), "payment.clearing_reversed", "payment", row.id(),
                    row.number() + " clearing reversed", PaySupport.data("matchGroupId", m.matchGroupId()));
            refreshBillsOf(require(row.id(), false));
            if (row.runId() != null) {
                s.jdbc.sql("""
                                update payables.payment_run set state = 'RELEASED', confirmed_on = null,
                                    version = version + 1 where id = :id and state in ('CONFIRMED', 'PARTIALLY_FAILED')
                                """).param("id", row.runId()).update();
            }
        }
        List<UUID> bills = s.jdbc.sql("""
                        select id from payables.bill where external_settlements @> jsonb_build_array(
                            jsonb_build_object('matchGroupId', cast(:g as text))) for update""")
                .param("g", m.matchGroupId().toString()).query(UUID.class).list();
        for (UUID billId : bills) {
            s.jdbc.sql("""
                            update payables.bill b set external_settlements = x.kept,
                                settled_externally_minor = x.total
                            from (select coalesce(jsonb_agg(e), '[]'::jsonb) as kept,
                                         coalesce(sum((e ->> 'amountMinor')::bigint), 0) as total
                                  from payables.bill b2, jsonb_array_elements(b2.external_settlements) e
                                  where b2.id = :id and e ->> 'matchGroupId' is distinct from cast(:g as text)) x
                            where b.id = :id
                            """).param("id", billId).param("g", m.matchGroupId().toString()).update();
            refreshBill(billId, s.today());
        }
    }

    // --- derived states -----------------------------------------------------------------------------------------------

    void refreshBillsOf(PaymentRow p) {
        for (JsonNode a : s.read(p.allocations())) {
            if (a.hasNonNull("billId")) {
                refreshBill(UUID.fromString(a.get("billId").asString()),
                        p.clearedOn() != null ? p.clearedOn() : s.today());
            }
        }
    }

    /** Sets a posted bill's state from its cleared, settled and allocated amounts (r2a 7.1, system rows). */
    void refreshBill(UUID billId, LocalDate on) {
        BillRow b = s.jdbc.sql("select " + BillRow.COLUMNS + " from payables.bill where id = :id for update")
                .param("id", billId).query(BillRow::map).single();
        if (!BillService.POSTED.contains(b.state())) {
            return;
        }
        long paid = b.clearedMinor() + b.settledExternallyMinor();
        boolean inFlight = b.allocatedMinor() > b.clearedMinor();
        String to = paid >= b.totalMinor() ? "PAID" : inFlight ? "SCHEDULED" : paid > 0 ? "PARTIALLY_PAID"
                : "APPROVED";
        if (to.equals(b.state())) {
            return;
        }
        s.jdbc.sql("""
                        update payables.bill set state = :to, paid_on = case when :to = 'PAID' then cast(:d as date) end,
                            scheduled_run_id = case when :to in ('APPROVED', 'PARTIALLY_PAID') then null
                                                    else scheduled_run_id end,
                            version = version + 1 where id = :id
                        """).param("to", to).param("d", on).param("id", billId).update();
        s.auditSystem(b.entityId(), "PAID".equals(to) ? "bill.paid" : "bill.payment_changed", "bill", billId,
                b.number() + " " + to, PaySupport.data("from", b.state(), "to", to));
    }

    /** RELEASED -> CONFIRMED or PARTIALLY_FAILED once every payment is final (r2a 7.3). */
    void completeRun(UUID runId) {
        List<String> states = s.jdbc.sql("select state from payables.payment where run_id = :r")
                .param("r", runId).query(String.class).list();
        String runState = s.jdbc.sql("select state from payables.payment_run where id = :r for update")
                .param("r", runId).query(String.class).single();
        if (!"RELEASED".equals(runState) || states.isEmpty()
                || !states.stream().allMatch(x -> Set.of("CLEARED", "FAILED", "BOUNCED", "CANCELLED").contains(x))) {
            return;
        }
        String to = states.stream().allMatch("CLEARED"::equals) ? "CONFIRMED" : "PARTIALLY_FAILED";
        s.jdbc.sql("""
                        update payables.payment_run set state = :to, confirmed_on = :d, version = version + 1
                        where id = :r""").param("to", to).param("d", s.today()).param("r", runId).update();
        UUID entityId = s.jdbc.sql("select entity_id from payables.payment_run where id = :r").param("r", runId)
                .query(UUID.class).single();
        s.auditSystem(entityId, "run." + to.toLowerCase(), "payment_run", runId, "Run " + to,
                PaySupport.data("from", "RELEASED", "to", to));
    }

    void refundChanged(PaymentRow p, LocalDate on) {
        jobs.enqueue("commerce.refund-payment-changed", new RefundPaymentChanged(p.entityId(), p.refundId(),
                "CANCELLED".equals(p.state()) && p.runId() == null ? null : p.id(), p.number(), p.state(), on));
    }
}
