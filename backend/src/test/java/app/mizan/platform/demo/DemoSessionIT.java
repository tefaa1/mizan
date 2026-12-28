package app.mizan.platform.demo;

import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.security.DemoBrowser.responseCookie;
import static app.mizan.platform.security.DemoBrowser.uuid;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.security.DemoBrowser;
import app.mizan.platform.security.Permission;
import app.mizan.platform.security.PlatformWebTest;
import app.mizan.platform.security.Role;
import app.mizan.platform.security.SessionCookies;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** One-click persona logins on sandbox tenants: login, persona switch, reset, logout and the per-client limit. */
@PlatformWebTest
class DemoSessionIT {

    static final UUID SEED = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID SEED_ENTITY = UUID.fromString("00000000-0000-0000-0004-000000000001");

    @Autowired
    MockMvc mvc;

    @Autowired
    SandboxRateLimiter rateLimiter;

    private final JdbcClient superuser = TestcontainersConfiguration.ownerJdbc();

    private DemoBrowser browser() {
        return new DemoBrowser(mvc);
    }

    @Test
    void personasAreTheElevenSeedPersonasBackOfficeFirst() {
        MvcResult result = browser().get("/api/auth/personas");

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        List<String> keys = json(result, "$[*].key");
        assertThat(keys).containsExactly("owner", "finance_manager", "accountant", "analyst", "treasurer", "auditor", "admin",
                "employee", "supplier", "employee2", "supplier2");
        assertThat((List<String>) json(result, "$[*].app"))
                .containsExactly("backoffice", "backoffice", "backoffice", "backoffice", "backoffice", "backoffice",
                        "backoffice", "portal", "portal", "portal", "portal");
        assertThat((List<Boolean>) json(result, "$[*].available"))
                .containsOnly(true);
        assertThat((String) json(result, "$[0].displayName")).isEqualTo("Laila Farouk");
        assertThat((String) json(result, "$[0].title")).isEqualTo("Founder and CFO");
        assertThat((List<String>) json(result, "$[*].description")).allSatisfy(d -> assertThat(d).isNotBlank());
    }

    @Nested
    class Login {

        @Test
        void createsASandboxAndSetsAnHttpOnlySessionCookie() {
            MvcResult result = browser().loginAs("owner");

            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            Cookie session = responseCookie(result, SessionCookies.NAME).orElseThrow();
            assertThat(session.isHttpOnly()).isTrue();
            assertThat(session.getAttribute("SameSite")).isEqualTo("Lax");
            assertThat(session.getPath()).isEqualTo("/");
            assertThat(session.getMaxAge()).isEqualTo(8 * 60 * 60);
            assertThat(session.getSecure()).isFalse(); // plain HTTP in this test; HTTPS requests get Secure
            assertThat(DemoBrowser.body(result)).doesNotContain(session.getValue());

            UUID sandbox = uuid(result, "$.tenant.id");
            assertThat((String) json(result, "$.tenant.kind")).isEqualTo("SANDBOX");
            assertThat((String) json(result, "$.tenant.name")).isEqualTo("Sandbox of Sahra Botanicals (fictional)");
            Map<String, Object> tenant = superuser.sql("""
                            select kind, seed_tenant_id, as_of_date::text as as_of_date, primary_entity_id
                            from tenant where id = :id
                            """)
                    .param("id", sandbox).query().singleRow();
            assertThat(tenant).containsEntry("kind", "SANDBOX").containsEntry("seed_tenant_id", SEED)
                    .containsEntry("as_of_date", "2026-12-02")
                    .containsEntry("primary_entity_id", Ids.remap(SEED_ENTITY, sandbox));
            assertThat(countRows("app_user", sandbox)).as("eleven personas and the system user").isEqualTo(12);
        }

