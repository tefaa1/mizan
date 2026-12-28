package app.mizan.payables.internal;

import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.payables.BillApproved;
import app.mizan.payables.BillEvidence;
import app.mizan.payables.BillVoided;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.money.Money;
import app.mizan.platform.party.Party;
import app.mizan.platform.web.DomainException;
import app.mizan.tax.ReceivedDocument;
import app.mizan.tax.ReceivedDocumentParsed;
import app.mizan.tax.ReceivedDocumentStatusChanged;
import java.math.BigDecimal;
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
import tools.jackson.databind.node.ObjectNode;

/** The bill state machine (r2a 7.1): create, update, submit, approval outcomes, void, hold, e-document drafts. */
@Service
public class BillService {

    static final Set<String> KINDS = Set.of("INVOICE", "CREDIT_NOTE", "DEBIT_NOTE", "EXPENSE_CLAIM");
    static final Set<String> EDITABLE = Set.of("DRAFT", "RETURNED_FOR_INFO", "REJECTED");
    static final Set<String> POSTED = Set.of("APPROVED", "SCHEDULED", "PARTIALLY_PAID", "PAID");
    static final Set<String> CATEGORIES = Set.of("PACKAGING", "INVENTORY", "MARKETING", "PRINTING", "TRAVEL",
            "MEALS", "OFFICE", "SOFTWARE", "PROFESSIONAL_SERVICES", "RENT", "UTILITIES", "OTHER");

    private final PaySupport s;
    private final Coding coding;
    private final Approvals approvals;
    private final BusinessEvents events;
    private final PaymentService payments;

    BillService(PaySupport s, Coding coding, Approvals approvals, BusinessEvents events, PaymentService payments) {
        this.payments = payments;
        this.s = s;
        this.coding = coding;
        this.approvals = approvals;
        this.events = events;
    }

    // --- reads ---------------------------------------------------------------------------------------------------

    Optional<BillRow> find(UUID id, boolean lock) {
        return s.jdbc.sql("select " + BillRow.COLUMNS + " from payables.bill where id = :id"
                        + (lock ? " for update" : ""))
                .param("id", id).query(BillRow::map).optional();
    }

    BillRow require(UUID id, boolean lock) {
        return find(id, lock).orElseThrow(() -> DomainException.notFound("Bill", id));
    }

    // --- create / update (B3, portal, e-documents) -----------------------------------------------------------------

    /** Creates a DRAFT bill. */
    @Transactional
    public UUID create(UUID entityId, UUID id, BillInput in, String source, List<UUID> attachments) {
        if (find(id, false).isPresent()) {
            throw PaySupport.conflict("bill_exists", "A bill with this id exists; update it with If-Match.");
        }
        String kind = in.kind() == null ? "INVOICE" : in.kind();
        if (!KINDS.contains(kind)) {
            throw PaySupport.unprocessable("invalid_kind", "Unknown bill kind " + kind + ".");
        }
        Optional<Party> party = s.findParty(in.partyId());
        // a customs declaration is a bill of the customs authority (r2c 9.4); the ledger side is that of a supplier
        String partyKind = party.map(p -> p.kind().name()).map(k -> k.equals("TAX_AUTHORITY") ? "SUPPLIER" : k)
                .filter(k -> k.equals("SUPPLIER") || k.equals("EMPLOYEE")).orElse(null);
        if (party.isPresent() && partyKind == null) {
            throw PaySupport.unprocessable("invalid_party", "Bills are for suppliers, employees and tax or customs authorities.");
        }
        if ("EXPENSE_CLAIM".equals(kind) && !"EMPLOYEE".equals(partyKind)) {
            throw PaySupport.unprocessable("invalid_party", "An expense claim belongs to an employee.");
        }
        JsonNode terms = party.map(s::partyPayables).orElse(s.object());
        LocalDate billDate = in.billDate() == null ? s.today() : in.billDate();
        LocalDate due = in.dueDate() != null ? in.dueDate()
                : billDate.plusDays(terms.path("paymentTermsDays").asInt(0));
        requireOwnAdvance(in.advancePaymentId(), entityId, in.partyId(), kind);
        String currency = in.currency() != null ? in.currency()
                : terms.path("currency").asString(s.entity(entityId).functionalCurrency());
        String category = category(in.category(), terms);
        String prefix = switch (kind) {
            case "CREDIT_NOTE" -> "CN";
            case "DEBIT_NOTE" -> "DN";
            case "EXPENSE_CLAIM" -> "CLM";
            default -> "BILL";
        };
        String number = s.nextNumber(entityId, prefix, "payables.bill", billDate);
        String evidence = evidenceStatus(source, terms, kind);
        LocalDate discountUntil = null;
        if (terms.has("earlyDiscountDays")) {
            discountUntil = billDate.plusDays(terms.path("earlyDiscountDays").asInt());
        }
        try {
            s.jdbc.sql("""
                            insert into payables.bill (id, tenant_id, entity_id, number, kind, state, party_id,
                                party_kind, vendor_invoice_number, vendor_invoice_number_norm, issuer_tax_id,
                                issuer_name, bill_date, received_on, due_date, currency, category, description, source,
                                e_invoice_document_id, evidence_status, advance_payment_id, related_bill_id,
                                consignment_ref, early_discount_until, created_by, attachment_document_ids)
                            values (:id, :t, :e, :number, :kind, 'DRAFT', :party, :partyKind, :vin, :norm, :taxId,
                                    :issuer, :billDate, :received, :due, :currency, :category, :description, :source,
                                    :edoc, :evidence, :advance, :related, :consignment, :discountUntil,
                                    :createdBy, :attachments)
                            """)
                    .param("id", id).param("t", s.tenantId()).param("e", entityId).param("number", number)
                    .param("kind", kind).param("party", in.partyId()).param("partyKind", partyKind)
                    .param("vin", blankToNull(in.vendorInvoiceNumber()))
                    .param("norm", Coding.normalize(in.vendorInvoiceNumber()))
                    .param("taxId", in.issuerTaxId()).param("issuer", in.issuerName())
                    .param("billDate", billDate)
                    .param("received", in.receivedOn() == null ? s.today() : in.receivedOn())
                    .param("due", due.isBefore(billDate) ? billDate : due).param("currency", currency)
                    .param("category", category)
                    .param("description", in.description() == null ? "" : in.description())
                    .param("source", source).param("edoc", in.eInvoiceDocumentId()).param("evidence", evidence)
                    .param("advance", in.advancePaymentId()).param("related", in.relatedBillId())
                    .param("consignment", in.consignmentRef())
                    .param("discountUntil", discountUntil).param("createdBy", s.userId())
                    .param("attachments", (attachments == null ? List.<UUID>of() : attachments).toArray(UUID[]::new))
                    .update();
        } catch (DuplicateKeyException e) {
            throw duplicate(entityId, in.partyId(), kind, in.vendorInvoiceNumber());
        }
        writeLines(entityId, id, kind, billDate, in.lines(), party.orElse(null), evidence, category);
        earlyDiscount(id, billDate, terms);
        s.audit(entityId, "bill.created", "bill", id, "Created " + kind + " " + number,
                PaySupport.data("number", number, "kind", kind, "source", source, "partyId", in.partyId()));
        return id;
    }

