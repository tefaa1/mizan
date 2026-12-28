package app.mizan.payables.internal;

import app.mizan.payables.internal.PaymentService.MoneyAccount;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.DocumentRef;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.money.Money;
import app.mizan.platform.party.Party;
import app.mizan.platform.security.Permission;
import app.mizan.platform.web.DomainException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Payment runs (r2a 5.2, 5.3, 7.3): the proposal rules, approval, files, release with step-up, cancellation. */
@Service
public class RunService {

    /** One proposed payment before it is written. */
    static final class Draft {
        UUID partyId;
        String partyName;
        String kind = "BILL";
        String method;
        int priority = 9;
        LocalDate earliestDue;
        UUID bankAccountId;
        UUID existingPaymentId;
        UUID refundId;
        LocalDate chequeDate;
        /** Sum of the allocations, before discount and withholding. */
        long gross;
        long discount;
        long wht;
        final ArrayNode allocations;
        final List<UUID> billIds = new ArrayList<>();

        Draft(ArrayNode allocations) {
            this.allocations = allocations;
        }

        long amount() {
            return gross - discount - wht;
        }
    }

    private final PaySupport s;
    private final PaymentService payments;
    private final Approvals approvals;
    private final Documents documents;
    private final PlatformSeams seams;
    private final Coding coding;

    RunService(PaySupport s, PaymentService payments, Approvals approvals, Documents documents, PlatformSeams seams,
            Coding coding) {
        this.s = s;
        this.payments = payments;
        this.approvals = approvals;
        this.documents = documents;
        this.seams = seams;
        this.coding = coding;
    }

    record RunRow(UUID id, UUID entityId, String number, String state, UUID moneyAccountId, String currency,
            LocalDate valueDate, UUID preparedBy, UUID approvalRequestId, String files, int fileVersion,
            long totalMinor, int version) {
    }