        @Test
        void returnsTheSignedInUserWithPermissionsAndPersonas() {
            MvcResult result = browser().loginAs("owner");

            assertThat((String) json(result, "$.user.persona")).isEqualTo("owner");
            assertThat((String) json(result, "$.user.displayName")).isEqualTo("Laila Farouk");
            assertThat((String) json(result, "$.user.app")).isEqualTo("backoffice");
            assertThat((String) json(result, "$.user.locale")).isEqualTo("en");
            assertThat((List<String>) json(result, "$.roles")).containsExactly("owner");
            assertThat((List<String>) json(result, "$.permissions")).containsExactly("ai:read", "approvals:final", "approvals:read",
                    "audit:read", "bankaccounts:approve", "banking:read", "close:read", "commerce:read", "demo:reset",
                    "disputes:read", "grants:approve", "intake:read", "ledger:read", "payables:read",
                    "profitability:read", "reports:read", "rules:read", "settlement:read", "tax:read", "treasury:read");
            assertThat((List<String>) json(result, "$.personas[*].key")).hasSize(11);
            UUID sandbox = uuid(result, "$.tenant.id");
            assertThat((String) json(result, "$.tenant.asOfDate")).isEqualTo("2026-12-02");
            assertThat(uuid(result, "$.tenant.primaryEntityId")).isEqualTo(Ids.remap(SEED_ENTITY, sandbox));
            assertThat((List<String>) json(result, "$.entities[*].code")).contains("EG01");
            assertThat((String) json(result, "$.entities[0].nameEn")).isEqualTo("Sahra Botanicals Egypt (fictional)");
            assertThat((String) json(result, "$.entities[0].mode")).isEqualTo("FINANCE_OPS");
            assertThat((String) json(result, "$.entities[0].functionalCurrency")).isEqualTo("EGP");
        }

        @Test
        void meWorksWithTheCookie() {
            DemoBrowser browser = browser();
            MvcResult login = browser.loginAs("accountant");

            MvcResult me = browser.get("/api/auth/me");

            assertThat(me.getResponse().getStatus()).isEqualTo(200);
            assertThat(uuid(me, "$.user.id")).isEqualTo(uuid(login, "$.user.id"));
            assertThat(uuid(me, "$.tenant.id")).isEqualTo(uuid(login, "$.tenant.id"));
            assertThat((String) json(me, "$.user.title")).isEqualTo("Accountant");
            // R2a seed: the accountant also covers treasury by delegation (grant 0003-...201, 29 Nov - 10 Dec)
            assertThat((List<String>) json(me, "$.permissions")).containsAll(wires(Role.ACCOUNTANT)).contains("payments:release");
            assertThat((List<String>) json(me, "$.permissions")).contains("golive:prepare").doesNotContain("golive:approve");
            assertThat((String) json(me, "$.tenant.createdAt")).isNotBlank();
        }

        @Test
        void everyVisitorWithoutASessionGetsTheirOwnSandbox() {
            UUID first = uuid(browser().loginAs("owner"), "$.tenant.id");
            UUID second = uuid(browser().loginAs("owner"), "$.tenant.id");

            assertThat(first).isNotEqualTo(second).isNotEqualTo(SEED);
        }

        @Test
        void isAuditedInTheNewSandboxAsTheUserWhoSignedIn() {
            MvcResult result = browser().loginAs("finance_manager");
            UUID sandbox = uuid(result, "$.tenant.id");

            Map<String, Object> event = auditEvent(sandbox, "auth.login");
            assertThat(event).containsEntry("actor_kind", "HUMAN")
                    .containsEntry("actor_user_id", uuid(result, "$.user.id"))
                    .containsEntry("subject_type", "app_user");
            assertThat((String) event.get("summary")).contains("Tarek Mansour");
        }

        @Test
        void rejectsUnknownAndBlankPersonas() {
            DemoBrowser browser = browser();

            MvcResult unknown = browser.loginAs("ceo");
            assertThat(unknown.getResponse().getStatus()).isEqualTo(400);
            assertThat((String) json(unknown, "$.code")).isEqualTo("unknown_persona");

            MvcResult blank = browser.post("/api/auth/demo-login", "{\"persona\":\" \"}");
            assertThat(blank.getResponse().getStatus()).isEqualTo(400);
            assertThat((String) json(blank, "$.errors[0].field")).isEqualTo("persona");
            assertThat(browser.cookie(SessionCookies.NAME)).isEmpty();
        }
    }

    @Nested
    class PersonaSwitch {

        @Test
        void keepsTheSandboxAndChangesTheUser() {
            DemoBrowser browser = browser();
            MvcResult owner = browser.loginAs("owner");
            UUID sandbox = uuid(owner, "$.tenant.id");

            MvcResult warehouse = browser.loginAs("treasurer");

            assertThat(warehouse.getResponse().getStatus()).isEqualTo(200);
            assertThat(uuid(warehouse, "$.tenant.id")).isEqualTo(sandbox);
            assertThat(uuid(warehouse, "$.user.id")).isNotEqualTo(uuid(owner, "$.user.id"));
            assertThat((String) json(warehouse, "$.user.persona")).isEqualTo("treasurer");
            assertThat((List<String>) json(warehouse, "$.permissions")).containsExactlyElementsOf(wires(Role.TREASURER));
            assertThat((String) json(browser.get("/api/auth/me"), "$.user.persona")).isEqualTo("treasurer");

            Map<String, Object> event = auditEvent(sandbox, "auth.persona_switch");
            assertThat((String) event.get("summary")).isEqualTo("Switched persona from Laila Farouk to Rania Gaber");
        }