    /** B3 update: DRAFT, RETURNED_FOR_INFO and REJECTED bills; the last two go back to DRAFT. */
    @Transactional
    public void update(UUID id, String ifMatch, BillInput in, List<UUID> attachments) {
        BillRow b = require(id, true);
        PaySupport.checkVersion(ifMatch, b.version());
        if (!EDITABLE.contains(b.state())) {
            throw PaySupport.illegal("Bill", b.state(), "DRAFT");
        }
        Optional<Party> party = s.findParty(in.partyId() != null ? in.partyId() : b.partyId());
        JsonNode terms = party.map(s::partyPayables).orElse(s.object());
        String category = category(in.category() != null ? in.category() : b.category(), terms);
        LocalDate billDate = in.billDate() != null ? in.billDate() : b.billDate();
        LocalDate due = in.dueDate() != null ? in.dueDate()
                : in.partyId() == null || in.partyId().equals(b.partyId()) ? b.dueDate()
                : billDate.plusDays(terms.path("paymentTermsDays").asInt(0));
        requireOwnAdvance(in.advancePaymentId() != null ? in.advancePaymentId() : b.advancePaymentId(), b.entityId(),
                party.map(Party::id).orElse(null), b.kind());
        String partyKind = party.map(p -> p.kind().name()).orElse(null);
        String vin = in.vendorInvoiceNumber() != null ? in.vendorInvoiceNumber() : b.vendorInvoiceNumber();
        s.jdbc.sql("delete from payables.bill_line where bill_id = :id").param("id", id).update();
        try {
            s.jdbc.sql("""
                            update payables.bill set state = 'DRAFT', party_id = :party, party_kind = :partyKind,
                                vendor_invoice_number = :vin, vendor_invoice_number_norm = :norm, bill_date = :billDate,
                                due_date = :due, currency = :currency, category = :category,
                                description = coalesce(:description, description), related_bill_id = :related,
                                advance_payment_id = coalesce(:advance, advance_payment_id),
                                consignment_ref = coalesce(:consignment, consignment_ref),
                                attachment_document_ids = attachment_document_ids || :attachments,
                                net_minor = 0, vat_minor = 0, rc_vat_minor = 0, total_minor = 0,
                                created_by = :editor, version = version + 1
                            where id = :id
                            """)
                    // the last person who wrote the amounts is the maker the approval checks (SEC-A10)
                    .param("editor", s.userId())
                    .param("party", party.map(Party::id).orElse(null)).param("partyKind", partyKind)
                    .param("vin", blankToNull(vin)).param("norm", Coding.normalize(vin))
                    .param("billDate", billDate).param("due", due.isBefore(billDate) ? billDate : due)
                    .param("currency", in.currency() != null ? in.currency() : b.currency())
                    .param("category", category).param("description", in.description())
                    .param("related", in.relatedBillId() != null ? in.relatedBillId() : b.relatedBillId())
                    .param("advance", in.advancePaymentId()).param("consignment", in.consignmentRef())
                    .param("attachments", (attachments == null ? List.<UUID>of() : attachments).toArray(UUID[]::new))
                    .param("id", id).update();
        } catch (DuplicateKeyException e) {
            throw duplicate(b.entityId(), party.map(Party::id).orElse(null), b.kind(), vin);
        }
        writeLines(b.entityId(), id, b.kind(), billDate, in.lines(), party.orElse(null), b.evidenceStatus(),
                category);
        earlyDiscount(id, billDate, terms);
        s.audit(b.entityId(), "bill.updated", "bill", id, "Updated " + b.number(),
                PaySupport.data("from", b.state(), "to", "DRAFT", "previousMakerId", b.createdBy()));
    }

