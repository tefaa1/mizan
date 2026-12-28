package app.mizan.platform.approvals;

import static app.mizan.platform.TestSandbox.ACCOUNTANT;
import static app.mizan.platform.TestSandbox.ANALYST;
import static app.mizan.platform.TestSandbox.FINANCE_MANAGER;
import static app.mizan.platform.TestSandbox.OWNER;
import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.PlatformTestBeans;
import app.mizan.platform.PlatformTestBeans.TestApprovalSubject;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.money.Money;
import app.mizan.platform.web.DomainException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The approvals engine (SPEC 3.3, PRODUCT 8.2) on a sandbox of the seed company with a test subject type: policy
 * lookup, auto-approval under the ceiling, amount levels, segregation of duties (maker, one decision per person),
 * permissions from real grants, optimistic concurrency, rejection, the inbox endpoints and the audit trail.
 */
@PlatformServicesTest
class ApprovalsIT {

    private static final String READ = "approvals:read";

    @Autowired
    MockMvc mvc;

    @Autowired
    Approvals approvals;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JsonMapper json;

    TestSandbox sandbox;
    TransactionTemplate transactions;

    @BeforeEach
    void sandboxWithATestPolicy() {
        transactions = new TransactionTemplate(transactionManager);
        sandbox = TestSandbox.create(mvc);
        // level 1 writeoffs:approve up to 5,000.00 EGP, level 2 approvals:final above; auto-approval up to 100.00 EGP
        owner().sql("""
                        insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from,
                                                     state, rules)
                        values (:id, :tenantId, :entityId, :subjectType, 1, date '2026-01-01', 'ACTIVE',
                                cast(:rules as jsonb))
                        """)
                .param("id", Ids.newId())
                .param("tenantId", sandbox.tenantId())
                .param("entityId", sandbox.entityId())
                .param("subjectType", PlatformTestBeans.TEST_SUBJECT)
                .param("rules", """
                        {"levels": [{"level": 1, "permission": "writeoffs:approve", "maxAmountMinor": 500000},
                                    {"level": 2, "permission": "approvals:final"}],
                         "autoApproveCeilingMinor": 10000}
                        """)
                .update();
    }

    @Test
    void underTheCeilingARequestIsApprovedByTheRule() {
        UUID subject = Ids.newId();

        ApprovalRef ref = open(subject, sandbox.user(ANALYST), 9_999, Map.of());

        assertThat(ref.isAutoApproved()).isTrue();
        assertThat(TestApprovalSubject.CALLS).anyMatch(call -> call.startsWith("APPROVED:" + subject));
        Map<String, Object> event = audit("approval.auto_approved", ref.requestId());
        assertThat(event).containsEntry("actor_kind", "RULE");
    }

    /** SEC-A4: policy amounts are pounds; 90.00 USD is not under a ceiling of 100.00 EGP. */
    @Test
    void aForeignAmountIsJudgedInTheFunctionalCurrency() {
        ApprovalRef ref = asSystem(transactions, sandbox.tenantId(), status -> approvals.open(new OpenApproval(
                sandbox.entityId(), PlatformTestBeans.TEST_SUBJECT, Ids.newId(), sandbox.user(ANALYST),
                Money.of(9_000, "USD"), "Dollar subject", json.createObjectNode())));
        assertThat(owner().sql("select state from approval_request where id = :id").param("id", ref.requestId())
                .query(String.class).single()).isEqualTo("PENDING");
    }

    @Test
    void forReviewNeverAutoApproves() {
        ApprovalRef ref = asSystem(transactions, sandbox.tenantId(), status -> approvals.openForReview(
                request(Ids.newId(), sandbox.user(ANALYST), 100, Map.of())));

        assertThat(ref.state()).isEqualTo(ApprovalState.PENDING);
        assertThat(ref.requiredLevels()).isEqualTo(1);
    }

