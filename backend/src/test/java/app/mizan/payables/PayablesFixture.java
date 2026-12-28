package app.mizan.payables;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import app.mizan.ledger.LedgerSetup;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.ids.Ids;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A Books-mode sandbox with one cheque-paid supplier, BILL and PAYMENT_RUN policies, the EG chart and a bank account
 * (used by {@link PayablesFlowIT} and the R2 cases of {@code ConcurrencyIT}).
 */
public final class PayablesFixture {

    public static final String[] CLERK = {"payables:read", "bills:manage", "runs:prepare", "payments:release"};
    public static final String[] APPROVER = {"payables:read", "bills:approve", "approvals:read"};
    public static final String[] TREASURY = {"payables:read", "payments:release", "payments:manage"};

    public final MockMvc mvc;
    public final TestSandbox sandbox;
    public final UUID supplier;
    public final UUID expenseAccount;
    public final UUID bank;

    public PayablesFixture(MockMvc mvc, ApplicationContext context) {
        this.mvc = mvc;
        sandbox = TestSandbox.create(mvc);
        UUID e = sandbox.entityId();
        owner().sql("update legal_entity set mode = 'BOOKS' where id = :id").param("id", e).update();
        supplier = Ids.newId();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar, tax_id, email, settings)
                        values (:id, :t, 'SUPPLIER', :code, 'Alex Glass IT', 'الإسكندرية للزجاج', :taxId,
                                'ap@alexglass.example', cast(:s as jsonb))""")
                .param("id", supplier).param("t", sandbox.tenantId())
                .param("code", "IT-GLASS-" + supplier.toString().substring(30))
                .param("taxId", "9" + supplier.toString().substring(28).replaceAll("[^0-9]", "1"))
                .param("s", """
                        {"payables": {"paymentTermsDays": 30, "defaultMethod": "CHEQUE", "whtTaxCode": "EG-WHT-1",
                                      "currency": "EGP", "etaRegistered": false}}""")
                .update();
        policy("BILL", "{\"levels\":[{\"level\":1,\"permission\":\"bills:approve\"}],\"autoApproveCeilingMinor\":0}");
        policy("PAYMENT_RUN", "{\"levels\":[{\"level\":1,\"permission\":\"runs:approve\"}],"
                + "\"autoApproveCeilingMinor\":100000000000}");
        int accounts = owner().sql("select count(*) from ledger.account where entity_id = :e").param("e", e)
                .query(Integer.class).single();
        if (accounts == 0) {
            TransactionTemplate tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            asSystem(tx, sandbox.tenantId(), status -> {
                context.getBean(LedgerSetup.class).installEntity(e);
                return null;
            });
        }
        expenseAccount = owner().sql("select id from ledger.account where entity_id = :e and code = '5100'")
                .param("e", e).query(UUID.class).single();
        UUID existing = owner().sql("select id from banking.money_account where entity_id = :e and kind = 'BANK' "
                        + "order by code limit 1")
                .param("e", e).query(UUID.class).optional().orElse(null);
        if (existing == null) {
            UUID bankParty = Ids.newId();
            owner().sql("""
                            insert into party (id, tenant_id, kind, code, name_en, name_ar)
                            values (:id, :t, 'BANK', 'PCB-BANK', 'Pharaoh Commercial Bank', 'بنك')""")
                    .param("id", bankParty).param("t", sandbox.tenantId()).update();
            existing = Ids.newId();
            owner().sql("""
                            insert into banking.money_account (id, tenant_id, entity_id, code, kind, name, bank_party_id,
                                                               bank_name, currency, ledger_account_id, opening_date)
                            values (:id, :t, :e, 'PCB-EGP', 'BANK', 'PCB EGP', :b, 'PCB', 'EGP',
                                    (select id from ledger.account where entity_id = :e and code = '1110'),
                                    date '2026-11-01')""")
                    .param("id", existing).param("t", sandbox.tenantId()).param("e", e).param("b", bankParty)
                    .update();
        }
        bank = existing;
        owner().sql("update banking.money_account set first_cheque_number = 100241, opening_balance_minor = 100000000, "
                        + "last_closing_balance_minor = case when last_closing_balance_minor is null then null "
                        + "else 100000000 end where id = :id")
                .param("id", bank).update();
    }

    /** Another supplier of the sandbox (code {@code code}). */
    public UUID addSupplier(String code) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar, settings)
                        values (:id, :t, 'SUPPLIER', :c, :c, :c, cast(:s as jsonb))""")
                .param("id", id).param("t", sandbox.tenantId()).param("c", code + "-" + id.toString().substring(30))
                .param("s", "{\"payables\": {\"paymentTermsDays\": 30, \"defaultMethod\": \"CHEQUE\", "
                        + "\"currency\": \"EGP\"}}")
                .update();
        return id;
    }

    public void policy(String subject, String rules) {
        // the R2 seed (V162) already has an ACTIVE policy per subject: supersede it, then add the next version
        owner().sql("""
                        update approval_policy set state = 'SUPERSEDED'
                        where entity_id = :e and subject_type = :s and state = 'ACTIVE'""")
                .param("e", sandbox.entityId()).param("s", subject).update();
        owner().sql("""
                        insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from,
                                                     state, rules)
                        values (:id, :t, :e, :s,
                                (select coalesce(max(version), 0) + 1 from approval_policy
                                 where entity_id = :e and subject_type = :s),
                                date '2020-01-01', 'ACTIVE', cast(:r as jsonb))""")
                .param("id", Ids.newId()).param("t", sandbox.tenantId()).param("e", sandbox.entityId())
                .param("s", subject).param("r", rules).update();
    }

    /** A DRAFT bill of 30,210.00 (net 26,500.00 + VAT 3,710.00) created by the accountant. */
    public MvcResult createBill(UUID billId) throws Exception {
        return createBill(billId, supplier);
    }

    /** A DRAFT bill of 30,210.00 for {@code partyId}. */
    public MvcResult createBill(UUID billId, UUID partyId) throws Exception {
        String command = """
                {"kind": "INVOICE", "partyId": "%s", "vendorInvoiceNumber": "AG-%s", "billDate": "2026-11-01",
                 "receivedOn": "2026-11-02", "dueDate": "2026-12-01", "currency": "EGP", "category": "PACKAGING",
                 "description": "Glass jars", "acknowledgeDuplicates": false,
                 "lines": [{"lineNo": 1, "description": "Jars 500ml", "quantity": 1, "netMinor": 2650000,
                            "taxCode": "EG-VAT-14", "vatMinor": 371000, "accountId": "%s"}]}"""
                .formatted(partyId, billId.toString().substring(0, 8), expenseAccount);
        MvcResult created = mvc.perform(multipart(HttpMethod.PUT, "/api/bills/" + billId)
                        .file(new MockMultipartFile("command", "", MediaType.APPLICATION_JSON_VALUE,
                                command.getBytes(StandardCharsets.UTF_8)))
                        .header("If-None-Match", "*").with(sandbox.as(TestSandbox.ACCOUNTANT, CLERK)).with(xsrf()))
                .andReturn();
        assertThat(created.getResponse().getStatus()).as(created.getResponse().getContentAsString()).isEqualTo(201);
        return created;
    }

    /** Creates and submits a bill; returns the id of its BILL approval request. */
    public String submitBill(UUID billId) throws Exception {
        MvcResult created = createBill(billId);
        MvcResult submitted = mvc.perform(post("/api/bills/" + billId + "/transitions")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"to\": \"SUBMITTED\"}")
                        .header("If-Match", created.getResponse().getHeader("ETag"))
                        .with(sandbox.as(TestSandbox.ACCOUNTANT, CLERK)).with(xsrf()))
                .andReturn();
        assertThat(submitted.getResponse().getStatus()).as(submitted.getResponse().getContentAsString())
                .isEqualTo(200);
        return JsonPath.read(submitted.getResponse().getContentAsString(), "$.approvalRequestId");
    }

    public void approve(String approval) throws Exception {
        MvcResult decided = mvc.perform(post("/api/approval-requests/" + approval + "/decisions")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\": \"APPROVE\"}")
                        .header("If-Match", "\"0\"").with(sandbox.as(TestSandbox.FINANCE_MANAGER, APPROVER))
                        .with(xsrf()))
                .andReturn();
        assertThat(decided.getResponse().getStatus()).as(decided.getResponse().getContentAsString()).isEqualTo(200);
    }

    /** Proposes a run over the approved bills; returns the proposal response. */
    public MvcResult proposeRun(UUID runId) throws Exception {
        MvcResult proposed = mvc.perform(put("/api/payment-runs/" + runId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moneyAccountId\": \"%s\", \"horizonBusinessDays\": 5}".formatted(bank))
                        .header("If-None-Match", "*").with(sandbox.as(TestSandbox.ACCOUNTANT, CLERK)).with(xsrf()))
                .andReturn();
        assertThat(proposed.getResponse().getStatus()).as(proposed.getResponse().getContentAsString())
                .isEqualTo(201);
        return proposed;
    }

    /** Submits (auto-approved) and generates the cheque list; returns {etag, fileSha256}. */
    public String[] generate(UUID runId, String etag) throws Exception {
        etag = transition(runId, etag, "{\"to\": \"SUBMITTED\"}", sandbox.as(TestSandbox.ACCOUNTANT, CLERK), 200);
        etag = transition(runId, etag, "{\"to\": \"FILE_GENERATED\"}", sandbox.as(TestSandbox.TREASURER, TREASURY),
                200);
        MvcResult read = mvc.perform(get("/api/payment-runs/" + runId)
                .with(sandbox.as(TestSandbox.TREASURER, TREASURY))).andReturn();
        return new String[] {etag, JsonPath.read(read.getResponse().getContentAsString(), "$.currentFileSha256")};
    }

    public String transition(UUID runId, String etag, String body, RequestPostProcessor who, int expected)
            throws Exception {
        MvcResult r = mvc.perform(post("/api/payment-runs/" + runId + "/transitions")
                        .contentType(MediaType.APPLICATION_JSON).content(body).header("If-Match", etag).with(who)
                        .with(xsrf()))
                .andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(expected);
        return r.getResponse().getHeader("ETag");
    }

    public static String state(String table, UUID id) {
        return owner().sql("select state from payables." + table + " where id = :id").param("id", id)
                .query(String.class).single();
    }
}