    /** The early-payment discount of the vendor's terms on the bill's net, or none. */
    private void earlyDiscount(UUID id, LocalDate billDate, JsonNode terms) {
        boolean has = terms.has("earlyDiscountDays");
        s.jdbc.sql("""
                        update payables.bill set early_discount_until = :until,
                            early_discount_minor = round(net_minor * :bp / 10000.0)::bigint where id = :id""")
                .param("until", has ? billDate.plusDays(terms.path("earlyDiscountDays").asInt()) : null,
                        java.sql.Types.DATE)
                .param("bp", has ? terms.path("earlyDiscountBp").asInt(0) : 0).param("id", id).update();
    }

    /**
     * A claim settles the claimant's own ADVANCE and a supplier bill the vendor's own PREPAYMENT; naming anybody
     * else's is refused (SEC-A7), whoever asks.
     */
    private void requireOwnAdvance(UUID advancePaymentId, UUID entityId, UUID partyId, String kind) {
        if (advancePaymentId == null) {
            return;
        }
        boolean own = s.jdbc.sql(PaymentRow.SELECT + " where p.id = :id").param("id", advancePaymentId)
                .query(PaymentRow::map).optional()
                .filter(p -> p.entityId().equals(entityId) && p.partyId() != null && p.partyId().equals(partyId)
                        && p.kind().equals("EXPENSE_CLAIM".equals(kind) ? "ADVANCE" : "PREPAYMENT"))
                .isPresent();
        if (!own) {
            throw PaySupport.unprocessable("advance_not_own", "This advance does not belong to the party of the bill.");
        }
    }

    private void writeLines(UUID entityId, UUID billId, String kind, LocalDate billDate, List<BillInput.Line> lines,
            Party party, String evidence, String category) {
        if (lines == null || lines.isEmpty() || lines.size() > 200) {
            throw PaySupport.unprocessable("lines_required", "A bill has 1 to 200 lines.");
        }
        JsonNode terms = party == null ? s.object() : s.partyPayables(party);
        long net = 0;
        long vat = 0;
        long rc = 0;
        int no = 0;
        for (BillInput.Line l : lines) {
            no++;
            if (l.netMinor() < 0) {
                throw PaySupport.unprocessable("invalid_amount", "Line " + no + ": net must not be negative.");
            }
            String taxCode = l.taxCode() != null ? l.taxCode() : terms.path("defaultTaxCode").asString("EG-VAT-14");
            int rate = coding.rateBp(taxCode, billDate);
            long computed = PaySupport.bp(l.netMinor(), rate);
            String treatment = l.vatTreatment() != null ? l.vatTreatment() : treatment(taxCode, evidence, kind);
            long lineVat;
            long lineRc = 0;
            if ("REVERSE_CHARGE".equals(treatment)) {
                lineVat = 0;
                lineRc = computed;
            } else if ("NONE".equals(treatment) || Coding.isNoVat(taxCode)) {
                lineVat = l.vatMinor() == null ? 0 : l.vatMinor();
                if (lineVat != 0) {
                    // no rule posts this VAT: the bill would approve and then never reach the ledger
                    throw PaySupport.unprocessable("vat_not_allowed", "Line " + no + ": this tax code carries no VAT.",
                            Map.of("lineNo", no));
                }
            } else {
                lineVat = l.vatMinor() == null ? computed : l.vatMinor();
                if (l.vatMinor() != null && Math.abs(lineVat - computed) > 1 && !"EXPENSE_CLAIM".equals(kind)) {
                    throw PaySupport.unprocessable("vat_mismatch", "Line " + no + ": VAT differs from the rate.",
                            Map.of("lineNo", no, "expectedMinor", computed));
                }
            }
            Optional<Coding.Suggestion> suggestion = coding.suggest(entityId, party == null ? null : party.id(),
                    terms.path("defaultAccountCode").asString(null), category, l.expenseCategory());
            // r2a 4.1: an uncoded line takes the suggested account (REMEMBERED, VENDOR_DEFAULT, CATEGORY_DEFAULT); the
            // preparer can still change it before submitting
            UUID accountId = l.accountId() != null ? l.accountId()
                    : suggestion.map(Coding.Suggestion::accountId).orElse(null);
            String accountCode = accountId == null ? null
                    : coding.account(entityId, accountId).map(Coding.Account::code).orElseThrow(
                            () -> PaySupport.unprocessable("invalid_account", "Unknown account on a line."));
            s.jdbc.sql("""
                            insert into payables.bill_line (id, tenant_id, entity_id, bill_id, line_no, description,
                                item_code, quantity, unit_price_minor, net_minor, tax_code, vat_rate_bp, vat_minor,
                                rc_vat_minor, vat_treatment, account_id, account_code, cost_center,
                                suggested_account_id, suggestion_source, expense_category, receipt_document_id, sku,
                                cost_component)
                            values (:id, :t, :e, :bill, :no, :description, :itemCode, :qty, :unit, :net, :taxCode,
                                    :rate, :vat, :rc, :treatment, :account, :accountCode, :costCenter, :suggested,
                                    :source, :expenseCategory, :receipt, :sku, :component)
                            """)
                    .param("id", Ids.newId()).param("t", s.tenantId()).param("e", entityId).param("bill", billId)
                    .param("no", no).param("description", l.description() == null ? "" : l.description())
                    .param("itemCode", l.itemCode())
                    .param("qty", l.quantity() == null ? BigDecimal.ONE : l.quantity())
                    .param("unit", l.unitPriceMinor()).param("net", l.netMinor()).param("taxCode", taxCode)
                    .param("rate", rate).param("vat", lineVat).param("rc", lineRc).param("treatment", treatment)
                    .param("account", accountId).param("accountCode", accountCode).param("costCenter", l.costCenter())
                    .param("suggested", suggestion.map(Coding.Suggestion::accountId).orElse(null))
                    .param("source", suggestion.map(Coding.Suggestion::source).orElse(null))
                    .param("expenseCategory", l.expenseCategory()).param("receipt", l.receiptDocumentId())
                    .param("sku", l.sku()).param("component", l.costComponent())
                    .update();
            net += l.netMinor();
            vat += lineVat;
            rc += lineRc;
        }
        s.jdbc.sql("""
                        update payables.bill set net_minor = :net, vat_minor = :vat, rc_vat_minor = :rc,
                            total_minor = :total where id = :id
                        """)
                .param("net", net).param("vat", vat).param("rc", rc).param("total", net + vat).param("id", billId)
                .update();
    }

