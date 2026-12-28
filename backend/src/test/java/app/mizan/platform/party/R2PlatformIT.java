package app.mizan.platform.party;

import static app.mizan.platform.TestSandbox.ACCOUNTANT;
import static app.mizan.platform.TestSandbox.ANALYST;
import static app.mizan.platform.TestSandbox.FINANCE_MANAGER;
import static app.mizan.platform.TestSandbox.OWNER;
import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.PlatformTestBeans;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.money.Money;
import app.mizan.platform.security.DemoBrowser;
import app.mizan.platform.time.AppClock;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * R2 platform behaviour on a sandbox of the seed (PLAT lane): payee bank-account dual control (VERIFY call-back,
 * step-up approval, cooling-off, activation), LINE_MANAGER levels and RETURN, the portal audience fence, and the R2
 * seed rows.
 */
@PlatformServicesTest
class R2PlatformIT {

    private static final UUID CAIRO_PRINT = UUID.fromString("00000000-0000-0000-0005-000000000221");
    private static final UUID EMP_SADEL = UUID.fromString("00000000-0000-0000-0005-000000000211");
    private static final int EMPLOYEE = 8;

    @Autowired
    MockMvc mvc;

    @Autowired
    Approvals approvals;

    @Autowired
    PayeeBankAccounts bankAccounts;

    @Autowired
    AppClock clock;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JsonMapper json;

    TestSandbox sandbox;
    TransactionTemplate transactions;

    @BeforeEach
    void sandbox() {
        transactions = new TransactionTemplate(transactionManager);
        sandbox = TestSandbox.create(mvc);
    }

    /** SEC-A3: the number that verifies a bank change is not an address-book field. */
    @Test
    void theCallBackNumberAndTheUserLinksNeedTheirOwnPermission() throws Exception {
        UUID party = Ids.remap(CAIRO_PRINT, sandbox.tenantId());
        var row = app.mizan.platform.tenancy.TestTenants.owner()
                .sql("select code, name_en, name_ar, version from party where id = :id").param("id", party).query()
                .singleRow();
        String body = "{\"kind\": \"SUPPLIER\", \"code\": \"%s\", \"nameEn\": \"%s\", \"nameAr\": \"%s\", "
                .formatted(row.get("code"), row.get("name_en"), row.get("name_ar"));
        String phone = body + "\"settings\": {\"payables\": {\"callbackPhone\": \"+20 100 000 0000\"}}}";
        assertThat(putParty(party, phone, "vendors:manage").getStatus()).isEqualTo(403);
        assertThat(putParty(party, body + "\"managerUserId\": \"" + sandbox.user(ACCOUNTANT) + "\"}", "vendors:manage")
                .getStatus()).isEqualTo(403);
        // leaving the number out keeps it
        assertThat(putParty(party, body + "\"settings\": {\"payables\": {\"paymentTermsDays\": 45}}}", "vendors:manage")
                .getStatus()).isEqualTo(200);
        assertThat(callbackPhone(party)).isEqualTo("+20 2 2789 1122");
        assertThat(putParty(party, phone, "vendors:manage", "bankaccounts:approve").getStatus()).isEqualTo(200);
        assertThat(callbackPhone(party)).isEqualTo("+20 100 000 0000");
    }

