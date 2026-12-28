package app.mizan.platform.users;

import static app.mizan.platform.TestSandbox.ACCOUNTANT;
import static app.mizan.platform.TestSandbox.ADMIN;
import static app.mizan.platform.TestSandbox.ANALYST;
import static app.mizan.platform.TestSandbox.OWNER;
import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.ids.Ids;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Users and role grants (PRODUCT 8.1, screen 24): roles with approval or money permissions wait for the owner's
 * approval, other roles apply at once; nobody grants or revokes their own roles or approves a grant made out to
 * themselves; every change of a user's roles ends that user's sessions.
 */
@PlatformServicesTest
class GrantsIT {

    private static final String ADMIN_USERS = "admin:users";

    @Autowired
    MockMvc mvc;

    TestSandbox sandbox;

    @BeforeEach
    void sandbox() {
        sandbox = TestSandbox.create(mvc);
    }

    @Test
    void anApprovalRoleWaitsForTheOwnersApproval() throws Exception {
        int versionBefore = sandbox.sessionVersion(ACCOUNTANT);

        MvcResult granted = grant(sandbox.user(ACCOUNTANT), "finance_manager");

        assertThat(granted.getResponse().getStatus()).isEqualTo(201);
        assertThat((String) json(granted, "$.state")).isEqualTo("PENDING");
        assertThat((List<String>) json(granted, "$.permissions")).contains("writeoffs:approve");
        assertThat(sandbox.sessionVersion(ACCOUNTANT)).isEqualTo(versionBefore);
        UUID requestId = UUID.fromString(json(granted, "$.approvalRequestId"));

        MvcResult byTheMaker = decide(requestId, ADMIN);
        assertThat(byTheMaker.getResponse().getStatus()).isEqualTo(409);
        assertThat((String) json(byTheMaker, "$.rule")).isEqualTo("maker_cannot_decide");

        MvcResult approved = decide(requestId, OWNER);
        assertThat(approved.getResponse().getStatus()).isEqualTo(200);
        assertThat((String) json(approved, "$.state")).isEqualTo("APPROVED");
        assertThat(grantState(UUID.fromString(json(granted, "$.id")))).isEqualTo("ACTIVE");
        assertThat(sandbox.sessionVersion(ACCOUNTANT)).isEqualTo(versionBefore + 1);
        assertThat(actions()).contains("grant.requested", "grant.activated");

        MvcResult oldSession = mvc.perform(get("/api/users")
                .with(sandbox.as(ACCOUNTANT, versionBefore, ADMIN_USERS))).andReturn();
        assertThat(oldSession.getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void theOwnerCannotApproveAGrantMadeOutToThemselves() throws Exception {
        MvcResult granted = grant(sandbox.user(OWNER), "treasurer");
        assertThat((String) json(granted, "$.state")).isEqualTo("PENDING");

        MvcResult decided = decide(UUID.fromString(json(granted, "$.approvalRequestId")), OWNER);

        assertThat(decided.getResponse().getStatus()).isEqualTo(409);
        assertThat((String) json(decided, "$.code")).isEqualTo("segregation_of_duties");
        assertThat((String) json(decided, "$.rule")).isEqualTo("no_self_grant");
    }

    @Test
    void aPlainRoleAppliesAtOnceAndEndsTheGranteesSessions() throws Exception {
        int versionBefore = sandbox.sessionVersion(ANALYST);

        MvcResult granted = grant(sandbox.user(ANALYST), "auditor");

        assertThat(granted.getResponse().getStatus()).isEqualTo(201);
        assertThat((String) json(granted, "$.state")).isEqualTo("ACTIVE");
        assertThat((String) json(granted, "$.approvalRequestId")).isNull();
        assertThat(sandbox.sessionVersion(ANALYST)).isEqualTo(versionBefore + 1);
        assertThat(actions()).contains("grant.created");
    }

    @Test
    void revokingEndsTheGrantAndTheSessions() throws Exception {
        UUID grantId = UUID.fromString(json(grant(sandbox.user(ANALYST), "auditor"), "$.id"));
        int versionBefore = sandbox.sessionVersion(ANALYST);

        MvcResult revoked = revoke(grantId, ADMIN);

        assertThat(revoked.getResponse().getStatus()).isEqualTo(200);
        assertThat((String) json(revoked, "$.state")).isEqualTo("REVOKED");
        assertThat(sandbox.sessionVersion(ANALYST)).isEqualTo(versionBefore + 1);
        MvcResult again = revoke(grantId, ADMIN);
        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat((String) json(again, "$.code")).isEqualTo("grant_not_active");
    }

    @Test
    void revokingAPendingGrantCancelsItsApproval() throws Exception {
        MvcResult granted = grant(sandbox.user(ACCOUNTANT), "analyst");
        UUID requestId = UUID.fromString(json(granted, "$.approvalRequestId"));

        revoke(UUID.fromString(json(granted, "$.id")), ADMIN);

        assertThat(owner().sql("select state from approval_request where id = :id").param("id", requestId)
                .query(String.class).single()).isEqualTo("CANCELLED");
    }

    @Test
    void nobodyGrantsOrRevokesTheirOwnRoles() throws Exception {
        MvcResult selfGrant = grant(sandbox.user(ADMIN), "auditor");
        assertThat(selfGrant.getResponse().getStatus()).isEqualTo(409);
        assertThat((String) json(selfGrant, "$.type")).isEqualTo("/problems/segregation-of-duties");
        assertThat((String) json(selfGrant, "$.rule")).isEqualTo("no_self_grant");

        UUID adminsGrant = Ids.remap(UUID.fromString("00000000-0000-0000-0003-000000000007"), sandbox.tenantId());
        MvcResult selfRevoke = revoke(adminsGrant, ADMIN);
        assertThat(selfRevoke.getResponse().getStatus()).isEqualTo(409);
        assertThat((String) json(selfRevoke, "$.rule")).isEqualTo("no_self_revoke");
    }

    @Test
    void unknownRolesUsersAndEntitiesAreRefused() throws Exception {
        MvcResult role = grant(sandbox.user(ACCOUNTANT), "superuser");
        assertThat(role.getResponse().getStatus()).isEqualTo(400);
        assertThat((String) json(role, "$.code")).isEqualTo("unknown_role");
        assertThat((List<String>) json(role, "$.knownRoles")).contains("owner", "finance_manager");

        assertThat(grant(UUID.randomUUID(), "auditor").getResponse().getStatus()).isEqualTo(404);

        MvcResult entity = mvc.perform(post("/api/role-grants").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"" + sandbox.user(ACCOUNTANT) + "\",\"role\":\"auditor\",\"entityIds\":[\""
                        + UUID.randomUUID() + "\"]}")
                .with(sandbox.as(ADMIN, ADMIN_USERS)).with(xsrf())).andReturn();
        assertThat(entity.getResponse().getStatus()).isEqualTo(400);
        assertThat((String) json(entity, "$.code")).isEqualTo("unknown_entity");
    }

    @Test
    void grantingNeedsAdminUsers() throws Exception {
        MvcResult result = mvc.perform(post("/api/role-grants").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"" + sandbox.user(ACCOUNTANT) + "\",\"role\":\"auditor\"}")
                .with(sandbox.as(OWNER, "grants:approve")).with(xsrf())).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void theUserListShowsBackOfficeUsersWithTheirGrants() throws Exception {
        MvcResult admin = mvc.perform(get("/api/users").with(sandbox.as(ADMIN, ADMIN_USERS))).andReturn();
        MvcResult ownerView = mvc.perform(get("/api/users").with(sandbox.as(OWNER, "grants:approve"))).andReturn();
        MvcResult analyst = mvc.perform(get("/api/users").with(sandbox.as(ANALYST))).andReturn();

        assertThat(admin.getResponse().getStatus()).isEqualTo(200);
        assertThat((List<String>) json(admin, "$.items[*].persona")).contains("owner", "accountant", "admin")
                .doesNotContain("system");
        assertThat((List<String>) json(admin, "$.items[?(@.persona == 'accountant')].grants[*].role"))
                .contains("accountant", "treasurer"); // R2a seed: treasury cover by delegation
        assertThat(ownerView.getResponse().getStatus()).isEqualTo(200);
        assertThat(analyst.getResponse().getStatus()).isEqualTo(403);
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    private MvcResult grant(UUID userId, String role) throws Exception {
        return mvc.perform(post("/api/role-grants").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"" + userId + "\",\"role\":\"" + role + "\"}")
                .with(sandbox.as(ADMIN, ADMIN_USERS)).with(xsrf())).andReturn();
    }

    private MvcResult revoke(UUID grantId, int user) throws Exception {
        return mvc.perform(post("/api/role-grants/{id}/revoke", grantId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"No longer needed\"}")
                .with(sandbox.as(user, ADMIN_USERS)).with(xsrf())).andReturn();
    }

    private MvcResult decide(UUID requestId, int user) throws Exception {
        return mvc.perform(post("/api/approval-requests/{id}/decisions", requestId)
                .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVE\"}")
                .header("If-Match", "\"0\"")
                .with(sandbox.asSteppedUp(user, "approvals:read")).with(xsrf())).andReturn();
    }

    private String grantState(UUID grantId) {
        return owner().sql("select state from role_grant where id = :id").param("id", grantId)
                .query(String.class).single();
    }

    private List<String> actions() {
        return owner().sql("select action from audit_event where tenant_id = :t order by at")
                .param("t", sandbox.tenantId()).query(String.class).list();
    }
}