    private static String treatment(String taxCode, String evidence, String kind) {
        if (Coding.isReverseCharge(taxCode)) {
            return "REVERSE_CHARGE";
        }
        if (Coding.isNoVat(taxCode)) {
            return "NONE";
        }
        if ("EXPENSE_CLAIM".equals(kind)) {
            return "NON_RECOVERABLE";
        }
        return "MISSING".equals(evidence) || "INVALID".equals(evidence) || "CANCELLED".equals(evidence)
                ? "PENDING_EVIDENCE" : "RECOVERABLE";
    }

    private static String evidenceStatus(String source, JsonNode terms, String kind) {
        if ("ETA".equals(source) || "UBL".equals(source)) {
            return "VALID";
        }
        if ("EXPENSE_CLAIM".equals(kind) || !terms.path("etaRegistered").asBoolean(true)
                || !terms.path("resident").asBoolean(true)) {
            return "NOT_REQUIRED";
        }
        return "MISSING";
    }

    private static String category(String requested, JsonNode terms) {
        String c = requested != null ? requested : terms.path("category").asString("OTHER");
        if (!CATEGORIES.contains(c)) {
            throw PaySupport.unprocessable("invalid_category", "Unknown category " + c + ".");
        }
        return c;
    }

    private DomainException duplicate(UUID entityId, UUID partyId, String kind, String vin) {
        UUID existing = s.jdbc.sql("""
                        select id from payables.bill where entity_id = :e and party_id = :p and kind = :k
                          and vendor_invoice_number_norm = :n and state <> 'VOIDED' limit 1
                        """)
                .param("e", entityId).param("p", partyId).param("k", kind).param("n", Coding.normalize(vin))
                .query(UUID.class).optional().orElse(null);
        return PaySupport.conflict("duplicate_bill", "This vendor invoice number is already recorded.",
                existing == null ? Map.of() : Map.of("existingBillId", existing.toString()));
    }

    // --- transitions (B4) ------------------------------------------------------------------------------------------

    @Transactional
    public void transition(UUID id, String ifMatch, String to, String reason, boolean acknowledgeDuplicates) {
        BillRow b = require(id, true);
        PaySupport.checkVersion(ifMatch, b.version());
        switch (to == null ? "" : to) {
            case "SUBMITTED" -> submit(b, acknowledgeDuplicates);
            case "VOIDED" -> voidBill(b, reason);
            case "ON_HOLD", "OFF_HOLD" -> hold(b, "ON_HOLD".equals(to), reason);
            default -> throw PaySupport.unprocessable("invalid_transition", "Unknown target " + to + ".");
        }
    }