    @Test
    void largeAmountsNeedTwoLevelsDecidedByTwoPeople() throws Exception {
        UUID subject = Ids.newId();
        ApprovalRef ref = open(subject, sandbox.user(ANALYST), 600_000, Map.of());
        assertThat(ref.requiredLevels()).isEqualTo(2);

        MvcResult inbox = mvc.perform(get("/api/approval-requests").param("state", "PENDING").param("mine", "true")
                .with(sandbox.as(FINANCE_MANAGER, READ))).andReturn();
        assertThat(inbox.getResponse().getStatus()).isEqualTo(200);
        assertThat((List<String>) json(inbox, "$.items[*].id")).contains(ref.requestId().toString());

        MvcResult first = decide(ref.requestId(), FINANCE_MANAGER, "\"0\"", "APPROVE", null);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        assertThat(first.getResponse().getHeader("ETag")).isEqualTo("\"1\"");
        assertThat((String) json(first, "$.state")).isEqualTo("PENDING");
        assertThat((Integer) json(first, "$.currentLevel")).isEqualTo(1);
        assertThat((Integer) json(first, "$.nextLevel.level")).isEqualTo(2);
        assertThat((String) json(first, "$.nextLevel.permission")).isEqualTo("approvals:final");

        MvcResult twice = decide(ref.requestId(), FINANCE_MANAGER, "\"1\"", "APPROVE", null);
        assertThat(twice.getResponse().getStatus()).isEqualTo(409);
        assertThat((String) json(twice, "$.code")).isEqualTo("segregation_of_duties");

        MvcResult stale = decide(ref.requestId(), OWNER, "\"0\"", "APPROVE", null);
        assertThat(stale.getResponse().getStatus()).isEqualTo(412);
        assertThat((String) json(stale, "$.code")).isEqualTo("stale_version");

        MvcResult last = decide(ref.requestId(), OWNER, "\"1\"", "APPROVE", null);
        assertThat(last.getResponse().getStatus()).isEqualTo(200);
        assertThat((String) json(last, "$.state")).isEqualTo("APPROVED");
        assertThat((List<Integer>) json(last, "$.decisions[*].level")).containsExactly(1, 2);
        assertThat(TestApprovalSubject.CALLS).contains("APPROVED:" + subject + ":" + sandbox.user(OWNER));
        assertThat(audit("approval.level_approved", ref.requestId())).containsEntry("actor_kind", "HUMAN");
        assertThat(audit("approval.approved", ref.requestId())).containsEntry("actor_user_id", sandbox.user(OWNER));
        Map<String, Object> threshold = owner().sql("""
                        select threshold::text as threshold from approval_decision where request_id = :id and level = 2
                        """).param("id", ref.requestId()).query().singleRow();
        assertThat((String) threshold.get("threshold")).contains("\"permission\": \"approvals:final\"")
                .contains("\"amountMinor\": 600000");
    }

    @Test
    void theMakerCannotDecideTheirOwnRequest() throws Exception {
        ApprovalRef ref = open(Ids.newId(), sandbox.user(FINANCE_MANAGER), 200_000, Map.of());

        MvcResult result = decide(ref.requestId(), FINANCE_MANAGER, "\"0\"", "APPROVE", null);

        assertThat(result.getResponse().getStatus()).isEqualTo(409);
        assertThat((String) json(result, "$.type")).isEqualTo("/problems/segregation-of-duties");
        assertThat((String) json(result, "$.rule")).isEqualTo("maker_cannot_decide");
    }

    @Test
    void deciderNeedsTheLevelsPermissionFromAValidGrant() throws Exception {
        ApprovalRef ref = open(Ids.newId(), sandbox.user(ANALYST), 200_000, Map.of());

        // the session claims the permission, but the accountant holds no grant with it
        MvcResult result = decide(ref.requestId(), ACCOUNTANT, "\"0\"", "APPROVE", null,
                "writeoffs:approve");

        assertThat(result.getResponse().getStatus()).isEqualTo(403);
        assertThat((String) json(result, "$.code")).isEqualTo("missing_permission");
        assertThat((String) json(result, "$.permission")).isEqualTo("writeoffs:approve");
    }

    @Test
    void aRejectionNeedsAReasonAndEndsTheRequest() throws Exception {
        UUID subject = Ids.newId();
        ApprovalRef ref = open(subject, sandbox.user(ANALYST), 200_000, Map.of());

        MvcResult noReason = decide(ref.requestId(), FINANCE_MANAGER, "\"0\"", "REJECT", null);
        assertThat(noReason.getResponse().getStatus()).isEqualTo(400);
        assertThat((String) json(noReason, "$.code")).isEqualTo("reason_required");

        MvcResult rejected = decide(ref.requestId(), FINANCE_MANAGER, "\"0\"", "REJECT", "Evidence missing");
        assertThat(rejected.getResponse().getStatus()).isEqualTo(200);
        assertThat((String) json(rejected, "$.state")).isEqualTo("REJECTED");
        assertThat(TestApprovalSubject.CALLS)
                .contains("REJECTED:" + subject + ":" + sandbox.user(FINANCE_MANAGER) + ":Evidence missing");

        MvcResult again = decide(ref.requestId(), OWNER, "\"1\"", "APPROVE", null);
        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat((String) json(again, "$.code")).isEqualTo("approval_not_pending");
    }