        @Test
        void portalPersonasSignInToThePortal() {
            DemoBrowser browser = browser();

            MvcResult supplier = browser.loginAs("supplier");

            assertThat(supplier.getResponse().getStatus()).isEqualTo(200);
            assertThat((String) json(browser.get("/api/auth/me"), "$.user.app")).isEqualTo("portal");
        }

        @Test
        void onlyGrantsValidOnTheBusinessDateCount() {
            DemoBrowser browser = browser();
            UUID sandbox = uuid(browser.loginAs("owner"), "$.tenant.id");
            UUID auditor = Ids.remap(UUID.fromString("00000000-0000-0000-0002-000000000006"), sandbox);
            superuser.sql("update role_grant set valid_to = date '2026-12-01' where tenant_id = :t and user_id = :u")
                    .param("t", sandbox).param("u", auditor).update();

            MvcResult expired = browser.loginAs("auditor");

            assertThat(expired.getResponse().getStatus()).isEqualTo(200);
            assertThat((List<String>) json(expired, "$.roles")).isEmpty();
            assertThat((List<String>) json(expired, "$.permissions")).isEmpty();
            assertThat((List<String>) json(expired, "$.entities")).isEmpty();
            assertThat(browser.get("/api/audit-events").getResponse().getStatus()).isEqualTo(403);
        }

        @Test
        void theAdminAdministersAndMovesTheClockButApprovesNothing() {
            DemoBrowser browser = browser();
            browser.loginAs("owner");

            MvcResult admin = browser.loginAs("admin");

            List<String> permissions = json(admin, "$.permissions");
            assertThat(permissions).containsExactlyElementsOf(wires(Role.ADMIN)).contains("demo:clock", "admin:users");
            assertThat(permissions).allSatisfy(wire ->
                    assertThat(Permission.fromWire(wire)).hasValueSatisfying(p -> assertThat(p.isApproval()).isFalse()));
        }

        @Test
        void startsANewSandboxWhenTheOldOneIsGone() {
            DemoBrowser browser = browser();
            UUID first = uuid(browser.loginAs("owner"), "$.tenant.id");
            superuser.sql("select platform_delete_tenant(:id)").param("id", first).query().listOfRows();

            MvcResult again = browser.loginAs("owner");

            assertThat(again.getResponse().getStatus()).isEqualTo(200);
            assertThat(uuid(again, "$.tenant.id")).isNotEqualTo(first);
        }
    }

    @Nested
    class Reset {

        @Test
        void replacesTheSandboxWithAFreshCloneForTheSamePersona() {
            DemoBrowser browser = browser();
            browser.loginAs("owner");
            MvcResult switched = browser.loginAs("analyst");
            UUID oldSandbox = uuid(switched, "$.tenant.id");
            String oldSession = browser.session();

            MvcResult reset = browser.post("/api/demo/reset", null);

            assertThat(reset.getResponse().getStatus()).isEqualTo(200);
            UUID newSandbox = uuid(reset, "$.tenant.id");
            assertThat(newSandbox).isNotEqualTo(oldSandbox);
            assertThat((String) json(reset, "$.user.persona")).isEqualTo("analyst");
            // fix SEC-4: retired at once (its sessions end), deleted later by the pool worker, never on the request
            assertThat(tenantExists(oldSandbox)).isTrue();
            assertThat(poolState(oldSandbox)).isEqualTo("RETIRED");
            assertThat(tenantExists(newSandbox)).isTrue();
            assertThat(browser.session()).isNotEqualTo(oldSession);
            assertThat(uuid(browser.get("/api/auth/me"), "$.tenant.id")).isEqualTo(newSandbox);

            Map<String, Object> event = auditEvent(newSandbox, "demo.reset");
            assertThat(event).containsEntry("subject_id", newSandbox.toString());
        }

        @Test
        void endsSessionsOfTheDeletedSandbox() {
            DemoBrowser browser = browser();
            browser.loginAs("owner");
            String oldSession = browser.session();
            browser.post("/api/demo/reset", null);

            DemoBrowser otherTab = browser();
            otherTab.setCookie(SessionCookies.NAME, oldSession);
            MvcResult result = otherTab.get("/api/auth/me");

            assertThat(result.getResponse().getStatus()).isEqualTo(401);
            assertThat((String) json(result, "$.code")).isEqualTo("session_expired");
            // Not cleared: a request still in flight with the old cookie when the reset answers must not wipe the
            // fresh cookie the reset has just set in the same browser.
            assertThat(responseCookie(result, SessionCookies.NAME)).isEmpty();
        }
    }