    void submit(BillRow b, boolean acknowledgeDuplicates) {
        if (!"DRAFT".equals(b.state())) {
            throw PaySupport.illegal("Bill", b.state(), "SUBMITTED");
        }
        if (b.partyId() == null) {
            throw PaySupport.unprocessable("party_required", "Choose the vendor before submitting.");
        }
        List<Integer> uncoded = s.jdbc.sql("""
                        select line_no from payables.bill_line where bill_id = :id and account_id is null
                        order by line_no""").param("id", b.id()).query(Integer.class).list();
        if (!uncoded.isEmpty()) {
            throw PaySupport.unprocessable("coding_incomplete", "Every line needs an account.",
                    Map.of("lineNos", uncoded));
        }
        ArrayNode suspects = duplicateSuspects(b);
        if (!suspects.isEmpty() && !acknowledgeDuplicates) {
            throw PaySupport.conflict("duplicate_suspected", "This bill looks like one already recorded.",
                    Map.of("suspects", suspects));
        }
        s.jdbc.sql("update payables.bill set duplicate_suspects = cast(:d as jsonb) where id = :id")
                .param("d", s.write(suspects)).param("id", b.id()).update();
        markSubmitted(b);
    }

    /** DRAFT (or a new portal claim) -> SUBMITTED with the BILL or EXPENSE_CLAIM approval. */
    void markSubmitted(BillRow b) {
        Party party = s.party(b.partyId());
        String wht = b.isClaim() ? null : s.partyPayables(party).path("whtTaxCode").asString(null);
        UUID user = s.userId();
        s.jdbc.sql("""
                        update payables.bill set state = 'SUBMITTED', submitted_by = :u, submitted_at = :now,
                            wht_tax_code = :wht, version = version + 1 where id = :id
                        """)
                .param("u", user).param("wht", wht).param("id", b.id()).param("now", s.now()).update();
        BillRow fresh = require(b.id(), false);
        String type = b.isClaim() ? ApprovalSubjectTypes.EXPENSE_CLAIM : ApprovalSubjectTypes.BILL;
        ObjectNode payload = s.object().put("number", fresh.number()).put("kind", fresh.kind())
                .put("partyName", party.nameEn()).put("category", fresh.category())
                .put("vendorInvoiceNumber", fresh.vendorInvoiceNumber());
        Money total = Money.of(fresh.totalMinor(), fresh.currency());
        ApprovalRef ref = approvals.open(new OpenApproval(b.entityId(), type, b.id(), user, total,
                fresh.number() + " " + party.nameEn() + " " + total.format(), payload, b.partyId(), fresh.category()));
        s.jdbc.sql("update payables.bill set approval_request_id = :r where id = :id")
                .param("r", ref.requestId()).param("id", b.id()).update();
        s.audit(b.entityId(), "bill.submitted", "bill", b.id(), "Submitted " + fresh.number(),
                PaySupport.data("from", b.state(), "to", "SUBMITTED", "approvalRequestId", ref.requestId()));
    }

    ArrayNode duplicateSuspects(BillRow b) {
        ArrayNode out = s.array();
        s.jdbc.sql("""
                        select id, number, vendor_invoice_number_norm = :norm as same_number
                        from payables.bill
                        where entity_id = :e and party_id = :p and id <> :id and state <> 'VOIDED'
                          and ((vendor_invoice_number_norm = :norm and kind <> :k)
                               or (total_minor = :total and abs(bill_date - cast(:d as date)) <= 7))
                        order by bill_date
                        """)
                .param("e", b.entityId()).param("p", b.partyId()).param("id", b.id())
                .param("norm", Coding.normalize(b.vendorInvoiceNumber())).param("k", b.kind())
                .param("total", b.totalMinor()).param("d", b.billDate())
                .query((rs, n) -> out.addObject().put("billId", rs.getString("id"))
                        .put("number", rs.getString("number"))
                        .put("reason", rs.getBoolean("same_number") ? "SAME_NUMBER_OTHER_KIND"
                                : "SAME_AMOUNT_NEAR_DATE"))
                .list();
        return out;
    }

    void voidBill(BillRow b, String reason) {
        if (!Set.of("DRAFT", "RETURNED_FOR_INFO", "REJECTED", "APPROVED").contains(b.state())) {
            throw PaySupport.illegal("Bill", b.state(), "VOIDED");
        }
        if (b.allocatedMinor() != 0 || b.settledExternallyMinor() != 0) {
            throw PaySupport.conflict("bill_allocated", "A payment already settles part of this bill.");
        }
        if (reason == null || reason.isBlank()) {
            throw PaySupport.unprocessable("reason_required", "Give a reason to void the bill.");
        }
        LocalDate today = s.today();
        s.jdbc.sql("""
                        update payables.bill set state = 'VOIDED', voided_on = :d, voided_by = :u, void_reason = :r,
                            version = version + 1 where id = :id
                        """)
                .param("d", today).param("u", s.userId()).param("r", reason).param("id", b.id()).update();
        if ("APPROVED".equals(b.state())) {
            // evidence that moved the VAT after approval is undone first, newest first, so INPUT_VAT and the EVID item
            // are back where the approval left them
            for (String evidence : s.jdbc.sql("""
                            select event_key from ledger.v_business_event
                            where entity_id = :e and source_type = 'bill' and source_id = :id
                              and event_type in ('BillEvidenceReceived', 'BillEvidenceCancelled')
                            order by created_at desc, id desc""")
                    .param("e", b.entityId()).param("id", b.id()).query(String.class).list()) {
                events.submit(new BusinessEventDraft(b.entityId(), "BillVoided",
                        "BillVoided:" + b.id() + ":" + evidence, today, "payables", "bill", b.id(),
                        new BillVoided(b.id(), b.number(), evidence, today, reason)));
            }
            String eventType = b.isCreditNote() ? "CreditNoteApproved" : "BillApproved";
            events.submit(BusinessEventDraft.of(b.entityId(), "BillVoided", today, "payables", "bill", b.id(),
                    new BillVoided(b.id(), b.number(), eventType + ":" + b.id(), today, reason)));
        }
        s.audit(b.entityId(), "bill.voided", "bill", b.id(), "Voided " + b.number() + ": " + reason,
                PaySupport.data("from", b.state(), "to", "VOIDED", "reason", reason));
    }