    RunRow require(UUID id, boolean lock) {
        return s.jdbc.sql("""
                        select id, entity_id, number, state, money_account_id, currency, value_date, prepared_by,
                               approval_request_id, files::text, file_version, total_minor, version
                        from payables.payment_run where id = :id""" + (lock ? " for update" : ""))
                .param("id", id)
                .query((rs, n) -> new RunRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6),
                        rs.getObject(7, LocalDate.class), rs.getObject(8, UUID.class), rs.getObject(9, UUID.class),
                        rs.getString(10), rs.getInt(11), rs.getLong(12), rs.getInt(13)))
                .optional().orElseThrow(() -> DomainException.notFound("Payment run", id));
    }

    // --- B7 create: the proposal (5.2) ------------------------------------------------------------------------------

    @Transactional
    public UUID propose(UUID entityId, UUID runId, UUID moneyAccountId, LocalDate valueDate, Integer horizon) {
        if (s.jdbc.sql("select 1 from payables.payment_run where id = :id").param("id", runId).query(Integer.class)
                .optional().isPresent()) {
            throw PaySupport.conflict("run_exists", "A payment run with this id exists.");
        }
        if (moneyAccountId == null) {
            // default: the entity's payables.defaultMoneyAccountCode, else its first active bank account
            String code = s.entitySection(entityId, "payables").path("defaultMoneyAccountCode").asString(null);
            moneyAccountId = s.jdbc.sql("""
                            select id from banking.v_money_account
                            where entity_id = :e and kind = 'BANK' and state = 'ACTIVE'
                            order by (code = cast(:c as text)) desc nulls last, code limit 1""")
                    .param("e", entityId).param("c", code).query(UUID.class).optional()
                    .orElseThrow(() -> PaySupport.unprocessable("money_account_not_bank",
                            "This entity has no bank account to pay from."));
        }
        MoneyAccount account = payments.moneyAccount(moneyAccountId);
        if (!"BANK".equals(account.kind())) {
            throw PaySupport.unprocessable("money_account_not_bank", "Payment runs pay from a bank account.");
        }
        LocalDate today = s.today();
        LocalDate value = valueDate == null || valueDate.isBefore(today) ? today : valueDate;
        int days = horizon == null ? 5 : Math.max(0, Math.min(30, horizon));
        s.jdbc.sql("select pg_advisory_xact_lock(hashtext('payables.run:' || cast(:e as text)))")
                .param("e", entityId).query(Object.class).single();
        UUID calendar = s.entity(entityId).calendarId();
        LocalDate horizonDate = s.jdbc.sql("select platform_add_business_days(:c, :d, :n)")
                .param("c", calendar).param("d", value).param("n", days).query(LocalDate.class).single();
        String currency = account.currency();
        JsonNode entityPayables = s.entitySection(entityId, "payables");
        long whtMinBase = entityPayables.path("whtMinBaseMinor").asLong(0);

        ArrayNode skipped = s.array();
        List<Draft> drafts = new ArrayList<>();

        // 1. candidate bills by party, in (due_date, bill_date, number) order
        List<BillRow> bills = s.jdbc.sql("select " + BillRow.COLUMNS + """
                         from payables.bill
                        where entity_id = :e and currency = :c and state in ('APPROVED', 'PARTIALLY_PAID')
                          and kind in ('INVOICE', 'DEBIT_NOTE', 'EXPENSE_CLAIM') and scheduled_run_id is null
                          and total_minor > allocated_minor + settled_externally_minor
                          and (due_date <= :h or early_discount_until >= :v)
                        order by party_id, due_date, bill_date, number
                        """)
                .param("e", entityId).param("c", currency).param("h", horizonDate).param("v", value)
                .query(BillRow::map).list();
        Map<UUID, List<BillRow>> byParty = new LinkedHashMap<>();
        for (BillRow b : bills) {
            byParty.computeIfAbsent(b.partyId(), k -> new ArrayList<>()).add(b);
        }
        for (Map.Entry<UUID, List<BillRow>> e : byParty.entrySet()) {
            Party party = s.party(e.getKey());
            JsonNode terms = s.partyPayables(party);
            List<BillRow> partyBills = new ArrayList<>();
            for (BillRow b : e.getValue()) {
                if (b.onHold()) {
                    skip(skipped, party, "ON_HOLD", List.of(b), b.openMinor());
                } else {
                    partyBills.add(b);
                }
            }
            long open = partyBills.stream().mapToLong(BillRow::openMinor).sum();
            if (partyBills.isEmpty()) {
                continue;
            }
            if (terms.path("onHold").asBoolean(false)) {
                skip(skipped, party, "ON_HOLD", partyBills, open);
                continue;
            }
            String method = "EMPLOYEE".equals(party.kind().name()) ? "TRANSFER"
                    : terms.path("defaultMethod").asString("TRANSFER");
            UUID bankAccount = null;
            if ("TRANSFER".equals(method)) {
                Optional<String> reason = bankReason(party.id(), currency);
                if (reason.isPresent()) {
                    skip(skipped, party, reason.get(), partyBills, open);
                    continue;
                }
                bankAccount = activeAccount(party.id(), currency);
            }
            Draft d = new Draft(s.array());
            d.partyId = party.id();
            d.partyName = party.nameEn();
            d.method = method;
            d.priority = terms.path("priority").asInt(9);
            d.bankAccountId = bankAccount;
            long positiveNetBase = 0;
            ObjectNode largest = null;
            for (BillRow b : partyBills) {
                long amount = b.openMinor();
                long discount = b.earlyDiscountUntil() != null && !value.isAfter(b.earlyDiscountUntil())
                        ? share(b.earlyDiscountMinor(), amount, b.totalMinor()) : 0;
                ObjectNode a = d.allocations.addObject().put("billId", b.id().toString())
                        .put("openItemKey", b.openItemKey())
                        .put("accountKey", b.isClaim() ? "EMPLOYEE_PAYABLES" : "ACCOUNTS_PAYABLE")
                        .put("amountMinor", amount).put("discountMinor", discount).put("whtMinor", 0);
                d.gross += amount;
                d.discount += discount;
                d.billIds.add(b.id());
                if (!b.isClaim() && b.netMinor() >= whtMinBase) {
                    positiveNetBase += share(b.netMinor(), amount, b.totalMinor());
                }
                if (largest == null || amount > largest.path("amountMinor").asLong()) {
                    largest = a;
                }
                if (d.earliestDue == null || b.dueDate().isBefore(d.earliestDue)) {
                    d.earliestDue = b.dueDate();
                }
            }
            // 4. netting: credit notes, oldest first, up to the bills' total
            List<BillRow> credits = s.jdbc.sql("select " + BillRow.COLUMNS + """
                             from payables.bill
                            where entity_id = :e and party_id = :p and currency = :c and kind = 'CREDIT_NOTE'
                              and state in ('APPROVED', 'PARTIALLY_PAID') and scheduled_run_id is null
                              and total_minor > allocated_minor + settled_externally_minor
                            order by bill_date, number
                            """)
                    .param("e", entityId).param("p", party.id()).param("c", currency).query(BillRow::map).list();
            long creditBase = 0;
            for (BillRow cn : credits) {
                long take = Math.min(cn.openMinor(), d.gross);
                if (take <= 0) {
                    break;
                }
                d.allocations.addObject().put("billId", cn.id().toString()).put("openItemKey", cn.openItemKey())
                        .put("accountKey", "ACCOUNTS_PAYABLE").put("amountMinor", -take).put("discountMinor", 0)
                        .put("whtMinor", 0);
                d.gross -= take;
                d.billIds.add(cn.id());
                creditBase += share(cn.netMinor(), take, cn.totalMinor());
            }
            // 4b. the vendor's open prepayments, oldest first (withholding stays on the bills' net: none was withheld
            // when the prepayment was paid)
            for (PaymentRow pre : s.jdbc.sql(PaymentRow.SELECT + """
                             where p.entity_id = :e and p.party_id = :p and p.currency = :c and p.kind = 'PREPAYMENT'
                              and p.state = 'CLEARED'
                              and p.amount_minor > p.advance_settled_minor + p.advance_returned_minor
                            order by p.cleared_on, p.number for update of p
                            """)
                    .param("e", entityId).param("p", party.id()).param("c", currency).query(PaymentRow::map).list()) {
                long take = Math.min(pre.advanceOpenMinor() - payments.scheduledAgainst(pre.advanceKey()), d.gross);
                if (take > 0) {
                    d.allocations.addObject().putNull("billId").put("openItemKey", pre.advanceKey())
                            .put("accountKey", "SUPPLIER_ADVANCES").put("amountMinor", -take).put("discountMinor", 0)
                            .put("whtMinor", 0);
                    d.gross -= take;
                }
            }
            // 5. withholding on the bills' net minus the credit notes' net
            String whtCode = "EMPLOYEE".equals(party.kind().name()) ? null : terms.path("whtTaxCode").asString(null);
            long base = positiveNetBase - creditBase;
            if (whtCode != null && base > 0 && largest != null) {
                long wht = PaySupport.bp(base, coding.whtBp(whtCode, value));
                if (wht > 0) {
                    largest.put("whtMinor", wht).put("whtBaseMinor", base).put("whtTaxCode", whtCode);
                    d.wht = wht;
                }
            }
            if (d.amount() <= 0) {
                skip(skipped, party, "NET_NOT_POSITIVE", partyBills, d.amount());
                continue;
            }
            if ("CHEQUE".equals(method)) {
                d.chequeDate = "DUE_DATE".equals(terms.path("chequeDate").asString("VALUE_DATE"))
                        && d.earliestDue != null && d.earliestDue.isAfter(value) ? d.earliestDue : value;
            }
            drafts.add(d);
        }

        // 1b. approved payments outside runs (tax, prepayments, advances by transfer)
        List<PaymentRow> outside = s.jdbc.sql(PaymentRow.SELECT + """
                         where p.entity_id = :e and p.state = 'APPROVED' and p.run_id is null
                          and p.method in ('TRANSFER', 'CHEQUE') and p.currency = :c and p.kind <> 'REFUND'
                          and (p.needed_by is null or p.needed_by <= :h)
                        order by p.needed_by, p.number
                        """)
                .param("e", entityId).param("c", currency).param("h", horizonDate).query(PaymentRow::map).list();
        for (PaymentRow p : outside) {
            Party party = s.party(p.partyId());
            UUID bankAccount = null;
            if ("TRANSFER".equals(p.method())) {
                Optional<String> reason = bankReason(party.id(), currency);
                if (reason.isPresent()) {
                    skip(skipped, party, reason.get(), List.of(), p.amountMinor());
                    continue;
                }
                bankAccount = activeAccount(party.id(), currency);
            }
            Draft d = new Draft((ArrayNode) s.read(p.allocations()));
            d.existingPaymentId = p.id();
            d.kind = p.kind();
            d.partyId = party.id();
            d.partyName = party.nameEn();
            d.method = p.method();
            d.priority = s.partyPayables(party).path("priority").asInt(9);
            d.earliestDue = p.neededBy();
            d.bankAccountId = bankAccount;
            d.gross = p.amountMinor();
            d.chequeDate = "CHEQUE".equals(p.method()) ? value : null;
            drafts.add(d);
        }

        // 1c. approved TRANSFER refunds without a payment
        s.jdbc.sql("""
                        select id, order_id, number, total_minor, approved_on from commerce.v_customer_refund
                        where entity_id = :e and state = 'APPROVED' and method = 'TRANSFER' and payment_id is null
                          and currency = :c order by approved_on, number
                        """)
                .param("e", entityId).param("c", currency)
                .query((rs, n) -> {
                    Draft d = new Draft(s.array());
                    d.kind = "REFUND";
                    d.method = "TRANSFER";
                    d.refundId = rs.getObject("id", UUID.class);
                    d.partyName = "Refund " + rs.getString("number");
                    d.priority = 1;
                    d.earliestDue = rs.getObject("approved_on", LocalDate.class);
                    d.gross = rs.getLong("total_minor");
                    d.allocations.addObject().putNull("billId")
                            .put("openItemKey", "REFUND:" + rs.getObject("order_id", UUID.class))
                            .put("accountKey", "REFUNDS_PAYABLE").put("amountMinor", d.gross).put("discountMinor", 0)
                            .put("whtMinor", 0);
                    return drafts.add(d);
                })
                .list();

        // 7. priority and floor
        drafts.sort(Comparator.comparingInt((Draft d) -> d.priority)
                .thenComparing(d -> d.earliestDue == null ? LocalDate.MAX : d.earliestDue)
                .thenComparing(d -> d.partyName == null ? "" : d.partyName));
        long inFlight = s.jdbc.sql("""
                        select coalesce(sum(amount_minor), 0) from payables.payment
                        where money_account_id = :m and ((method = 'TRANSFER' and state = 'SENT')
                              or (method = 'CHEQUE' and state = 'SENT'))
                        """).param("m", account.id()).query(Long.class).single();
        long available = account.statementBalance() - inFlight - account.floorMinor();
        ArrayNode deferred = s.array();
        long cumulative = 0;
        List<Draft> included = new ArrayList<>();
        for (Draft d : drafts) {
            long amount = d.amount();
            if (cumulative + amount > available) {
                deferred.addObject().put("partyId", d.partyId == null ? null : d.partyId.toString())
                        .put("partyName", d.partyName).put("reason", "FLOOR").put("amountMinor", amount);
                continue;
            }
            cumulative += amount;
            included.add(d);
        }

        // 8. write the run, its payments, and schedule the bills
        String number = s.nextNumber(entityId, "RUN", "payables.payment_run", today);
        UUID user = s.userId();
        s.jdbc.sql("""
                        insert into payables.payment_run (id, tenant_id, entity_id, number, state, money_account_id,
                            currency, proposed_on, value_date, horizon_business_days, horizon_date, floor_minor,
                            projected_balance_minor, prepared_by)
                        values (:id, :t, :e, :number, 'DRAFT', :m, :c, :today, :v, :n, :h, :floor, :projected, :u)
                        """)
                .param("id", runId).param("t", s.tenantId()).param("e", entityId).param("number", number)
                .param("m", account.id()).param("c", currency).param("today", today).param("v", value)
                .param("n", days).param("h", horizonDate).param("floor", account.floorMinor())
                .param("projected", account.statementBalance() - inFlight - cumulative).param("u", user).update();
        ArrayNode includedIds = s.array();
        for (Draft d : included) {
            UUID paymentId = writePayment(entityId, runId, number, account, d, user);
            includedIds.add(paymentId.toString());
        }
        ObjectNode proposal = s.object();
        proposal.set("included", includedIds);
        proposal.set("skipped", skipped);
        proposal.set("deferredByFloor", deferred);
        proposal.set("nothingToPay", s.array());
        s.jdbc.sql("update payables.payment_run set proposal = cast(:p as jsonb) where id = :id")
                .param("p", s.write(proposal)).param("id", runId).update();
        recomputeTotals(runId);
        s.audit(entityId, "run.proposed", "payment_run", runId, "Proposed " + number,
                PaySupport.data("number", number, "payments", included.size(), "skipped", skipped.size(),
                        "deferred", deferred.size()));
        return runId;
    }

    private UUID writePayment(UUID entityId, UUID runId, String runNumber, MoneyAccount account, Draft d, UUID user) {
        if (d.existingPaymentId != null) {
            s.jdbc.sql("""
                            update payables.payment set state = 'SCHEDULED', run_id = :r, money_account_id = :m,
                                party_bank_account_id = :b, cheque_date = :cd, version = version + 1 where id = :id
                            """)
                    .param("r", runId).param("m", account.id()).param("b", d.bankAccountId)
                    .param("cd", d.chequeDate).param("id", d.existingPaymentId).update();
            return d.existingPaymentId;
        }
        UUID id = Ids.newId();
        String number = s.nextNumber(entityId, "PAY", "payables.payment", s.today());
        s.jdbc.sql("""
                        insert into payables.payment (id, tenant_id, entity_id, number, kind, method, state, party_id,
                            refund_id, run_id, money_account_id, party_bank_account_id, currency, gross_minor,
                            discount_minor, wht_minor, amount_minor, cheque_date, end_to_end_id, requested_by,
                            allocations)
                        values (:id, :t, :e, :number, :kind, :method, 'SCHEDULED', :party, :refund, :run, :m, :b, :c,
                                :gross, :discount, :wht, :amount, :cd, :e2e, :u, cast(:alloc as jsonb))
                        """)
                .param("id", id).param("t", s.tenantId()).param("e", entityId).param("number", number)
                .param("kind", d.kind).param("method", d.method).param("party", d.partyId).param("refund", d.refundId)
                .param("run", runId).param("m", account.id()).param("b", d.bankAccountId)
                .param("c", account.currency()).param("gross", d.gross).param("wht", d.wht)
                .param("discount", d.discount).param("amount", d.amount()).param("cd", d.chequeDate)
                .param("e2e", "TRANSFER".equals(d.method) ? number : null).param("u", user)
                .param("alloc", s.write(d.allocations)).update();
        for (UUID billId : d.billIds) {
            s.jdbc.sql("""
                            update payables.bill set state = 'SCHEDULED', scheduled_run_id = :r, version = version + 1
                            where id = :id""").param("r", runId).param("id", billId).update();
        }
        if (d.refundId != null) {
            payments.refundChanged(payments.require(id, false), s.today());
        }
        return id;
    }

    private void recomputeTotals(UUID runId) {
        s.jdbc.sql("""
                        update payables.payment_run r set
                            transfer_total_minor = x.transfers, cheque_total_minor = x.cheques,
                            total_minor = x.transfers + x.cheques, payment_count = x.n
                        from (select coalesce(sum(amount_minor) filter (where method = 'TRANSFER'), 0) as transfers,
                                     coalesce(sum(amount_minor) filter (where method = 'CHEQUE'), 0) as cheques,
                                     count(*) as n
                              from payables.payment where run_id = :r and state <> 'CANCELLED') x
                        where r.id = :r
                        """).param("r", runId).update();
    }

    private Optional<String> bankReason(UUID partyId, String currency) {
        List<String> states = s.jdbc.sql("""
                        select state from public.v_party_bank_account where party_id = :p
                          and (state in ('REQUESTED', 'VERIFIED', 'APPROVED', 'COOLING_OFF')
                               or (state = 'ACTIVE' and currency = :c))""")
                .param("p", partyId).param("c", currency).query(String.class).list();
        if (states.stream().anyMatch(x -> !"ACTIVE".equals(x))) {
            return Optional.of("PENDING_BANK_CHANGE");
        }
        return states.contains("ACTIVE") ? Optional.empty() : Optional.of("NO_ACTIVE_BANK_ACCOUNT");
    }

    private UUID activeAccount(UUID partyId, String currency) {
        return s.jdbc.sql("""
                        select id from public.v_party_bank_account where party_id = :p and currency = :c
                          and state = 'ACTIVE'""")
                .param("p", partyId).param("c", currency).query(UUID.class).optional().orElse(null);
    }

    private static void skip(ArrayNode skipped, Party party, String reason, List<BillRow> bills, long amount) {
        ObjectNode o = skipped.addObject().put("partyId", party.id().toString()).put("partyName", party.nameEn())
                .put("partyCode", party.code()).put("reason", reason).put("amountMinor", amount);
        ArrayNode ids = o.putArray("billIds");
        bills.forEach(b -> ids.add(b.id().toString()));
    }

    /** {@code net * part / total}, rounded half up (the item's net share of what the payment settles). */
    static long share(long net, long part, long total) {
        if (total == 0) {
            return 0;
        }
        return (net * part * 2 + total) / (total * 2);
    }

    // --- B7 update ----------------------------------------------------------------------------------------------------

    @Transactional
    public void adjust(UUID runId, String ifMatch, List<UUID> excludePaymentIds, List<UUID> excludeBillIds) {
        RunRow run = require(runId, true);
        PaySupport.checkVersion(ifMatch, run.version());
        if (!"DRAFT".equals(run.state())) {
            throw PaySupport.illegal("Payment run", run.state(), "DRAFT");
        }
        requirePreparer(run);
        List<UUID> excluded = new ArrayList<>(excludePaymentIds == null ? List.of() : excludePaymentIds);
        if (excludeBillIds != null) {
            for (UUID billId : excludeBillIds) {
                s.jdbc.sql("""
                                select id from payables.payment where run_id = :r
                                  and allocations @> jsonb_build_array(jsonb_build_object('billId', cast(:b as text)))
                                """).param("r", runId).param("b", billId.toString()).query(UUID.class).list()
                        .forEach(excluded::add);
            }
        }
        for (UUID paymentId : excluded) {
            PaymentRow p = payments.require(paymentId, true);
            if (runId.equals(p.runId())) {
                release(p, false);
            }
        }
        recomputeTotals(runId);
        s.jdbc.sql("update payables.payment_run set version = version + 1 where id = :id").param("id", runId)
                .update();
        s.audit(run.entityId(), "run.adjusted", "payment_run", runId, "Adjusted " + run.number(),
                PaySupport.data("excludedPayments", excluded.size()));
    }

    /** Takes a payment out of its run: bill and refund payments are deleted, others go back to APPROVED. */
    private void release(PaymentRow p, boolean cancelled) {
        if ("BILL".equals(p.kind()) || "REFUND".equals(p.kind())) {
            s.jdbc.sql("delete from payables.payment where id = :id").param("id", p.id()).update();
            for (JsonNode a : s.read(p.allocations())) {
                if (a.hasNonNull("billId")) {
                    UUID billId = UUID.fromString(a.get("billId").asString());
                    s.jdbc.sql("""
                                    update payables.bill set state = case when cleared_minor + settled_externally_minor > 0
                                        then 'PARTIALLY_PAID' else 'APPROVED' end, scheduled_run_id = null,
                                        version = version + 1 where id = :id and state = 'SCHEDULED'""")
                            .param("id", billId).update();
                }
            }
            if (p.refundId() != null) {
                payments.refundChanged(new PaymentRow(p.id(), p.entityId(), p.number(), p.kind(), p.method(),
                        "CANCELLED", p.partyId(), p.refundId(), null, null, null, null, p.currency(), 0, 0, 0, 0,
                        null, null, null, null, null, null, null, null, "[]", 0, 0, null, null, "[]", 0), s.today());
            }
        } else {
            s.jdbc.sql("""
                            update payables.payment set state = 'APPROVED', run_id = null, cheque_number = null,
                                version = version + 1 where id = :id""").param("id", p.id()).update();
        }
    }

    // --- B8 transitions -----------------------------------------------------------------------------------------------

    @Transactional
    public void transition(UUID runId, String ifMatch, String to, String fileSha256, String reason) {
        RunRow run = require(runId, true);
        PaySupport.checkVersion(ifMatch, run.version());
        switch (to == null ? "" : to) {
            case "SUBMITTED" -> submit(run);
            case "FILE_GENERATED" -> generateFiles(run);
            case "RELEASED" -> releaseRun(run, fileSha256);
            case "CANCELLED" -> cancel(run, reason);
            default -> throw PaySupport.unprocessable("invalid_transition", "Unknown target " + to + ".");
        }
    }

    private void requirePermission(Permission permission) {
        if (!s.has(permission)) {
            throw DomainException.forbidden("forbidden", "This step needs " + permission.wire() + ".");
        }
    }

    /** SEC-A5: one person prepares a run from proposal to submission, so the approver and the releaser are others. */
    private void requirePreparer(RunRow run) {
        if (!s.userId().equals(run.preparedBy())) {
            throw sod("run_preparer_only", "Only whoever proposed the run changes or submits it; cancel it and "
                    + "propose your own.");
        }
    }

    void requireNotPreparer(ApprovalRequestView request, UUID deciderId) {
        if (deciderId.equals(require(request.subjectId(), false).preparedBy())) {
            throw sod("maker_cannot_decide", "You prepared this run, so someone else has to decide it.");
        }
    }

    /** M10: the refund's own state is read again; the job that mirrors payment states to refunds is asynchronous. */
    private void requireRefundsApproved(List<PaymentRow> list) {
        for (PaymentRow p : list) {
            if (p.refundId() != null && !s.jdbc.sql("select state from commerce.v_customer_refund where id = :id")
                    .param("id", p.refundId()).query(String.class).optional().filter("APPROVED"::equals).isPresent()) {
                throw PaySupport.conflict("refund_not_approved", p.number() + " pays a refund that is no longer "
                        + "approved; cancel the run and propose it again.", Map.of("paymentId", p.id().toString()));
            }
        }
    }

    private void submit(RunRow run) {
        requirePermission(Permission.RUNS_PREPARE);
        if (!"DRAFT".equals(run.state())) {
            throw PaySupport.illegal("Payment run", run.state(), "PROPOSED");
        }
        requirePreparer(run);
        int count = s.jdbc.sql("select count(*) from payables.payment where run_id = :r").param("r", run.id())
                .query(Integer.class).single();
        if (count == 0) {
            throw PaySupport.unprocessable("run_empty", "The run has no payments.");
        }
        s.jdbc.sql("""
                        update payables.payment_run set state = 'PROPOSED', submitted_at = :now, version = version + 1
                        where id = :id""").param("now", s.now()).param("id", run.id()).update();
        Money total = Money.of(run.totalMinor(), run.currency());
        ApprovalRef ref = approvals.open(new OpenApproval(run.entityId(), ApprovalSubjectTypes.PAYMENT_RUN, run.id(),
                s.userId(), total, run.number() + " " + total.format(),
                s.object().put("number", run.number()).put("payments", count)));
        s.jdbc.sql("update payables.payment_run set approval_request_id = :r where id = :id")
                .param("r", ref.requestId()).param("id", run.id()).update();
        s.audit(run.entityId(), "run.submitted", "payment_run", run.id(), "Submitted " + run.number(),
                PaySupport.data("from", "DRAFT", "to", "PROPOSED", "approvalRequestId", ref.requestId()));
    }

    void approved(ApprovalRequestView request) {
        RunRow run = require(request.subjectId(), true);
        if (!"PROPOSED".equals(run.state())) {
            throw PaySupport.illegal("Payment run", run.state(), "APPROVED");
        }
        s.jdbc.sql("""
                        update payables.payment_run set state = 'APPROVED', approved_at = :now, version = version + 1
                        where id = :id""").param("now", s.now()).param("id", run.id()).update();
        s.audit(run.entityId(), "run.approved", "payment_run", run.id(), "Approved " + run.number(),
                PaySupport.data("from", "PROPOSED", "to", "APPROVED"));
    }

    void rejected(ApprovalRequestView request, String reason) {
        RunRow run = require(request.subjectId(), true);
        if (!"PROPOSED".equals(run.state())) {
            return;
        }
        s.jdbc.sql("""
                        update payables.payment_run set state = 'DRAFT', approval_request_id = null,
                            version = version + 1 where id = :id""").param("id", run.id()).update();
        s.audit(run.entityId(), "run.rejected", "payment_run", run.id(), "Rejected " + run.number() + ": " + reason,
                PaySupport.data("from", "PROPOSED", "to", "DRAFT", "reason", reason));
    }

    private void generateFiles(RunRow run) {
        requirePermission(Permission.PAYMENTS_RELEASE);
        if (!Set.of("APPROVED", "FILE_GENERATED").contains(run.state())) {
            throw PaySupport.illegal("Payment run", run.state(), "FILE_GENERATED");
        }
        MoneyAccount account = payments.moneyAccount(run.moneyAccountId());
        List<PaymentRow> list = s.jdbc.sql(PaymentRow.SELECT + " where p.run_id = :r order by p.number")
                .param("r", run.id()).query(PaymentRow::map).list();
        boolean hasRefund = list.stream().anyMatch(p -> p.refundId() != null);
        if (hasRefund && !s.has(Permission.REFUNDS_PAY)) {
            throw DomainException.forbidden("refunds_pay_required", "Paying refunds needs refunds:pay.");
        }
        requireRefundsApproved(list);
        // cheque numbers, in payment order
        long next = s.jdbc.sql("""
                        select max(cheque_number::bigint) from payables.payment
                        where money_account_id = :m and cheque_number ~ '^[0-9]+$'""")
                .param("m", account.id()).query(Long.class).optional()
                .map(x -> x + 1).orElse(account.firstChequeNumber() == null ? 1L : account.firstChequeNumber());
        List<PaymentFiles.Line> transfers = new ArrayList<>();
        List<PaymentFiles.Line> cheques = new ArrayList<>();
        for (PaymentRow p : list) {
            String reference = references(p);
            if ("CHEQUE".equals(p.method())) {
                String chequeNumber = p.chequeNumber();
                if (chequeNumber == null) {
                    chequeNumber = Long.toString(next++);
                    s.jdbc.sql("update payables.payment set cheque_number = :n where id = :id")
                            .param("n", chequeNumber).param("id", p.id()).update();
                }
                cheques.add(new PaymentFiles.Line(p.number(), payeeName(p), null, null, p.amountMinor(),
                        p.currency(), reference, chequeNumber, p.chequeDate() == null ? run.valueDate()
                        : p.chequeDate()));
            } else {
                String iban;
                String bic = null;
                String name = payeeName(p);
                if (p.refundId() != null) {
                    PlatformSeams.RefundPayee payee = seams.refundPayee(p.refundId());
                    iban = payee.account();
                    bic = payee.bic();
                    name = payee.name() == null ? name : payee.name();
                } else {
                    if (p.partyBankAccountId() == null) {
                        throw PaySupport.conflict("bank_account_not_active", "A payee has no ACTIVE bank account.");
                    }
                    iban = seams.decryptIban(p.partyBankAccountId());
                    bic = s.jdbc.sql("select bic from public.v_party_bank_account where id = :id")
                            .param("id", p.partyBankAccountId()).query(String.class).optional().orElse(null);
                    s.audit(run.entityId(), "bankaccount.decrypted", "party_bank_account", p.partyBankAccountId(),
                            "IBAN read for " + run.number(), PaySupport.data("runId", run.id()));
                }
                transfers.add(new PaymentFiles.Line(p.number(), name, iban, bic, p.amountMinor(), p.currency(),
                        reference, null, null));
            }
        }
        int version = run.fileVersion() + 1;
        OffsetDateTime now = OffsetDateTime.ofInstant(s.clock.instant(), s.entity(run.entityId()).timeZone() == null
                ? java.time.ZoneId.of("Africa/Cairo") : java.time.ZoneId.of(s.entity(run.entityId()).timeZone()));
        PaymentFiles.Debtor debtor = new PaymentFiles.Debtor(s.entity(run.entityId()).nameEn(), account.iban(),
                account.bic(), account.name());
        ArrayNode files = (ArrayNode) s.read(run.files());
        for (JsonNode f : files) {
            if (f.path("voidedAt").isNull() || f.path("voidedAt").isMissingNode()) {
                ((ObjectNode) f).put("voidedAt", now.toString()).put("voidedBy", s.userId().toString());
            }
        }
        UUID user = s.userId();
        if (!transfers.isEmpty()) {
            if (account.iban() == null) {
                throw PaySupport.unprocessable("money_account_iban_missing", "The paying account has no IBAN.");
            }
            String format = "BANK_CSV".equals(account.fileFormat()) ? "BANK_CSV" : "PAIN_001";
            byte[] bytes = "BANK_CSV".equals(format) ? PaymentFiles.bankCsv(run.valueDate(), debtor, transfers)
                    : PaymentFiles.pain001(run.number(), version, now, run.valueDate(), debtor, transfers);
            files.add(store(run, version, format, bytes, user, now));
        }
        if (!cheques.isEmpty()) {
            files.add(store(run, version, "CHEQUE_LIST", PaymentFiles.chequeList(cheques), user, now));
        }
        s.jdbc.sql("""
                        update payables.payment_run set state = 'FILE_GENERATED', files = cast(:f as jsonb),
                            file_version = :v, version = version + 1 where id = :id""")
                .param("f", s.write(files)).param("v", version).param("id", run.id()).update();
        String sha = currentFile(files).map(f -> f.path("sha256Hex").asString()).orElse(null);
        s.audit(run.entityId(), "run.file_generated", "payment_run", run.id(),
                "Generated file v" + version + " of " + run.number(), PaySupport.data("version", version,
                        "sha256", sha));
    }

    private ObjectNode store(RunRow run, int version, String format, byte[] bytes, UUID user, OffsetDateTime now) {
        String ext = "PAIN_001".equals(format) ? ".xml" : ".csv";
        DocumentRef ref = documents.store(new NewDocument(run.entityId(), DocumentKind.PAYMENT_FILE, "payment_run",
                run.id(),
                "payment_run:" + run.id() + ":v" + version + ":" + format,
                run.number() + "-v" + version + "-" + format.toLowerCase().replace('_', '-') + ext,
                "PAIN_001".equals(format) ? "application/xml" : "text/csv",
                s.object().put("format", format).put("version", version)), bytes);
        String sha = PaymentFiles.sha256Hex(bytes);
        ObjectNode f = s.object().put("version", version).put("format", format)
                .put("documentId", ref.id().toString()).put("sha256Hex", sha).put("generatedBy", user.toString())
                .put("generatedAt", now.toString());
        f.putNull("voidedBy");
        f.putNull("voidedAt");
        return f;
    }

    /** The file the release command must confirm: the transfer file of the latest version, else its cheque list. */
    static Optional<JsonNode> currentFile(JsonNode files) {
        JsonNode best = null;
        for (JsonNode f : files) {
            if (!f.path("voidedAt").isNull() && !f.path("voidedAt").isMissingNode()) {
                continue;
            }
            if (best == null || !"CHEQUE_LIST".equals(f.path("format").asString())) {
                best = f;
            }
        }
        return Optional.ofNullable(best);
    }

    private void releaseRun(RunRow run, String fileSha256) {
        requirePermission(Permission.PAYMENTS_RELEASE);
        if (!"FILE_GENERATED".equals(run.state())) {
            throw PaySupport.illegal("Payment run", run.state(), "RELEASED");
        }
        UUID user = s.userId();
        if (user.equals(run.preparedBy())) {
            throw sod("releaser_prepared_run", "Whoever prepared the run cannot release it.");
        }
        boolean decided = run.approvalRequestId() != null && s.jdbc.sql("""
                        select exists (select 1 from public.v_approval_decision
                                       where request_id = :r and decided_by = :u)""")
                .param("r", run.approvalRequestId()).param("u", user).query(Boolean.class).single();
        if (decided) {
            throw sod("releaser_approved_run", "Whoever approved the run cannot release it.");
        }
        if (run.approvalRequestId() != null && s.jdbc.sql("""
                        select exists (select 1 from approval_request where id = :r and maker_id = :u)""")
                .param("r", run.approvalRequestId()).param("u", user).query(Boolean.class).single()) {
            throw sod("releaser_submitted_run", "Whoever submitted the run cannot release it.");
        }
        s.requireWithinCap(Permission.PAYMENTS_RELEASE, run.entityId(), run.totalMinor(), run.currency());
        seams.requireStepUp();
        if (fileSha256 == null || fileSha256.isBlank()) {
            throw PaySupport.unprocessable("file_sha256_required", "Confirm the SHA-256 of the file you release.");
        }
        String current = currentFile(s.read(run.files())).map(f -> f.path("sha256Hex").asString()).orElse("");
        if (!current.equalsIgnoreCase(fileSha256.strip())) {
            throw PaySupport.conflict("file_changed", "The file changed since you checked it; generate it again.",
                    Map.of("currentSha256", current));
        }
        MoneyAccount account = payments.moneyAccount(run.moneyAccountId());
        List<PaymentRow> list = s.jdbc.sql(PaymentRow.SELECT + " where p.run_id = :r and p.state = 'SCHEDULED'"
                + " order by p.number for update of p").param("r", run.id()).query(PaymentRow::map).list();
        requireRefundsApproved(list);
        LocalDate today = s.today();
        s.jdbc.sql("""
                        update payables.payment_run set state = 'RELEASED', released_by = :u, released_at = :now,
                            released_on = :d, released_file_sha256 = :sha, version = version + 1 where id = :id""")
                .param("u", user).param("now", s.now()).param("d", today).param("sha", current.toLowerCase()).param("id", run.id()).update();
        for (PaymentRow p : list) {
            s.jdbc.sql("""
                            update payables.payment set state = 'SENT', released_on = :d, sent_at = :now,
                                version = version + 1 where id = :id""")
                    .param("now", s.now()).param("d", today).param("id", p.id()).update();
            PaymentRow sent = payments.require(p.id(), false);
            payments.submitReleased(sent, account, today);
            payments.settlePrepayments(sent, 1);
            if (sent.refundId() != null) {
                payments.refundChanged(sent, today);
            }
        }
        s.audit(run.entityId(), "run.released", "payment_run", run.id(), "Released " + run.number(),
                PaySupport.data("from", "FILE_GENERATED", "to", "RELEASED", "sha256", current,
                        "payments", list.size()));
    }

    private static DomainException sod(String rule, String message) {
        return new DomainException("segregation_of_duties", message, HttpStatus.CONFLICT, Map.of("rule", rule));
    }

    private void cancel(RunRow run, String reason) {
        if (Set.of("DRAFT", "PROPOSED").contains(run.state())) {
            requirePermission(Permission.RUNS_PREPARE);
        } else if (Set.of("APPROVED", "FILE_GENERATED").contains(run.state())) {
            requirePermission(Permission.PAYMENTS_RELEASE);
        } else {
            throw PaySupport.illegal("Payment run", run.state(), "CANCELLED");
        }
        if (reason == null || reason.isBlank()) {
            throw PaySupport.unprocessable("reason_required", "Give a reason to cancel the run.");
        }
        if ("PROPOSED".equals(run.state()) && run.approvalRequestId() != null) {
            approvals.findPending(ApprovalSubjectTypes.PAYMENT_RUN, run.id())
                    .ifPresent(a -> approvals.cancel(a.id(), "Run cancelled"));
        }
        List<PaymentRow> list = s.jdbc.sql(PaymentRow.SELECT + " where p.run_id = :r for update of p")
                .param("r", run.id()).query(PaymentRow::map).list();
        for (PaymentRow p : list) {
            release(p, true);
        }
        ArrayNode files = (ArrayNode) s.read(run.files());
        for (JsonNode f : files) {
            if (f.path("voidedAt").isNull() || f.path("voidedAt").isMissingNode()) {
                ((ObjectNode) f).put("voidedAt", s.clock.instant().toString()).put("voidedBy", s.userId().toString());
            }
        }
        s.jdbc.sql("""
                        update payables.payment_run set state = 'CANCELLED', cancelled_by = :u, cancel_reason = :r,
                            files = cast(:f as jsonb), version = version + 1 where id = :id""")
                .param("u", s.userId()).param("r", reason).param("f", s.write(files)).param("id", run.id()).update();
        recomputeTotals(run.id());
        s.audit(run.entityId(), "run.cancelled", "payment_run", run.id(), "Cancelled " + run.number() + ": " + reason,
                PaySupport.data("from", run.state(), "to", "CANCELLED", "reason", reason));
    }

    // --- helpers --------------------------------------------------------------------------------------------------------

    private String payeeName(PaymentRow p) {
        if (p.partyId() == null) {
            return "Customer refund " + p.number();
        }
        return s.party(p.partyId()).nameEn();
    }

    /** The invoice numbers a payment settles (remittance text, 140 characters). */
    String references(PaymentRow p) {
        List<String> refs = new ArrayList<>();
        for (JsonNode a : s.read(p.allocations())) {
            if (a.hasNonNull("billId")) {
                s.jdbc.sql("select coalesce(vendor_invoice_number, number) from payables.bill where id = :id")
                        .param("id", UUID.fromString(a.get("billId").asString())).query(String.class).optional()
                        .ifPresent(refs::add);
            } else {
                refs.add(payments.keyLabel(a.path("openItemKey").asString()));
            }
        }
        String joined = String.join(" ", refs);
        return joined.isBlank() ? p.number() : joined;
    }
}
