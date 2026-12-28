package app.mizan.payables.internal;

import static app.mizan.payables.PayablesFixture.APPROVER;
import static app.mizan.payables.PayablesFixture.CLERK;
import static app.mizan.payables.PayablesFixture.TREASURY;
import static app.mizan.payables.PayablesFixture.state;
import static app.mizan.platform.TestSandbox.ACCOUNTANT;
import static app.mizan.platform.TestSandbox.AUDITOR;
import static app.mizan.platform.TestSandbox.FINANCE_MANAGER;
import static app.mizan.platform.TestSandbox.TREASURER;
import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.payables.PayablesFixture;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.web.DomainException;
import app.mizan.tax.ReceivedDocumentStatusChanged;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The payables findings of the R2 review (docs/spec/r2-review-findings.md), one case per finding. */
@PlatformDataTest
class PayablesReviewIT {

    private static final String AUTO = "{\"levels\":[{\"level\":1,\"permission\":\"runs:approve\"}],"
            + "\"autoApproveCeilingMinor\":100000000000}";

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    BillService bills;

    @Autowired
    PaymentService payments;

    @Autowired
    PayrollService payroll;

    @Autowired
    PlatformTransactionManager transactionManager;

    PayablesFixture f;
    TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        f = new PayablesFixture(mvc, context);
        tx = new TransactionTemplate(transactionManager);
        f.policy("PAYMENT", AUTO);
        asSystem(tx, f.sandbox.tenantId(), s -> {
            context.getBean(app.mizan.postingrules.PostingRulesets.class).installSystemRulesets(f.sandbox.entityId());
            return null;
        });
    }

    /** The accountant signed in to the portal with one portal permission. */
    RequestPostProcessor portal(String permission, UUID party) {
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(token -> token.subject(f.sandbox.user(ACCOUNTANT).toString())
                        .audience(java.util.List.of("portal")).claim("tid", f.sandbox.tenantId().toString())
                        .claim("persona", "tester").claim("roles", java.util.List.of())
                        .claim("perms", java.util.List.of(permission))
                        .claim("ents", java.util.List.of(f.sandbox.entityId().toString()))
                        .claim("pty", party.toString()).claim("sv", f.sandbox.sessionVersion(ACCOUNTANT)))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority(permission));
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    MvcResult send(MockHttpServletRequestBuilder request, String body, RequestPostProcessor who, int status)
            throws Exception {
        MvcResult r = mvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(body).with(who).with(xsrf()))
                .andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(status);
        return r;
    }

    static String code(MvcResult r) throws Exception {
        return JsonPath.read(r.getResponse().getContentAsString(), "$.code");
    }

    MvcResult putBill(UUID id, String etag, int user, String extra, String line, int status) throws Exception {
        String command = """
                {"kind": "INVOICE", "partyId": "%s", "vendorInvoiceNumber": "RV-%s", "billDate": "2026-11-01",
                 "receivedOn": "2026-11-02", "dueDate": "2026-12-01", "currency": "EGP", "category": "PACKAGING",
                 "description": "Glass jars", "acknowledgeDuplicates": true, %s
                 "lines": [{"lineNo": 1, "description": "Jars", "quantity": 1, "accountId": "%s", %s}]}"""
                .formatted(f.supplier, id.toString().substring(24), extra, f.expenseAccount, line);
        var request = multipart(HttpMethod.PUT, "/api/bills/" + id).file(new MockMultipartFile("command", "",
                MediaType.APPLICATION_JSON_VALUE, command.getBytes(StandardCharsets.UTF_8)));
        MvcResult r = mvc.perform((etag == null ? request.header("If-None-Match", "*") : request.header("If-Match", etag))
                .with(f.sandbox.as(user, CLERK)).with(xsrf())).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(status);
        return r;
    }

    static final String LINE = "\"netMinor\": 2650000, \"taxCode\": \"EG-VAT-14\", \"vatMinor\": 371000";

    void terms(String json) {
        owner().sql("update party set settings = cast(:s as jsonb) where id = :id").param("s", json)
                .param("id", f.supplier).update();
    }

    void post_() {
        JobHandler handler = context.getBeansOfType(JobHandler.class).values().stream()
                .filter(h -> h.type().equals("ledger.post-events")).findFirst().orElseThrow();
        while (TestJobRunners.runDue(context, handler) > 0) {
            // drain
        }
        assertThat(owner().sql("select coalesce(string_agg(event_key || ' ' || status || ' ' || coalesce(last_error, ''), "
                        + "'; '), '') from ledger.business_event where tenant_id = :t and status <> 'POSTED'")
                .param("t", f.sandbox.tenantId()).query(String.class).single()).isEmpty();
    }

    /** Net functional amount on an account over the events whose payload names {@code id}. */
    long net(String systemKey, UUID id) {
        return owner().sql("""
                        select coalesce(sum(p.functional_amount_minor), 0) from ledger.posting p
                        join ledger.journal j on j.id = p.journal_id
                        join ledger.business_event e on e.id = j.business_event_id
                        join ledger.account a on a.id = p.account_id
                        where a.entity_id = :e and a.system_key = :k and e.payload::text like '%' || :id || '%'""")
                .param("e", f.sandbox.entityId()).param("k", systemKey).param("id", id.toString())
                .query(Long.class).single();
    }

    long item(String key) {
        return owner().sql("select coalesce(sum(balance_minor), 0) from ledger.open_item where entity_id = :e "
                        + "and item_key = :k").param("e", f.sandbox.entityId()).param("k", key)
                .query(Long.class).single();
    }

    UUID release(UUID run, MvcResult proposed) throws Exception {
        String[] generated = f.generate(run, proposed.getResponse().getHeader("ETag"));
        f.transition(run, generated[0], "{\"to\": \"RELEASED\", \"fileSha256\": \"%s\"}".formatted(generated[1]),
                f.sandbox.asSteppedUp(TREASURER, TREASURY), 200);
        return owner().sql("select id from payables.payment where run_id = :r").param("r", run).query(UUID.class)
                .single();
    }

    UUID prepayment(long amount) throws Exception {
        MvcResult r = send(post("/api/payments").header("Idempotency-Key", Ids.newId().toString()), """
                {"kind": "PREPAYMENT", "method": "CHEQUE", "partyId": "%s", "currency": "EGP", "amountMinor": %d,
                 "purpose": "Deposit for jars", "neededBy": "2026-12-01"}""".formatted(f.supplier, amount),
                f.sandbox.as(FINANCE_MANAGER, TREASURY), 201);
        return UUID.fromString(JsonPath.read(r.getResponse().getContentAsString(), "$.id"));
    }

    UUID clearedPrepayment(long amount) throws Exception {
        UUID id = prepayment(amount);
        UUID run = Ids.newId();
        assertThat(release(run, f.proposeRun(run))).isEqualTo(id);
        event(id, "PRESENTED");
        owner().sql("update payables.payment set state = 'CLEARED', cleared_on = date '2026-12-02' where id = :id")
                .param("id", id).update();
        return id;
    }

    void event(UUID payment, String type) throws Exception {
        MvcResult read = mvc.perform(get("/api/payments/" + payment).with(f.sandbox.as(TREASURER, TREASURY)))
                .andReturn();
        send(post("/api/payments/" + payment + "/events").header("If-Match", read.getResponse().getHeader("ETag")),
                "{\"type\": \"%s\", \"occurredOn\": \"2026-12-02\"}".formatted(type),
                f.sandbox.as(TREASURER, TREASURY), 200);
    }

    void evidence(UUID bill, UUID document, String from, String to) {
        asSystem(tx, f.sandbox.tenantId(), s -> {
            bills.evidenceChanged(new ReceivedDocumentStatusChanged(f.sandbox.entityId(), document, bill, from, to,
                    LocalDate.of(2026, 11, 20)));
            return null;
        });
    }

    void voidBill(UUID bill) throws Exception {
        MvcResult read = mvc.perform(get("/api/bills/" + bill).with(f.sandbox.as(ACCOUNTANT, CLERK))).andReturn();
        String[] approver = {"payables:read", "bills:manage", "bills:approve"};
        send(post("/api/bills/" + bill + "/transitions").header("If-Match", read.getResponse().getHeader("ETag")),
                "{\"to\": \"VOIDED\", \"reason\": \"entered twice\"}", f.sandbox.as(FINANCE_MANAGER, approver), 200);
    }

    String treatment(UUID bill) {
        return owner().sql("select vat_treatment from payables.bill_line where bill_id = :b").param("b", bill)
                .query(String.class).single();
    }

    // --- M4: discounts and prepayments --------------------------------------------------------------------------------

    @Test
    void aRunTakesTheEarlyDiscountAndTheLedgerClosesTheBill() throws Exception {
        terms("{\"payables\": {\"paymentTermsDays\": 30, \"defaultMethod\": \"CHEQUE\", \"currency\": \"EGP\", "
                + "\"etaRegistered\": false, \"earlyDiscountDays\": 60, \"earlyDiscountBp\": 200}}");
        UUID bill = Ids.newId();
        f.approve(f.submitBill(bill));
        UUID run = Ids.newId();
        UUID payment = release(run, f.proposeRun(run));
        post_();

        assertThat(owner().sql("select gross_minor || ':' || discount_minor || ':' || amount_minor "
                + "from payables.payment where id = :id").param("id", payment).query(String.class).single())
                .isEqualTo("3021000:53000:2968000");
        assertThat(owner().sql("select total_minor - allocated_minor from payables.bill where id = :b")
                .param("b", bill).query(Long.class).single()).isZero();
        assertThat(item("BILL:" + bill)).isZero();
        assertThat(net("PURCHASE_DISCOUNTS", payment)).isEqualTo(-53_000);
    }

    @Test
    void aRunNetsTheVendorsPrepaymentAndAFailedPaymentGivesItBack() throws Exception {
        UUID advance = clearedPrepayment(500_000);
        UUID bill = Ids.newId();
        f.approve(f.submitBill(bill));
        UUID run = Ids.newId();
        UUID payment = release(run, f.proposeRun(run));
        post_();
        // 30,210.00 - 5,000.00 prepaid - 265.00 withheld
        assertThat(owner().sql("select amount_minor from payables.payment where id = :id").param("id", payment)
                .query(Long.class).single()).isEqualTo(3_021_000 - 500_000 - 26_500);
        assertThat(item("BILL:" + bill)).isZero();
        assertThat(item("SUPADV:" + advance)).isZero();

        event(payment, "CANCELLED");
        post_();
        assertThat(owner().sql("select advance_settled_minor from payables.payment where id = :id")
                .param("id", advance).query(Long.class).single()).isZero();
        assertThat(item("SUPADV:" + advance)).isEqualTo(500_000);
        assertThat(item("BILL:" + bill)).isEqualTo(-3_021_000);
    }

    // --- M5, M7, M11, M12: VAT evidence ---------------------------------------------------------------------------------

    @Test
    void voidingReversesTheEvidenceEventsToo() throws Exception {
        UUID bill = Ids.newId();
        f.approve(f.submitBill(bill));
        owner().sql("update payables.bill set evidence_status = 'VALID' where id = :b").param("b", bill).update();
        evidence(bill, Ids.newId(), "VALID", "CANCELLED");
        post_();
        assertThat(net("INPUT_VAT_PENDING", bill)).isEqualTo(371_000);
        assertThat(net("INPUT_VAT", bill)).isZero();

        voidBill(bill);
        post_();
        assertThat(net("INPUT_VAT_PENDING", bill)).isZero();
        assertThat(net("INPUT_VAT", bill)).isZero();
        assertThat(net("ACCOUNTS_PAYABLE", bill)).isZero();
    }

    @Test
    void evidenceBeforeApprovalChangesTheLinesAndPostsNothing() throws Exception {
        UUID bill = Ids.newId();
        String approval = f.submitBill(bill);
        owner().sql("update payables.bill set evidence_status = 'VALID' where id = :b").param("b", bill).update();
        UUID document = Ids.newId();
        evidence(bill, document, "VALID", "CANCELLED");
        assertThat(treatment(bill)).isEqualTo("PENDING_EVIDENCE");
        evidence(bill, document, "CANCELLED", "VALID");
        assertThat(treatment(bill)).isEqualTo("RECOVERABLE");
        evidence(bill, document, "VALID", "CANCELLED");
        f.approve(approval);
        post_();
        assertThat(net("INPUT_VAT_PENDING", bill)).isEqualTo(371_000);
        assertThat(net("INPUT_VAT", bill)).isZero();
    }

    @Test
    void theEvidenceOfACreditNoteMovesNegativeVat() throws Exception {
        UUID invoice = Ids.newId();
        f.approve(f.submitBill(invoice));
        UUID credit = Ids.newId();
        MvcResult created = putBill(credit, null, ACCOUNTANT, "\"relatedBillId\": \"" + invoice + "\",",
                "\"netMinor\": 100000, \"taxCode\": \"EG-VAT-14\", \"vatMinor\": 14000", 201, "CREDIT_NOTE");
        MvcResult submitted = send(post("/api/bills/" + credit + "/transitions").header("If-Match",
                created.getResponse().getHeader("ETag")), "{\"to\": \"SUBMITTED\"}",
                f.sandbox.as(ACCOUNTANT, CLERK), 200);
        f.approve(JsonPath.read(submitted.getResponse().getContentAsString(), "$.approvalRequestId"));
        owner().sql("update payables.bill set evidence_status = 'VALID' where id = :b").param("b", credit).update();
        evidence(credit, Ids.newId(), "VALID", "CANCELLED");
        post_();
        assertThat(net("INPUT_VAT", credit)).isZero();
        assertThat(net("INPUT_VAT_PENDING", credit)).isEqualTo(-14_000);
    }

    MvcResult putBill(UUID id, String etag, int user, String extra, String line, int status, String kind)
            throws Exception {
        // the last "kind" of the object wins
        return putBill(id, etag, user, extra + " \"kind\": \"" + kind + "\",", line, status);
    }

    @Test
    void aLineWithoutVatTreatmentRefusesVat() throws Exception {
        MvcResult refused = putBill(Ids.newId(), null, ACCOUNTANT, "",
                "\"netMinor\": 100000, \"taxCode\": \"EG-VAT-14\", \"vatTreatment\": \"NONE\", \"vatMinor\": 14000",
                422);
        assertThat(code(refused)).isEqualTo("vat_not_allowed");
    }

    // --- M13: payroll imported again ------------------------------------------------------------------------------------

    @Test
    void aNewPayrollRevisionCancelsTheRequestedTaxPayments() {
        UUID authority = party("TAX_AUTHORITY", "SI-IT");
        UUID payment = asSystem(tx, f.sandbox.tenantId(), s -> payments.request(f.sandbox.entityId(), "TAX", "TRANSFER",
                authority, "EGP", 90_000, "Social insurance 2025-01", LocalDate.of(2026, 12, 15), "SI:2025-01",
                "SOCIAL_INSURANCE_PAYABLE", false));
        asSystem(tx, f.sandbox.tenantId(), s -> {
            payroll.supersede(f.sandbox.entityId(), Ids.newId(), Ids.newId(), "2025-01");
            return null;
        });
        assertThat(state("payment", payment)).isEqualTo("CANCELLED");
    }

    UUID party(String kind, String code) {
        UUID id = Ids.newId();
        owner().sql("insert into party (id, tenant_id, kind, code, name_en, name_ar) values (:id, :t, :k, :c, :c, :c)")
                .param("id", id).param("t", f.sandbox.tenantId()).param("k", kind)
                .param("c", code + id.toString().substring(28)).update();
        return id;
    }

    // --- SEC-A1, A5, A10: caps and separation of duties --------------------------------------------------------------------

    @Test
    void aReleaseAboveTheGrantsCapIsRefused() throws Exception {
        f.approve(f.submitBill(Ids.newId()));
        UUID run = Ids.newId();
        MvcResult proposed = f.proposeRun(run);
        String[] generated = f.generate(run, proposed.getResponse().getHeader("ETag"));
        owner().sql("update role_grant set amount_cap_minor = 100000 where user_id = :u")
                .param("u", f.sandbox.user(TREASURER)).update();
        MvcResult refused = send(post("/api/payment-runs/" + run + "/transitions").header("If-Match", generated[0]),
                "{\"to\": \"RELEASED\", \"fileSha256\": \"%s\"}".formatted(generated[1]),
                f.sandbox.asSteppedUp(TREASURER, TREASURY), 403);
        assertThat(code(refused)).isEqualTo("amount_cap_exceeded");
        assertThat(state("payment_run", run)).isEqualTo("FILE_GENERATED");
    }

    @Test
    void aCashPaymentAboveTheGrantsCapIsRefused() throws Exception {
        UUID box = Ids.newId();
        owner().sql("""
                        insert into banking.money_account (id, tenant_id, entity_id, code, kind, name, currency,
                                                           ledger_account_id, opening_date, custodian_user_id)
                        select :id, m.tenant_id, m.entity_id, 'CAP-BOX', 'CASH_BOX', 'Cap box', 'EGP',
                               m.ledger_account_id, m.opening_date, :u
                        from banking.money_account m where m.id = :bank""")
                .param("id", box).param("bank", f.bank).param("u", f.sandbox.user(TREASURER)).update();
        UUID payment = asSystem(tx, f.sandbox.tenantId(), s -> payments.request(f.sandbox.entityId(), "TAX", "CASH",
                party("TAX_AUTHORITY", "CAP-IT"), "EGP", 90_000, "Stamp duty", LocalDate.of(2026, 12, 1), "TAX:CAP-1",
                "SOCIAL_INSURANCE_PAYABLE", false));
        owner().sql("update payables.payment set state = 'APPROVED' where id = :id").param("id", payment).update();
        owner().sql("update role_grant set amount_cap_minor = 89999 where user_id = :u")
                .param("u", f.sandbox.user(TREASURER)).update();
        String[] cashier = {"payables:read", "payments:manage", "payments:release", "cash:manage"};
        MvcResult read = mvc.perform(get("/api/payments/" + payment).with(f.sandbox.as(TREASURER, cashier)))
                .andReturn();
        MvcResult refused = send(post("/api/payments/" + payment + "/events")
                        .header("If-Match", read.getResponse().getHeader("ETag")),
                "{\"type\": \"PAID_CASH\", \"occurredOn\": \"2026-12-01\", \"moneyAccountId\": \"" + box + "\"}",
                f.sandbox.as(TREASURER, cashier), 403);
        assertThat(code(refused)).isEqualTo("amount_cap_exceeded");
        assertThat(state("payment", payment)).isEqualTo("APPROVED");
    }

    /** r2a D9: skipped even though an older account is still active. */
    @Test
    void aVendorWithAPendingBankChangeIsNotPaid() throws Exception {
        terms("{\"payables\": {\"paymentTermsDays\": 30, \"defaultMethod\": \"TRANSFER\", \"currency\": \"EGP\"}}");
        UUID bill = Ids.newId();
        f.approve(f.submitBill(bill));
        payeeAccount("ACTIVE");
        payeeAccount("REQUESTED");
        MvcResult proposed = f.proposeRun(Ids.newId());
        assertThat(proposed.getResponse().getContentAsString()).contains("PENDING_BANK_CHANGE");
        assertThat(state("bill", bill)).isEqualTo("APPROVED");

        owner().sql("update party_bank_account set state = 'REJECTED' where party_id = :p and state = 'REQUESTED'")
                .param("p", f.supplier).update();
        f.proposeRun(Ids.newId());
        assertThat(state("bill", bill)).as("decided, so the next run pays the active account").isEqualTo("SCHEDULED");
    }

    void payeeAccount(String state) {
        owner().sql("""
                        insert into party_bank_account (id, tenant_id, party_id, currency, bank_name,
                            account_holder_name, iban_ciphertext, iban_key_id, iban_hmac, iban_last4, state, origin,
                            requested_by, requested_at)
                        values (:id, :t, :p, 'EGP', 'Test bank', 'Alex Glass IT', '\\x00', 'test', '\\x00', '0001', :s,
                                'OPENING', :u, now())""")
                .param("id", Ids.newId()).param("t", f.sandbox.tenantId()).param("p", f.supplier).param("s", state)
                .param("u", f.sandbox.user(ACCOUNTANT)).update();
    }

    @Test
    void onlyThePreparerSubmitsARunAndNeverApprovesIt() throws Exception {
        f.policy("PAYMENT_RUN", "{\"levels\":[{\"level\":1,\"permission\":\"runs:approve\"}],"
                + "\"autoApproveCeilingMinor\":0}");
        f.approve(f.submitBill(Ids.newId()));
        UUID run = Ids.newId();
        String etag = f.proposeRun(run).getResponse().getHeader("ETag");
        MvcResult other = send(post("/api/payment-runs/" + run + "/transitions").header("If-Match", etag),
                "{\"to\": \"SUBMITTED\"}", f.sandbox.as(FINANCE_MANAGER, CLERK), 409);
        assertThat(other.getResponse().getContentAsString()).contains("segregation_of_duties")
                .contains("run_preparer_only");
        MvcResult submitted = send(post("/api/payment-runs/" + run + "/transitions").header("If-Match", etag),
                "{\"to\": \"SUBMITTED\"}", f.sandbox.as(ACCOUNTANT, CLERK), 200);
        assertThat(submitted.getResponse().getStatus()).isEqualTo(200);
        assertThat(state("payment_run", run)).isNotEqualTo("APPROVED");
    }

    @Test
    void whoeverLastEditedABillCannotApproveIt() throws Exception {
        UUID bill = Ids.newId();
        String etag = f.createBill(bill).getResponse().getHeader("ETag");
        // the finance manager rewrites the accountant's draft, the accountant submits it
        etag = putBill(bill, etag, FINANCE_MANAGER, "", LINE, 200).getResponse().getHeader("ETag");
        MvcResult submitted = send(post("/api/bills/" + bill + "/transitions").header("If-Match", etag),
                "{\"to\": \"SUBMITTED\"}", f.sandbox.as(ACCOUNTANT, CLERK), 200);
        String approval = JsonPath.read(submitted.getResponse().getContentAsString(), "$.approvalRequestId");
        MvcResult refused = send(post("/api/approval-requests/" + approval + "/decisions").header("If-Match", "\"0\""),
                "{\"decision\": \"APPROVE\"}", f.sandbox.as(FINANCE_MANAGER, APPROVER), 409);
        assertThat(code(refused)).isEqualTo("segregation_of_duties");
        assertThat(state("bill", bill)).isEqualTo("SUBMITTED");
    }

    // --- SEC-A2, A7, A8, A11 -------------------------------------------------------------------------------------------

    @Test
    void aPaymentFileIsAPaymentFileForWhoeverMayReleaseIt() throws Exception {
        f.approve(f.submitBill(Ids.newId()));
        UUID run = Ids.newId();
        f.generate(run, f.proposeRun(run).getResponse().getHeader("ETag"));
        UUID document = owner().sql("select id from document where tenant_id = :t and kind = 'PAYMENT_FILE'")
                .param("t", f.sandbox.tenantId()).query(UUID.class).single();
        assertThat(mvc.perform(get("/api/documents/" + document + "/content")
                .with(f.sandbox.as(AUDITOR, "payables:read"))).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(get("/api/documents/" + document + "/content")
                .with(f.sandbox.as(TREASURER, TREASURY))).andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void aBillSettlesOnlyItsOwnVendorsPrepayment() throws Exception {
        UUID advance = prepayment(500_000);
        owner().sql("update payables.payment set party_id = :p where id = :id").param("p", f.addSupplier("OTHER"))
                .param("id", advance).update();
        MvcResult refused = putBill(Ids.newId(), null, ACCOUNTANT, "\"advancePaymentId\": \"" + advance + "\",", LINE,
                422);
        assertThat(code(refused)).isEqualTo("advance_not_own");
    }

    @Test
    void thePortalChecksThePermissionOfTheKind() throws Exception {
        UUID employee = party("EMPLOYEE", "EMP-IT");
        owner().sql("update party set user_id = :u where id = :id").param("u", f.sandbox.user(ACCOUNTANT))
                .param("id", employee).update();
        for (String[] c : new String[][] {{"ADVANCE", "portal:supplier"}, {"BILL", "portal:spend"}}) {
            MvcResult r = mvc.perform(multipart("/api/portal/requests").file(new MockMultipartFile("command", "",
                            MediaType.APPLICATION_JSON_VALUE, ("{\"kind\": \"" + c[0] + "\", \"amountMinor\": 1000, "
                            + "\"purpose\": \"Trip to Giza\"}").getBytes(StandardCharsets.UTF_8)))
                    .header("Idempotency-Key", Ids.newId().toString())
                    .with(portal(c[1], employee)).with(xsrf())).andReturn();
            assertThat(r.getResponse().getStatus()).as(c[0] + r.getResponse().getContentAsString()).isEqualTo(403);
            assertThat(code(r)).isEqualTo("missing_permission");
        }
    }

    @Test
    void anEmptyReceiptPartIsNoReceipt() throws Exception {
        UUID employee = party("EMPLOYEE", "EMP-IT");
        owner().sql("update party set user_id = :u where id = :id").param("u", f.sandbox.user(ACCOUNTANT))
                .param("id", employee).update();
        owner().sql("""
                        update legal_entity set settings = coalesce(settings, '{}'::jsonb)
                            || '{"expensePolicy": {"receiptRequiredAboveMinor": 10000}}'::jsonb where id = :e""")
                .param("e", f.sandbox.entityId()).update();
        String claim = "{\"kind\": \"CLAIM\", \"purpose\": \"Trip to Giza\", \"lines\": [{\"description\": \"Taxi\", "
                + "\"amountMinor\": 20000, \"expenseCategory\": \"TRAVEL\", \"receiptPart\": \"r1\"}]}";
        MvcResult r = mvc.perform(multipart("/api/portal/requests")
                .file(new MockMultipartFile("command", "", MediaType.APPLICATION_JSON_VALUE,
                        claim.getBytes(StandardCharsets.UTF_8)))
                .file(new MockMultipartFile("r1", "receipt.png", "image/png", new byte[0]))
                .header("Idempotency-Key", Ids.newId().toString())
                .with(portal("portal:spend", employee)).with(xsrf())).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(422);
        assertThat(code(r)).isEqualTo("receipt_required");
    }

    @Test
    void aTaxPaymentGoesOnlyToAnAuthority() throws Exception {
        UUID entity = f.sandbox.entityId();
        String key = "SI:2026-11";
        UUID statement = Ids.newId();
        asSystem(tx, f.sandbox.tenantId(), s -> context.getBean(app.mizan.ledger.BusinessEvents.class).submit(
                app.mizan.ledger.BusinessEventDraft.of(entity, "PayrollImported", LocalDate.of(2026, 11, 30), "payables",
                        "statement", statement, new app.mizan.payables.PayrollImported(statement, "2026-11",
                                LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 3), "EGP", 100_000, 11_000, 18_750,
                                4_000, 85_000, java.util.List.of(new app.mizan.payables.PayrollImported.CostCenter(
                                        "OPS", 100_000, 18_750))))));
        post_();
        assertThat(item(key)).isEqualTo(-29_750);
        assertThatThrownBy(() -> asSystem(tx, f.sandbox.tenantId(), s -> payments.request(entity, "TAX", "CHEQUE",
                f.supplier, "EGP", 100, "Insurance", LocalDate.of(2026, 12, 15), key, "SALES", true)))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo("invalid_party"));
        UUID authority = party("TAX_AUTHORITY", "SI-IT");
        UUID payment = asSystem(tx, f.sandbox.tenantId(), s -> payments.request(entity, "TAX", "CHEQUE", authority,
                "EGP", 100, "Insurance", LocalDate.of(2026, 12, 15), key, "SALES", true));
        assertThat(owner().sql("select allocations -> 0 ->> 'accountKey' from payables.payment where id = :id")
                .param("id", payment).query(String.class).single()).as("the item's account, not the caller's")
                .isEqualTo("SOCIAL_INSURANCE_PAYABLE");
    }
}