    void hold(BillRow b, boolean on, String reason) {
        if (on && (reason == null || reason.isBlank())) {
            throw PaySupport.unprocessable("reason_required", "Give a reason to hold the bill.");
        }
        s.jdbc.sql("update payables.bill set on_hold = :on, hold_reason = :r, version = version + 1 where id = :id")
                .param("on", on).param("r", on ? reason : null).param("id", b.id()).update();
        s.audit(b.entityId(), "bill.hold_changed", "bill", b.id(), (on ? "Held " : "Released hold on ") + b.number(),
                PaySupport.data("onHold", on, "reason", reason));
    }

    // --- approval outcomes ------------------------------------------------------------------------------------------

    /** SEC-A10: whoever last wrote the bill's amounts does not decide them, even when somebody else submitted it. */
    void requireNotMaker(ApprovalRequestView request, UUID deciderId) {
        if (require(request.subjectId(), false).createdBy().equals(deciderId)) {
            throw PaySupport.conflict("segregation_of_duties", "You prepared this bill, so someone else has to decide it.",
                    Map.of("rule", "maker_cannot_decide"));
        }
    }

    void approved(ApprovalRequestView request, UUID approverId) {
        BillRow b = require(request.subjectId(), true);
        if (!Set.of("SUBMITTED", "MANAGER_APPROVED").contains(b.state())) {
            throw PaySupport.illegal("Bill", b.state(), "APPROVED");
        }
        LocalDate today = s.today();
        s.jdbc.sql("""
                        update payables.bill set state = 'APPROVED', approved_on = :d, final_approver_id = :u,
                            version = version + 1 where id = :id
                        """)
                .param("d", today).param("u", approverId).param("id", b.id()).update();
        List<BillApproved.Line> lines = s.jdbc.sql("""
                        select line_no, account_id, net_minor, vat_minor, rc_vat_minor, tax_code, vat_treatment,
                               cost_center from payables.bill_line where bill_id = :id order by line_no
                        """)
                .param("id", b.id())
                .query((rs, n) -> new BillApproved.Line(rs.getInt(1), rs.getObject(2, UUID.class), rs.getLong(3),
                        rs.getLong(4), rs.getLong(5), rs.getString(6), rs.getString(7), rs.getString(8)))
                .list();
        BillApproved.AdvanceSettlement settlement = null;
        long payable = b.totalMinor();
        if (!b.isCreditNote() && b.advancePaymentId() != null) {
            requireOwnAdvance(b.advancePaymentId(), b.entityId(), b.partyId(), b.kind());
            PaymentRow adv = s.jdbc.sql(PaymentRow.SELECT + " where p.id = :id for update of p")
                    .param("id", b.advancePaymentId()).query(PaymentRow::map).optional().orElse(null);
            long open = adv == null || !"CLEARED".equals(adv.state()) || !adv.currency().equals(b.currency()) ? 0
                    : adv.advanceOpenMinor() - payments.scheduledAgainst(adv.advanceKey());
            if (open > 0) {
                long settle = Math.min(open, b.totalMinor());
                s.jdbc.sql("""
                                update payables.payment set advance_settled_minor = advance_settled_minor + :a,
                                    version = version + 1 where id = :id
                                """).param("a", settle).param("id", adv.id()).update();
                settlement = new BillApproved.AdvanceSettlement(adv.id(), adv.advanceKey(), settle);
                payable -= settle;
            }
        }
        String eventType = b.isCreditNote() ? "CreditNoteApproved" : "BillApproved";
        events.submit(BusinessEventDraft.of(b.entityId(), eventType, b.billDate(), "payables", "bill", b.id(),
                new BillApproved(b.id(), b.number(), b.kind(), b.partyId(), b.vendorInvoiceNumber(), b.billDate(),
                        b.dueDate(), b.currency(), b.isClaim() ? "EMPLOYEE_PAYABLES" : "ACCOUNTS_PAYABLE",
                        b.openItemKey(), b.totalMinor(), payable, lines, settlement, b.relatedBillId())));
        s.audit(b.entityId(), "bill.approved", "bill", b.id(), "Approved " + b.number(),
                PaySupport.data("from", b.state(), "to", "APPROVED", "approverId", approverId));
        if (settlement != null) {
            s.jdbc.sql("""
                            update payables.bill set settled_externally_minor = settled_externally_minor + :a,
                                external_settlements = external_settlements || jsonb_build_array(jsonb_build_object(
                                    'advancePaymentId', cast(:adv as text), 'amountMinor', :a))
                            where id = :id""")
                    .param("a", settlement.amountMinor()).param("adv", b.advancePaymentId().toString())
                    .param("id", b.id()).update();
            if (payable == 0) {
                s.jdbc.sql("""
                                update payables.bill set state = 'PAID', paid_on = :d, version = version + 1
                                where id = :id""").param("d", today).param("id", b.id()).update();
                s.auditSystem(b.entityId(), "bill.paid", "bill", b.id(), b.number() + " settled by its advance",
                        PaySupport.data("from", "APPROVED", "to", "PAID", "advancePaymentId", b.advancePaymentId()));
            }
        }
    }