    @Test
    void aDecisionNeedsIfMatch() throws Exception {
        ApprovalRef ref = open(Ids.newId(), sandbox.user(ANALYST), 200_000, Map.of());

        MvcResult result = decide(ref.requestId(), FINANCE_MANAGER, null, "APPROVE", null);

        assertThat(result.getResponse().getStatus()).isEqualTo(428);
        assertThat((String) json(result, "$.code")).isEqualTo("if_match_required");
    }

    @Test
    void theSubjectsHandlerCanVetoADecision() throws Exception {
        ApprovalRef ref = open(Ids.newId(), sandbox.user(ANALYST), 200_000, Map.of("refuse", true));

        MvcResult result = decide(ref.requestId(), FINANCE_MANAGER, "\"0\"", "APPROVE", null);

        assertThat(result.getResponse().getStatus()).isEqualTo(409);
        assertThat((String) json(result, "$.code")).isEqualTo("test_refused");
        assertThat(owner().sql("select count(*) from approval_decision where request_id = :id")
                .param("id", ref.requestId()).query(Long.class).single()).isZero();
    }

    @Test
    void aSubjectHasAtMostOnePendingRequestAndCancelledOnesFreeIt() {
        UUID subject = Ids.newId();
        ApprovalRef ref = open(subject, sandbox.user(ANALYST), 200_000, Map.of());

        assertThatThrownBy(() -> open(subject, sandbox.user(ANALYST), 200_000, Map.of()))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo("approval_pending"));

        asSystem(transactions, sandbox.tenantId(), status -> {
            assertThat(approvals.findPending(PlatformTestBeans.TEST_SUBJECT, subject)).isPresent();
            approvals.cancel(ref.requestId(), "Subject withdrawn");
            return null;
        });
        assertThat(open(subject, sandbox.user(ANALYST), 200_000, Map.of()).state())
                .isEqualTo(ApprovalState.PENDING);
    }

    @Test
    void withoutAnActivePolicyNothingOpens() {
        owner().sql("update approval_policy set state = 'SUPERSEDED', effective_to = date '2026-06-30' "
                        + "where tenant_id = :t and subject_type = :s")
                .param("t", sandbox.tenantId()).param("s", PlatformTestBeans.TEST_SUBJECT).update();

        assertThatThrownBy(() -> open(Ids.newId(), sandbox.user(ANALYST), 200_000, Map.of()))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo("no_active_policy"));
    }

    @Test
    void theInboxNeedsApprovalsRead() throws Exception {
        MvcResult result = mvc.perform(get("/api/approval-requests").with(sandbox.as(ANALYST))).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(403);
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    private ApprovalRef open(UUID subject, UUID maker, long amountMinor, Map<String, Object> payload) {
        return asSystem(transactions, sandbox.tenantId(), status -> approvals.open(
                request(subject, maker, amountMinor, payload)));
    }

    private OpenApproval request(UUID subject, UUID maker, long amountMinor, Map<String, Object> payload) {
        return new OpenApproval(sandbox.entityId(), PlatformTestBeans.TEST_SUBJECT, subject, maker,
                Money.of(amountMinor, "EGP"), "Test subject " + subject, json.valueToTree(payload));
    }

    private MvcResult decide(UUID requestId, int user, String ifMatch, String decision, String reason,
            String... extraPermissions) throws Exception {
        String[] permissions = new String[extraPermissions.length + 1];
        permissions[0] = READ;
        System.arraycopy(extraPermissions, 0, permissions, 1, extraPermissions.length);
        String body = reason == null ? "{\"decision\":\"" + decision + "\"}"
                : "{\"decision\":\"" + decision + "\",\"reason\":\"" + reason + "\"}";
        MockHttpServletRequestBuilder request = post("/api/approval-requests/{id}/decisions", requestId)
                .contentType(MediaType.APPLICATION_JSON).content(body)
                .with(sandbox.as(user, permissions)).with(xsrf());
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        return mvc.perform(request).andReturn();
    }

    private Map<String, Object> audit(String action, UUID requestId) {
        return owner().sql("""
                        select actor_kind, actor_user_id, summary from audit_event
                        where tenant_id = :t and action = :a and subject_id = :id
                        """)
                .param("t", sandbox.tenantId()).param("a", action).param("id", requestId.toString())
                .query().singleRow();
    }
}
