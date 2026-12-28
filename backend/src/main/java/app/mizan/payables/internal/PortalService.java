package app.mizan.payables.internal;

import app.mizan.payables.portal.PortalBills;
import app.mizan.payables.portal.PortalMe;
import app.mizan.payables.portal.PortalPayments;
import app.mizan.payables.portal.PortalRequestCommand;
import app.mizan.payables.portal.PortalRequestResult;
import app.mizan.payables.portal.PortalSpend;
import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.DocumentRef;
import app.mizan.platform.party.Party;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.security.Permission;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.web.DomainException;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The employee and supplier portal (r2a 6.4 Q1-Q5). Every read goes through the portal fence (the session's party,
 * plus a line manager's team on payables tables); the party always comes from the session, never the request.
 */
@Service
public class PortalService {

    private final PaySupport s;
    private final BillService bills;
    private final PaymentService payments;
    private final RemittanceService advice;
    private final PayablesCommands commands;
    private final PlatformSeams seams;
    private final CurrentUser currentUser;

    PortalService(PaySupport s, BillService bills, PaymentService payments, RemittanceService advice,
            PayablesCommands commands, PlatformSeams seams, CurrentUser currentUser) {
        this.s = s;
        this.bills = bills;
        this.payments = payments;
        this.advice = advice;
        this.commands = commands;
        this.seams = seams;
        this.currentUser = currentUser;
    }

    UUID partyId() {
        return EntityScope.portalPartyId().orElseThrow(
                () -> DomainException.forbidden("portal_party_required", "This is a portal endpoint."));
    }

    UUID entityId() {
        List<UUID> entities = EntityScope.current();
        if (entities.isEmpty()) {
            throw DomainException.forbidden("entity_out_of_scope", "No legal entity in this session.");
        }
        return entities.get(0);
    }

    // --- Q1 -----------------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public PortalMe me() {
        Party party = s.party(partyId());
        UUID user = s.userId();
        List<JsonNode> accounts = s.jdbc.sql("""
                        select id, currency, bank_name, iban_last4, state, cooling_off_until, activated_on
                        from public.v_party_bank_account where party_id = :p order by created_at""".replace(
                        "order by created_at", "order by state, bank_name"))
                .param("p", party.id()).query().listOfRows().stream()
                .map(r -> (JsonNode) s.json.valueToTree(camel(r))).toList();
        boolean lineManager = s.jdbc.sql("select exists (select 1 from public.party where manager_user_id = :u)")
                .param("u", user).query(Boolean.class).single();
        long open = s.jdbc.sql("""
                        select coalesce(sum(case when kind = 'CREDIT_NOTE' then -1 else 1 end
                                            * (total_minor - cleared_minor - settled_externally_minor)), 0)
                        from payables.bill where party_id = :p
                          and state in ('APPROVED', 'SCHEDULED', 'PARTIALLY_PAID')""")
                .param("p", party.id()).query(Long.class).single();
        String currency = s.partyPayables(party).path("currency").asString("EGP");
        return new PortalMe(user, party.nameEn(), party.id(), party.kind().name(), party.nameEn(),
                currentUser.isAuthenticated() ? List.copyOf(permissions()) : List.of(), lineManager, accounts, open,
                currency);
    }

    private List<String> permissions() {
        List<String> out = new ArrayList<>();
        for (var p : app.mizan.platform.security.Permission.values()) {
            if (currentUser.has(p) && p.wire().startsWith("portal:")) {
                out.add(p.wire());
            }
        }
        return out;
    }

    /** The version a line manager decides against (the portal roles cannot read approval requests). */
    private Integer approvalVersion(UUID approvalRequestId) {
        return approvalRequestId == null ? null : s.jdbc.sql("select version from approval_request where id = :id")
                .param("id", approvalRequestId).query(Integer.class).optional().orElse(null);
    }

    // --- Q2 -----------------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public PortalSpend spend() {
        UUID me = partyId();
        List<JsonNode> advances = new ArrayList<>();
        List<JsonNode> claims = new ArrayList<>();
        List<JsonNode> team = new ArrayList<>();
        for (PaymentRow p : s.jdbc.sql(PaymentRow.SELECT + " where p.kind = 'ADVANCE' order by p.created_at desc")
                .query(PaymentRow::map).list()) {
            ObjectNode o = s.object().put("id", p.id().toString()).put("number", p.number()).put("state",
                            p.state()).put("amountMinor", p.amountMinor()).put("openMinor", p.advanceOpenMinor())
                    .put("purpose", p.purpose()).put("currency", p.currency())
                    .put("settled", "CLEARED".equals(p.state()) && p.advanceOpenMinor() == 0)
                    .put("approvalRequestId", p.approvalRequestId() == null ? null : p.approvalRequestId().toString());
            if (me.equals(p.partyId())) {
                advances.add(o);
            } else if ("REQUESTED".equals(p.state())) {
                team.add(o.put("kind", "ADVANCE").put("partyName", s.party(p.partyId()).nameEn())
                        .put("approvalVersion", approvalVersion(p.approvalRequestId())));
            }
        }
        for (Map<String, Object> b : s.jdbc.sql("""
                        select id, number, state, party_id, total_minor, currency, policy_flags::text as flags,
                               advance_payment_id, approval_request_id, version
                        from payables.bill where kind = 'EXPENSE_CLAIM' order by created_at desc""")
                .query().listOfRows()) {
            ObjectNode o = s.object().put("id", b.get("id").toString()).put("number", (String) b.get("number"))
                    .put("state", (String) b.get("state")).put("totalMinor", ((Number) b.get("total_minor")).longValue())
                    .put("currency", (String) b.get("currency"))
                    .put("approvalRequestId", b.get("approval_request_id") == null ? null
                            : b.get("approval_request_id").toString());
            o.set("policyFlags", s.read((String) b.get("flags")));
            if (me.equals(b.get("party_id"))) {
                claims.add(o);
            } else if ("SUBMITTED".equals(b.get("state"))) {
                team.add(o.put("kind", "EXPENSE_CLAIM")
                        .put("approvalVersion", approvalVersion((UUID) b.get("approval_request_id")))
                        .put("partyName", s.party((UUID) b.get("party_id")).nameEn()));
            }
        }
        return new PortalSpend(claims, advances, team);
    }

    // --- Q3 -----------------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public PortalBills bills(String view, LocalDate from, LocalDate to) {
        UUID me = partyId();
        if ("statement".equals(view)) {
            LocalDate f = from == null ? s.today().withDayOfYear(1) : from;
            LocalDate t = to == null ? s.today() : to;
            List<JsonNode> lines = new ArrayList<>();
            long balance = 0;
            for (Map<String, Object> r : s.jdbc.sql("""
                            select row_kind, document_date, open_item_key, txn_currency, debit_minor, credit_minor
                            from ledger.fn_party_statement(:p, :f, :t, array['BILL', 'EMP', 'ADV', 'SUPADV'])
                            order by row_kind desc, document_date, open_item_key""")
                    .param("p", me).param("f", f).param("t", t).query().listOfRows()) {
                long debit = ((Number) r.get("debit_minor")).longValue();
                long credit = ((Number) r.get("credit_minor")).longValue();
                balance += credit - debit;
                lines.add(s.object().put("rowKind", (String) r.get("row_kind"))
                        .put("date", r.get("document_date") == null ? null : r.get("document_date").toString())
                        .put("reference", reference((String) r.get("open_item_key")))
                        .put("debitMinor", debit).put("creditMinor", credit).put("balanceMinor", balance)
                        .put("currency", (String) r.get("txn_currency")));
            }
            return new PortalBills("statement", List.of(), lines);
        }
        List<JsonNode> rows = s.jdbc.sql("""
                        select b.id, b.number, b.vendor_invoice_number, b.bill_date, b.due_date, b.total_minor,
                               b.currency, b.state, b.paid_on, b.kind,
                               (select p.number from payables.payment p
                                where p.allocations @> jsonb_build_array(jsonb_build_object('billId', b.id::text))
                                  and p.state not in ('CANCELLED', 'FAILED', 'BOUNCED')
                                order by p.created_at desc limit 1) as payment_number
                        from payables.bill b where b.party_id = :p and b.kind <> 'EXPENSE_CLAIM'
                        order by b.bill_date desc, b.number""")
                .param("p", me).query().listOfRows().stream().map(r -> {
                    ObjectNode o = (ObjectNode) s.json.valueToTree(camel(r));
                    return (JsonNode) o.put("portalState", portalState((String) r.get("state")));
                }).toList();
        return new PortalBills("bills", rows, List.of());
    }

    private String reference(String openItemKey) {
        if (openItemKey == null) {
            return null;
        }
        int colon = openItemKey.indexOf(':');
        try {
            UUID id = UUID.fromString(openItemKey.substring(colon + 1));
            return s.jdbc.sql("""
                            select coalesce(vendor_invoice_number, number) from payables.bill where id = :id
                            union all select number from payables.payment where id = :id limit 1""")
                    .param("id", id).query(String.class).optional().orElse(openItemKey);
        } catch (IllegalArgumentException e) {
            return openItemKey;
        }
    }

    static String portalState(String state) {
        return switch (state) {
            case "DRAFT" -> "RECEIVED";
            case "SUBMITTED", "MANAGER_APPROVED", "RETURNED_FOR_INFO" -> "IN_REVIEW";
            case "APPROVED", "PARTIALLY_PAID" -> "APPROVED";
            case "SCHEDULED" -> "SCHEDULED";
            case "PAID" -> "PAID";
            case "REJECTED" -> "REJECTED";
            default -> "VOIDED";
        };
    }

    // --- Q4 -----------------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public PortalPayments payments() {
        UUID me = partyId();
        List<JsonNode> out = new ArrayList<>();
        for (PaymentRow p : s.jdbc.sql(PaymentRow.SELECT + " where p.party_id = :p order by p.created_at desc")
                .param("p", me).query(PaymentRow::map).list()) {
            ObjectNode o = s.object().put("id", p.id().toString()).put("number", p.number()).put("kind", p.kind())
                    .put("method", p.method()).put("state", p.state()).put("amountMinor", p.amountMinor())
                    .put("currency", p.currency()).put("runNumber", p.runNumber()).put("whtMinor", p.whtMinor())
                    .put("releasedOn", p.releasedOn() == null ? null : p.releasedOn().toString())
                    .put("clearedOn", p.clearedOn() == null ? null : p.clearedOn().toString())
                    .put("chequeNumber", p.chequeNumber())
                    .put("chequeDate", p.chequeDate() == null ? null : p.chequeDate().toString());
            o.set("advice", advice.advice(p));
            out.add(o);
        }
        return new PortalPayments(out);
    }

    // --- Q5 -----------------------------------------------------------------------------------------------------------

    @Transactional
    public PortalRequestResult request(PortalRequestCommand c, MultipartFile file, Map<String, MultipartFile> parts) {
        UUID me = partyId();
        UUID entityId = entityId();
        String kind = c.kind() == null ? "" : c.kind();
        // SEC-A8: spending belongs to employees, invoices to suppliers; both kinds of session reach this endpoint
        Permission needed = switch (kind) {
            case "ADVANCE", "CLAIM" -> Permission.PORTAL_SPEND;
            case "BILL" -> Permission.PORTAL_SUPPLIER;
            default -> null;
        };
        if (needed != null && !s.has(needed)) {
            throw PaySupport.forbidden("missing_permission", "This request needs " + needed.wire() + ".");
        }
        return switch (kind) {
            case "ADVANCE" -> {
                UUID id = payments.request(entityId, "ADVANCE", "CASH", me, c.currency(),
                        c.amountMinor() == null ? 0 : c.amountMinor(), c.purpose(),
                        c.neededBy() == null ? s.today() : c.neededBy(), null, null);
                PaymentRow p = payments.require(id, false);
                yield new PortalRequestResult("ADVANCE", id, p.number(), p.state(), p.approvalRequestId());
            }
            case "CLAIM" -> claim(entityId, me, c, file, parts);
            case "BILL" -> supplierBill(entityId, me, c, file != null ? file : parts.get("invoice"));
            case "BANK_ACCOUNT" -> {
                JsonNode view = seams.proposeBankAccount(me, c.bankAccount(),
                        file != null ? file : parts.get("letter"));
                UUID id = view.hasNonNull("id") ? UUID.fromString(view.get("id").asString()) : null;
                UUID approval = view.hasNonNull("approvalRequestId")
                        ? UUID.fromString(view.get("approvalRequestId").asString()) : null;
                yield new PortalRequestResult("BANK_ACCOUNT", id, null, view.path("state").asString(null), approval);
            }
            default -> throw PaySupport.unprocessable("invalid_kind", "Unknown request kind " + kind + ".");
        };
    }

    private PortalRequestResult claim(UUID entityId, UUID me, PortalRequestCommand c, MultipartFile file,
            Map<String, MultipartFile> parts) {
        if (c.lines() == null || c.lines().isEmpty() || c.lines().size() > 30) {
            throw PaySupport.unprocessable("lines_required", "A claim has 1 to 30 lines.");
        }
        JsonNode policy = s.entitySection(entityId, "expensePolicy");
        long receiptAbove = policy.path("receiptRequiredAboveMinor").asLong(Long.MAX_VALUE);
        int within = policy.path("claimWithinDays").asInt(30);
        LocalDate today = s.today();
        UUID id = app.mizan.platform.ids.Ids.newId();
        List<BillInput.Line> lines = new ArrayList<>();
        var flags = s.array();
        Map<String, Long> perDay = new HashMap<>();
        int no = 0;
        for (JsonNode l : c.lines()) {
            no++;
            long amount = l.path("amountMinor").asLong();
            long vat = l.path("vatMinor").asLong(0);
            String category = l.path("expenseCategory").asString("OTHER");
            LocalDate spentOn = l.hasNonNull("spentOn") ? LocalDate.parse(l.get("spentOn").asString()) : today;
            String partName = l.path("receiptPart").asString(null);
            MultipartFile receipt = partName != null ? parts.get(partName) : no == 1 ? file : null;
            if (receipt != null && receipt.isEmpty()) {
                receipt = null; // an empty part is not a receipt
            }
            if (receipt == null && amount > receiptAbove) {
                throw PaySupport.unprocessable("receipt_required", "Line " + no + " needs a receipt.",
                        Map.of("lineNo", no));
            }
            UUID receiptId = null;
            if (receipt != null) {
                DocumentRef ref = commands.store(entityId, id, receipt, DocumentKind.UPLOAD);
                receiptId = ref.id();
                boolean seen = s.jdbc.sql("""
                                select exists (select 1 from payables.bill_line l join payables.bill b on b.id = l.bill_id
                                               where b.party_id = :p and l.receipt_document_id = :d)""")
                        .param("p", me).param("d", receiptId).query(Boolean.class).single();
                if (seen) {
                    flags.addObject().put("code", "DUPLICATE_RECEIPT").put("lineNo", no).put("detail", ref.sha256Hex());
                }
            }
            long dailyMax = policy.path("dailyMaxMinor").path(category).asLong(Long.MAX_VALUE);
            long day = perDay.merge(category + spentOn, amount, Long::sum);
            if (day > dailyMax) {
                flags.addObject().put("code", "OVER_DAILY_MAX").put("lineNo", no).put("detail", category);
            }
            if (spentOn.plusDays(within).isBefore(today)) {
                flags.addObject().put("code", "LATE_CLAIM").put("lineNo", no).put("detail", spentOn.toString());
            }
            if (spentOn.getDayOfWeek() == DayOfWeek.FRIDAY || spentOn.getDayOfWeek() == DayOfWeek.SATURDAY) {
                flags.addObject().put("code", "WEEKEND_SPEND").put("lineNo", no).put("detail", spentOn.toString());
            }
            lines.add(new BillInput.Line(l.path("description").asString(category), null, null, BigDecimal.ONE,
                    null, amount - vat, vat > 0 ? "EG-VAT-14" : "EG-OUT-OF-SCOPE", vat, vat > 0 ? "NON_RECOVERABLE"
                    : "NONE", null, null, category, null, receiptId, spentOn));
        }
        if (c.replacesClaimId() != null) {
            BillRow old = bills.require(c.replacesClaimId(), true);
            if (!me.equals(old.partyId()) || !"RETURNED_FOR_INFO".equals(old.state())) {
                throw PaySupport.illegal("Claim", old.state(), "VOIDED");
            }
            bills.voidBill(old, "Replaced by a new claim");
        }
        String category = lines.get(0).expenseCategory();
        bills.create(entityId, id, new BillInput("EXPENSE_CLAIM", me, null, today, today, today, null,
                BillService.CATEGORIES.contains(category) ? category : "OTHER",
                c.description() != null ? c.description() : c.purpose(), null, c.advancePaymentId(), null, null,
                null, null, lines), "PORTAL", List.of());
        // claims are coded from the category accounts (the employee cannot pick ledger accounts)
        s.jdbc.sql("""
                        update payables.bill_line l set account_id = l.suggested_account_id,
                            account_code = (select a.code from ledger.v_account a where a.id = l.suggested_account_id)
                        where l.bill_id = :id and l.account_id is null""").param("id", id).update();
        s.jdbc.sql("update payables.bill set policy_flags = cast(:f as jsonb) where id = :id")
                .param("f", s.write(flags)).param("id", id).update();
        BillRow b = bills.require(id, true);
        List<Integer> uncoded = s.jdbc.sql("""
                        select line_no from payables.bill_line where bill_id = :id and account_id is null""")
                .param("id", id).query(Integer.class).list();
        if (!uncoded.isEmpty()) {
            throw PaySupport.unprocessable("coding_incomplete", "No account is set up for this expense category.",
                    Map.of("lineNos", uncoded));
        }
        bills.markSubmitted(b);
        BillRow fresh = bills.require(id, false);
        return new PortalRequestResult("CLAIM", id, fresh.number(), fresh.state(), fresh.approvalRequestId());
    }

    private PortalRequestResult supplierBill(UUID entityId, UUID me, PortalRequestCommand c, MultipartFile invoice) {
        UUID id = app.mizan.platform.ids.Ids.newId();
        long net = c.netMinor() == null ? 0 : c.netMinor();
        List<UUID> attachments = new ArrayList<>();
        if (invoice != null && !invoice.isEmpty()) {
            attachments.add(commands.store(entityId, id, invoice, DocumentKind.UPLOAD).id());
        }
        bills.create(entityId, id, new BillInput("INVOICE", me, c.vendorInvoiceNumber(), c.billDate(), s.today(),
                null, c.currency(), null, c.description(), null, null, null, null, null, null,
                List.of(new BillInput.Line(c.description() == null ? "Invoice " + c.vendorInvoiceNumber()
                        : c.description(), null, null, BigDecimal.ONE, null, net, null, c.vatMinor(), null, null,
                        null, null, null, null, null))), "PORTAL", attachments);
        BillRow b = bills.require(id, false);
        return new PortalRequestResult("BILL", id, b.number(), portalState(b.state()), null);
    }

    private static Map<String, Object> camel(Map<String, Object> row) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        row.forEach((k, v) -> {
            StringBuilder sb = new StringBuilder();
            boolean up = false;
            for (char ch : k.toCharArray()) {
                if (ch == '_') {
                    up = true;
                } else {
                    sb.append(up ? Character.toUpperCase(ch) : ch);
                    up = false;
                }
            }
            Object value = v instanceof java.sql.Date d ? d.toLocalDate().toString()
                    : v instanceof UUID u ? u.toString() : v;
            out.put(sb.toString(), value);
        });
        return out;
    }
}