    org.springframework.mock.web.MockHttpServletResponse putParty(UUID party, String body, String... permissions)
            throws Exception {
        int version = app.mizan.platform.tenancy.TestTenants.owner().sql("select version from party where id = :id")
                .param("id", party).query(Integer.class).single();
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/parties/{id}", party).contentType(MediaType.APPLICATION_JSON).content(body)
                .header("If-Match", "\"" + version + "\"").with(sandbox.as(ACCOUNTANT, permissions)).with(xsrf()))
                .andReturn().getResponse();
    }

    static String callbackPhone(UUID party) {
        return app.mizan.platform.tenancy.TestTenants.owner()
                .sql("select settings #>> '{payables,callbackPhone}' from party where id = :id").param("id", party)
                .query(String.class).single();
    }

    @Test
    void aBankChangeNeedsACallBackAStepUpApprovalAndCoolingOff() throws Exception {
        UUID party = Ids.remap(CAIRO_PRINT, sandbox.tenantId());
        String command = """
                {"op": "PROPOSE", "currency": "EGP", "bankName": "Nile Commercial Bank (fictional)",
                 "accountHolderName": "Cairo Print House", "iban": "EG78 0092 0045 2000 0000 3113 0056 2"}
                """;
        MvcResult proposed = mvc.perform(multipart("/api/parties/{id}/bank-accounts", party)
                .file(new MockMultipartFile("command", "", MediaType.APPLICATION_JSON_VALUE,
                        command.getBytes(StandardCharsets.UTF_8)))
                .with(sandbox.as(ACCOUNTANT, "vendors:manage")).with(xsrf())).andReturn();
        assertThat(proposed.getResponse().getStatus()).as(proposed.getResponse().getContentAsString()).isEqualTo(201);
        assertThat((String) json(proposed, "$.state")).isEqualTo("REQUESTED");
        assertThat((String) json(proposed, "$.ibanLast4")).isEqualTo("0562");
        assertThat(proposed.getResponse().getContentAsString()).doesNotContain("EG78");
        UUID accountId = UUID.fromString(json(proposed, "$.id"));
        UUID requestId = UUID.fromString(json(proposed, "$.approvalRequestId"));

        MvcResult again = mvc.perform(multipart("/api/parties/{id}/bank-accounts", party)
                .file(new MockMultipartFile("command", "", MediaType.APPLICATION_JSON_VALUE,
                        command.getBytes(StandardCharsets.UTF_8)))
                .with(sandbox.as(ACCOUNTANT, "vendors:manage")).with(xsrf())).andReturn();
        assertThat(again.getResponse().getStatus()).isEqualTo(409);

        MvcResult noEvidence = decide(requestId, session(FINANCE_MANAGER, null, "bankaccounts:verify"), "\"0\"",
                "{\"decision\": \"APPROVE\"}");
        assertThat(noEvidence.getResponse().getStatus()).isEqualTo(422);
        assertThat((String) json(noEvidence, "$.code")).isEqualTo("evidence_required");

        MvcResult wrongNumber = decide(requestId, session(FINANCE_MANAGER, null, "bankaccounts:verify"), "\"0\"", """
                {"decision": "APPROVE", "evidence": {"callBackNumber": "+20 100 000 0000", "calledAt": "2026-12-02T10:00:00Z"}}
                """);
        assertThat(wrongNumber.getResponse().getStatus()).isEqualTo(422);
        assertThat((String) json(wrongNumber, "$.code")).isEqualTo("callback_number_not_on_file");

        MvcResult verified = decide(requestId, session(FINANCE_MANAGER, null, "bankaccounts:verify"), "\"0\"", """
                {"decision": "APPROVE", "evidence": {"callBackNumber": "+20 2 2789 1122", "calledAt": "2026-12-02T10:00:00Z"}}
                """);
        assertThat(verified.getResponse().getStatus()).as(verified.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(state(accountId)).isEqualTo("VERIFIED");

        MvcResult noStepUp = decide(requestId, session(OWNER, null, "bankaccounts:approve"), "\"1\"",
                "{\"decision\": \"APPROVE\"}");
        assertThat(noStepUp.getResponse().getStatus()).isEqualTo(403);
        assertThat((String) json(noStepUp, "$.code")).isEqualTo("step_up_required");

        MvcResult approved = decide(requestId, session(OWNER, Instant.now(), "bankaccounts:approve"), "\"1\"",
                "{\"decision\": \"APPROVE\"}");
        assertThat(approved.getResponse().getStatus()).as(approved.getResponse().getContentAsString()).isEqualTo(200);
        assertThat((String) json(approved, "$.state")).isEqualTo("APPROVED");
        assertThat(state(accountId)).isEqualTo("COOLING_OFF");

        LocalDate today = asSystem(transactions, sandbox.tenantId(), status -> clock.today());
        int activated = asSystem(transactions, sandbox.tenantId(), status -> bankAccounts.activateDue(today.plusDays(10)));
        assertThat(activated).isGreaterThanOrEqualTo(1);
        assertThat(state(accountId)).isEqualTo("ACTIVE");
        java.util.Optional<PayeeAccount> payeeAccount = asSystem(transactions, sandbox.tenantId(),
                status -> bankAccounts.active(party, "EGP"));
        assertThat(payeeAccount)
                .hasValueSatisfying(payee -> assertThat(payee.iban()).isEqualTo("EG780092004520000000311300562"));
        assertThat(owner().sql("""
                        select count(*) from audit_event where tenant_id = :t and subject_id = :id
                          and action in ('bankaccount.requested', 'bankaccount.activated')
                        """).param("t", sandbox.tenantId()).param("id", accountId.toString())
                .query(Integer.class).single()).isEqualTo(2);
        assertThat(owner().sql("select iban_ciphertext is not null from party_bank_account where id = :id")
                .param("id", accountId).query(Boolean.class).single()).isTrue();
    }

    @Test
    void lineManagerLevelsAreDecidedByTheManagerAndRequestsCanBeReturned() throws Exception {
        owner().sql("""
                        insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from,
                                                     state, rules)
                        values (:id, :tenantId, :entityId, :subjectType, 1, date '2026-01-01', 'ACTIVE',
                                cast(:rules as jsonb))
                        """)
                .param("id", Ids.newId()).param("tenantId", sandbox.tenantId()).param("entityId", sandbox.entityId())
                .param("subjectType", PlatformTestBeans.TEST_SUBJECT)
                .param("rules", """
                        {"levels": [{"level": 1, "kind": "LINE_MANAGER", "fallbackPermission": "writeoffs:approve", "maxAmountMinor": 0},
                                    {"level": 2, "permission": "writeoffs:approve"}]}
                        """)
                .update();
        UUID claimant = sandbox.user(11);
        ApprovalRef ref = asSystem(transactions, sandbox.tenantId(), status -> approvals.open(new OpenApproval(
                sandbox.entityId(), PlatformTestBeans.TEST_SUBJECT, Ids.newId(), claimant, Money.of(50_000, "EGP"),
                "Claim", json.createObjectNode(), Ids.remap(EMP_SADEL, sandbox.tenantId()), "MEALS")));
        assertThat(ref.requiredLevels()).isEqualTo(2);

        MvcResult notManager = decide(ref.requestId(), session(ANALYST, null), "\"0\"", "{\"decision\": \"APPROVE\"}");
        assertThat(notManager.getResponse().getStatus()).isEqualTo(403);

        MvcResult manager = decide(ref.requestId(), portalSession(EMPLOYEE), "\"0\"", "{\"decision\": \"APPROVE\"}");
        assertThat(manager.getResponse().getStatus()).as(manager.getResponse().getContentAsString()).isEqualTo(200);
        assertThat((Integer) json(manager, "$.currentLevel")).isEqualTo(1);

        MvcResult returned = decide(ref.requestId(), session(FINANCE_MANAGER, null, "writeoffs:approve"), "\"1\"",
                "{\"decision\": \"RETURN\", \"reason\": \"Attach the receipt\"}");
        assertThat(returned.getResponse().getStatus()).as(returned.getResponse().getContentAsString()).isEqualTo(200);
        assertThat((String) json(returned, "$.state")).isEqualTo("RETURNED");
    }

    @Test
    void portalSessionsStayInsideThePortal() throws Exception {
        DemoBrowser portal = new DemoBrowser(mvc);
        MvcResult login = portal.loginAs("employee2");
        assertThat(login.getResponse().getStatus()).as(login.getResponse().getContentAsString()).isEqualTo(200);

        assertThat(portal.get("/api/auth/me").getResponse().getStatus()).isEqualTo(200);
        MvcResult fenced = portal.get("/api/approval-requests");
        assertThat(fenced.getResponse().getStatus()).isEqualTo(401);
        assertThat(sandbox.browser().get("/api/portal/me").getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void theSeedHasTheR2Rows() {
        UUID tenant = sandbox.tenantId();
        assertThat(owner().sql("select count(*) from approval_policy where tenant_id = :t and subject_type in "
                        + "('BANK_ACCOUNT', 'EXPENSE_CLAIM', 'PERIOD_REOPEN') and entity_id = :e")
                .param("t", tenant).param("e", sandbox.entityId()).query(Integer.class).single()).isEqualTo(3);
        assertThat(owner().sql("select count(*) from party where tenant_id = :t and code in ('CAIRO-PRINT', 'SALLA')")
                .param("t", tenant).query(Integer.class).single()).isEqualTo(2);
        assertThat(owner().sql("select count(*) from legal_entity where tenant_id = :t and code = 'SA01'")
                .param("t", tenant).query(Integer.class).single()).isEqualTo(1);
        assertThat(owner().sql("""
                        select (rules -> 'levels' -> 0 ->> 'maxAmountMinor')::bigint from approval_policy
                        where id = :id
                        """).param("id", UUID.fromString("00000000-0000-0000-0006-000000000c08"))
                .query(Long.class).single()).isEqualTo(800_000L);
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    private String state(UUID accountId) {
        return owner().sql("select state from party_bank_account where id = :id").param("id", accountId)
                .query(String.class).single();
    }

    private RequestPostProcessor session(int n, Instant stepUpAt, String... permissions) {
        String[] all = Arrays.copyOf(permissions, permissions.length + 1);
        all[permissions.length] = "approvals:read";
        return jwt().jwt(token -> {
                    token.subject(sandbox.user(n).toString())
                            .audience(List.of("backoffice"))
                            .claim("tid", sandbox.tenantId().toString())
                            .claim("persona", "tester")
                            .claim("roles", List.of())
                            .claim("perms", List.of(all))
                            .claim("ents", List.of(sandbox.entityId().toString()))
                            .claim("sv", sandbox.sessionVersion(n));
                    if (stepUpAt != null) {
                        token.claim("sua", stepUpAt.getEpochSecond());
                    }
                })
                .authorities(Arrays.stream(all).<GrantedAuthority>map(SimpleGrantedAuthority::new).toList());
    }

    private RequestPostProcessor portalSession(int n) {
        UUID party = owner().sql("select id from party where tenant_id = :t and user_id = :u")
                .param("t", sandbox.tenantId()).param("u", sandbox.user(n)).query(UUID.class).optional().orElse(null);
        return jwt().jwt(token -> {
                    token.subject(sandbox.user(n).toString())
                            .audience(List.of("portal"))
                            .claim("tid", sandbox.tenantId().toString())
                            .claim("persona", "tester")
                            .claim("roles", List.of("employee"))
                            .claim("perms", List.of("portal:spend"))
                            .claim("ents", List.of(sandbox.entityId().toString()))
                            .claim("sv", sandbox.sessionVersion(n));
                    if (party != null) {
                        token.claim("pty", party.toString());
                    }
                })
                .authorities(List.of(new SimpleGrantedAuthority("portal:spend")));
    }

    private MvcResult decide(UUID requestId, RequestPostProcessor as, String ifMatch, String body) throws Exception {
        return mvc.perform(post("/api/approval-requests/{id}/decisions", requestId)
                .contentType(MediaType.APPLICATION_JSON).content(body).header("If-Match", ifMatch)
                .with(as).with(xsrf())).andReturn();
    }

    @SuppressWarnings("unused")
    private MvcResult read(String path, RequestPostProcessor as) throws Exception {
        return mvc.perform(get(path).with(as)).andReturn();
    }
}