    void rejected(ApprovalRequestView request, String reason) {
        BillRow b = require(request.subjectId(), true);
        if (!Set.of("SUBMITTED", "MANAGER_APPROVED").contains(b.state())) {
            return;
        }
        s.jdbc.sql("""
                        update payables.bill set state = 'REJECTED', rejection_reason = :r, version = version + 1
                        where id = :id""").param("r", reason).param("id", b.id()).update();
        s.audit(b.entityId(), "bill.rejected", "bill", b.id(), "Rejected " + b.number() + ": " + reason,
                PaySupport.data("from", b.state(), "to", "REJECTED", "reason", reason));
    }

    // --- e-documents (jobs) -----------------------------------------------------------------------------------------

    /**
     * {@code payables.create-draft-bill}: a bill of the same vendor and normalized number is linked (evidence VALID,
     * {@code BillEvidenceReceived} for PENDING_EVIDENCE lines); otherwise a DRAFT bill. Idempotent on the document.
     */
    @Transactional
    public UUID draftFromDocument(ReceivedDocumentParsed doc) {
        Optional<UUID> linked = s.jdbc.sql("select id from payables.bill where e_invoice_document_id = :d")
                .param("d", doc.documentId()).query(UUID.class).optional();
        if (linked.isPresent()) {
            return linked.get();
        }
        String kind = switch (doc.documentType() == null ? "I" : doc.documentType().toUpperCase()) {
            case "C", "CREDIT_NOTE", "381" -> "CREDIT_NOTE";
            case "D", "DEBIT_NOTE", "383" -> "DEBIT_NOTE";
            default -> "INVOICE";
        };
        String norm = Coding.normalize(doc.internalId());
        if (doc.counterpartyPartyId() != null && norm != null) {
            Optional<BillRow> existing = s.jdbc.sql("select " + BillRow.COLUMNS + """
                             from payables.bill where entity_id = :e and party_id = :p and kind = :k
                              and vendor_invoice_number_norm = :n and state <> 'VOIDED'
                              and e_invoice_document_id is null for update
                            """)
                    .param("e", doc.entityId()).param("p", doc.counterpartyPartyId()).param("k", kind)
                    .param("n", norm).query(BillRow::map).optional();
            if (existing.isPresent()) {
                linkEvidence(existing.get(), doc);
                return existing.get().id();
            }
        }
        ReceivedDocument d = doc.document();
        List<BillInput.Line> lines = new ArrayList<>();
        if (d != null && d.lines() != null) {
            for (ReceivedDocument.Line l : d.lines()) {
                lines.add(new BillInput.Line(l.description(), l.itemCode(), l.sku(), l.quantity(),
                        l.unitPriceMinor(), l.netMinor(), l.taxCode(), l.vatMinor(), null, null, null, null,
                        l.costComponent(), null, null));
            }
        }
        if (lines.isEmpty()) {
            lines.add(new BillInput.Line("E-document " + doc.internalId(), null, null, BigDecimal.ONE, null,
                    d == null ? 0 : d.netMinor(), null, d == null ? null : d.vatMinor(), null, null, null, null,
                    null, null, null));
        }
        UUID id = Ids.newId();
        String source = "UBL_2_1".equals(doc.sourceFormat()) ? "UBL" : "ETA";
        create(doc.entityId(), id, new BillInput(kind, doc.counterpartyPartyId(), doc.internalId(), doc.issuedOn(),
                s.today(), null, doc.currency(), null, "E-document " + doc.internalId(), null, null,
                d == null ? null : d.consignmentRef(), doc.documentId(), doc.issuerTaxId(), doc.issuerName(), lines),
                source, List.of());
        if ("CREDIT_NOTE".equals(kind) && doc.counterpartyPartyId() != null) {
            // a credit note relates to the invoice its e-document references (ETA "references"), else to the vendor's
            // latest invoice until the accountant changes it
            s.jdbc.sql("""
                            update payables.bill c set related_bill_id = (
                                select b.id from payables.bill b
                                join tax.v_e_invoice_document r on r.id = b.e_invoice_document_id
                                join tax.v_e_invoice_document d on d.id = c.e_invoice_document_id
                                where b.entity_id = c.entity_id and b.party_id = c.party_id and b.kind = 'INVOICE'
                                  and b.state <> 'VOIDED'
                                  and d.referenced_uuids @> jsonb_build_array(r.external_uuid)
                                order by b.bill_date desc limit 1)
                            where c.id = :id and c.related_bill_id is null
                            """).param("id", id).update();
            s.jdbc.sql("""
                            update payables.bill c set related_bill_id = (
                                select b.id from payables.bill b where b.entity_id = c.entity_id
                                  and b.party_id = c.party_id and b.kind = 'INVOICE' and b.state <> 'VOIDED'
                                order by b.bill_date desc limit 1)
                            where c.id = :id and c.related_bill_id is null
                            """).param("id", id).update();
        }
        return id;
    }