    @Nested
    class Logout {

        @Test
        void clearsTheCookieAndIsAudited() {
            DemoBrowser browser = browser();
            UUID sandbox = uuid(browser.loginAs("treasurer"), "$.tenant.id");

            MvcResult logout = browser.post("/api/auth/logout", null);

            assertThat(logout.getResponse().getStatus()).isEqualTo(204);
            assertThat(responseCookie(logout, SessionCookies.NAME))
                    .hasValueSatisfying(cookie -> assertThat(cookie.getMaxAge()).isZero());
            assertThat(browser.get("/api/auth/me").getResponse().getStatus()).isEqualTo(401);
            assertThat((String) auditEvent(sandbox, "auth.logout").get("summary"))
                    .isEqualTo("Rania Gaber signed out");
        }
    }

    @Nested
    class RateLimit {

        @Test
        void newSandboxesAreLimitedPerClient() {
            DemoBrowser limited = browser();
            exhaust(limited.clientIp());

            MvcResult result = limited.loginAs("owner");

            assertThat(result.getResponse().getStatus()).isEqualTo(429);
            assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat((String) json(result, "$.code")).isEqualTo("rate_limited");
            assertThat(((Number) json(result, "$.retryAfterSeconds")).longValue()).isPositive();
            assertThat(responseCookie(result, SessionCookies.NAME)).isEmpty();

            assertThat(browser().loginAs("owner").getResponse().getStatus()).isEqualTo(200);
        }

        @Test
        void personaSwitchesAreFree() {
            DemoBrowser browser = browser();
            browser.loginAs("owner");
            exhaust(browser.clientIp());

            assertThat(browser.loginAs("accountant").getResponse().getStatus()).isEqualTo(200);
        }

        @Test
        void resetsCountAsNewSandboxes() {
            DemoBrowser browser = browser();
            UUID sandbox = uuid(browser.loginAs("owner"), "$.tenant.id");
            exhaust(browser.clientIp());

            MvcResult result = browser.post("/api/demo/reset", null);

            assertThat(result.getResponse().getStatus()).isEqualTo(429);
            assertThat(tenantExists(sandbox)).isTrue();
        }

        /** Fix SEC-8: claiming a fifth live sandbox retires the same client's oldest; other clients keep theirs. */
        @Test
        void oneClientHoldsAtMostFourLiveSandboxes() {
            String ip = DemoBrowser.nextClientIp();
            DemoBrowser other = browser();
            UUID othersSandbox = uuid(other.loginAs("owner"), "$.tenant.id");
            List<DemoBrowser> tabs = new java.util.ArrayList<>();
            List<UUID> sandboxes = new java.util.ArrayList<>();
            for (int i = 0; i < 5; i++) {
                DemoBrowser tab = new DemoBrowser(mvc, ip);
                sandboxes.add(uuid(tab.loginAs("owner"), "$.tenant.id"));
                tabs.add(tab);
            }

            assertThat(poolState(sandboxes.getFirst())).isEqualTo("RETIRED");
            assertThat((String) json(tabs.getFirst().get("/api/auth/me"), "$.code")).isEqualTo("session_expired");
            for (int i = 1; i < 5; i++) {
                assertThat(poolState(sandboxes.get(i))).isEqualTo("CLAIMED");
                assertThat(tabs.get(i).get("/api/auth/me").getResponse().getStatus()).isEqualTo(200);
            }
            assertThat(poolState(othersSandbox)).isEqualTo("CLAIMED");
        }

        private void exhaust(String clientIp) {
            while (rateLimiter.tryAcquire(clientIp).allowed()) {
                // use up the bucket
            }
        }
    }

    private static List<String> wires(Role role) {
        return role.permissions().stream().map(Permission::wire).sorted().toList();
    }

    private String poolState(UUID tenantId) {
        return superuser.sql("select pool_state from tenant where id = :id").param("id", tenantId)
                .query(String.class).single();
    }

    private boolean tenantExists(UUID tenantId) {
        return superuser.sql("select count(*) from tenant where id = :id").param("id", tenantId)
                .query(Long.class).single() == 1;
    }

    private long countRows(String table, UUID tenantId) {
        return superuser.sql("select count(*) from " + table + " where tenant_id = :tenantId")
                .param("tenantId", tenantId).query(Long.class).single();
    }

    private Map<String, Object> auditEvent(UUID tenantId, String action) {
        return superuser.sql("""
                        select actor_kind, actor_user_id, actor_role, subject_type, subject_id, summary
                        from audit_event where tenant_id = :tenantId and action = :action
                        """)
                .param("tenantId", tenantId).param("action", action)
                .query().singleRow();
    }
}