    private void linkEvidence(BillRow b, ReceivedDocumentParsed doc) {
        s.jdbc.sql("""
                        update payables.bill set e_invoice_document_id = :d, evidence_status = 'VALID',
                            issuer_tax_id = coalesce(issuer_tax_id, :tax), version = version + 1 where id = :id
                        """)
                .param("d", doc.documentId()).param("tax", doc.issuerTaxId()).param("id", b.id()).update();
        if (!POSTED.contains(b.state())) {
            moveTreatment(b.id(), "PENDING_EVIDENCE", "RECOVERABLE");
        } else {
            List<BillEvidence.Line> pending = vatLines(b, "('PENDING_EVIDENCE')");
            if (!pending.isEmpty()) {
                events.submit(new BusinessEventDraft(b.entityId(), "BillEvidenceReceived",
                        "BillEvidenceReceived:" + b.id() + ":" + doc.documentId(), doc.issuedOn(), "payables",
                        "bill", b.id(), new BillEvidence(b.id(), doc.documentId(),
                        doc.document() == null ? null : doc.document().externalUuid(), doc.issuedOn(), pending)));
            }
        }
        s.auditSystem(b.entityId(), "bill.evidence_linked", "bill", b.id(),
                b.number() + " evidenced by " + doc.internalId(), PaySupport.data("documentId", doc.documentId()));
    }

    /** The VAT an evidence event moves, per tax code; negative for a credit note, which posted it negative. */
    private List<BillEvidence.Line> vatLines(BillRow b, String treatments) {
        int sign = b.isCreditNote() ? -1 : 1;
        return s.jdbc.sql("select tax_code, sum(vat_minor) from payables.bill_line where bill_id = :id"
                        + " and vat_treatment in " + treatments + " and vat_minor > 0 group by tax_code order by 1")
                .param("id", b.id())
                .query((rs, n) -> new BillEvidence.Line(rs.getString(1), sign * rs.getLong(2))).list();
    }

    /** Before approval nothing is posted: the lines themselves follow the evidence, and approval posts them so. */
    private void moveTreatment(UUID billId, String from, String to) {
        s.jdbc.sql("update payables.bill_line set vat_treatment = :to where bill_id = :id and vat_treatment = :from")
                .param("to", to).param("from", from).param("id", billId).update();
    }

    /** {@code payables.evidence-changed}: VALID -> CANCELLED or INVALID posts {@code BillEvidenceCancelled}. */
    @Transactional
    public void evidenceChanged(ReceivedDocumentStatusChanged change) {
        if (change.billId() == null) {
            return;
        }
        BillRow b = require(change.billId(), true);
        String to = change.toStatus();
        if (!Set.of("VALID", "INVALID", "CANCELLED").contains(to) || to.equals(b.evidenceStatus())) {
            return;
        }
        s.jdbc.sql("update payables.bill set evidence_status = :s, version = version + 1 where id = :id")
                .param("s", to).param("id", b.id()).update();
        if (!POSTED.contains(b.state()) && !"VOIDED".equals(b.state())) {
            boolean valid = "VALID".equals(to);
            moveTreatment(b.id(), valid ? "PENDING_EVIDENCE" : "RECOVERABLE", valid ? "RECOVERABLE" : "PENDING_EVIDENCE");
        } else if (POSTED.contains(b.state()) && "VALID".equals(b.evidenceStatus())) {
            List<BillEvidence.Line> recoverable = vatLines(b, "('RECOVERABLE', 'PENDING_EVIDENCE')");
            if (!recoverable.isEmpty()) {
                events.submit(new BusinessEventDraft(b.entityId(), "BillEvidenceCancelled",
                        "BillEvidenceCancelled:" + b.id() + ":" + change.documentId(), change.seenOn(), "payables",
                        "bill", b.id(), new BillEvidence(b.id(), change.documentId(), null, change.seenOn(),
                        recoverable)));
            }
        }
        s.auditSystem(b.entityId(), "bill.evidence_changed", "bill", b.id(), b.number() + " evidence " + to,
                PaySupport.data("from", b.evidenceStatus(), "to", to, "documentId", change.documentId()));
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.strip();
    }
}
