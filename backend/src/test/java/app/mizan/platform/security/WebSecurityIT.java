package app.mizan.platform.security;

import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.security.DemoBrowser.responseCookie;
import static app.mizan.platform.security.DemoBrowser.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import app.mizan.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** The security filter chain end to end: CSRF, session cookie handling, permissions and problem+json errors. */
@PlatformWebTest
class WebSecurityIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    SessionTokens tokens;

    private DemoBrowser browser() {
        return new DemoBrowser(mvc);
    }

    @Nested
    class Csrf {

        @Test
        void anyRequestHandsOutAnXsrfCookieThatScriptsCanRead() {
            MvcResult result = browser().get("/api/meta/ping");

            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            Cookie xsrf = responseCookie(result, DemoBrowser.XSRF_COOKIE).orElseThrow();
            assertThat(xsrf.getValue()).isNotBlank();
            assertThat(xsrf.isHttpOnly()).isFalse();
            assertThat(xsrf.getPath()).isEqualTo("/");
            assertThat(xsrf.getAttribute("SameSite")).isEqualTo("Lax");
        }

        @Test
        void postWithoutTheXsrfHeaderIsRejected() {
            MvcResult result = browser().postWithoutCsrfHeader("/api/auth/demo-login", "{\"persona\":\"owner\"}");

            assertProblem(result, 403, "csrf_invalid");
            assertThat(responseCookie(result, SessionCookies.NAME)).isEmpty();
        }

        @Test
        void postWithAWrongXsrfHeaderIsRejected() {
            DemoBrowser browser = browser();
            browser.get("/api/meta/ping");

            MvcResult result = browser.postWithCsrfHeader("/api/auth/demo-login", "{\"persona\":\"owner\"}", "forged");

            assertProblem(result, 403, "csrf_invalid");
        }

        @Test
        void postWithTheXsrfHeaderSucceeds() {
            MvcResult result = browser().loginAs("owner");

            assertThat(result.getResponse().getStatus()).isEqualTo(200);
        }

        @Test
        void theSessionCookieDoesNotExemptARequestFromCsrf() {
            DemoBrowser browser = browser();
            browser.signedInAs("owner");

            assertProblem(browser.postWithoutCsrfHeader("/api/auth/logout", null), 403, "csrf_invalid");
            assertProblem(browser.postWithoutCsrfHeader("/api/demo/reset", null), 403, "csrf_invalid");
            assertThat(browser.get("/api/auth/me").getResponse().getStatus()).isEqualTo(200);

            assertThat(browser.post("/api/auth/logout", null).getResponse().getStatus()).isEqualTo(204);
        }

        @Test
        void authenticatedReadsKeepTheXsrfToken() {
            DemoBrowser browser = browser();
            browser.signedInAs("owner");
            String token = browser.cookie(DemoBrowser.XSRF_COOKIE).orElseThrow();

            for (String path : new String[] {"/api/auth/me", "/api/meta/ai"}) {
                assertThat(responseCookie(browser.get(path), DemoBrowser.XSRF_COOKIE)).as(path).isEmpty();
            }
            assertThat(browser.cookie(DemoBrowser.XSRF_COOKIE)).hasValue(token);
        }

        @Test
        void webhooksAreTheOnlyCsrfExemptEndpoints() {
            DemoBrowser browser = browser();

            // no handler is mapped yet: reaching the 404 proves both CSRF and authentication let it through
            assertThat(browser.postWithoutCsrfHeader("/api/webhooks/wa-sim/x", "{}").getResponse().getStatus())
                    .isEqualTo(404);
        }
    }

    @Nested
    class Sessions {

        @Test
        void protectedEndpointsAnswer401ProblemWithoutASession() {
            MvcResult result = browser().get("/api/auth/me");

            assertProblem(result, 401, "unauthorized");
            assertThat(result.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE)).startsWith("Bearer");
        }

        @Test
        void anInvalidSessionCookieIsRejectedAndCleared() {
            DemoBrowser browser = browser();
            browser.setCookie(SessionCookies.NAME, "garbage");

            MvcResult result = browser.get("/api/auth/me");

            assertProblem(result, 401, "session_expired");
            assertThat(responseCookie(result, SessionCookies.NAME)).hasValueSatisfying(
                    cookie -> assertThat(cookie.getMaxAge()).isZero());
            assertThat(browser.cookie(SessionCookies.NAME)).isEmpty();
        }

        @Test
        void aTamperedSessionCookieIsRejected() {
            DemoBrowser browser = browser();
            browser.signedInAs("treasurer");
            String[] parts = browser.session().split("\\.");
            char[] signature = parts[2].toCharArray();
            signature[10] = signature[10] == 'A' ? 'B' : 'A';
            browser.setCookie(SessionCookies.NAME, parts[0] + "." + parts[1] + "." + new String(signature));

            assertProblem(browser.get("/api/auth/me"), 401, "session_expired");
        }

        @Test
        void aStaleCookieNeverBreaksPublicEndpoints() {
            DemoBrowser browser = browser();
            browser.setCookie(SessionCookies.NAME, "garbage");

            assertThat(browser.get("/api/auth/personas").getResponse().getStatus()).isEqualTo(200);
            assertThat(browser.get("/api/meta/ping").getResponse().getStatus()).isEqualTo(200);
            assertThat(browser.loginAs("owner").getResponse().getStatus()).isEqualTo(200);
        }

        @Test
        void pathsOutsideTheApiAreClosed() {
            assertProblem(browser().get("/anything"), 401, "unauthorized");
        }
    }

    @Nested
    class Permissions {

        @Test
        void auditTrailNeedsAuditRead() {
            DemoBrowser owner = browser();
            owner.signedInAs("owner");
            DemoBrowser warehouse = browser();
            warehouse.signedInAs("treasurer");

            assertThat(owner.get("/api/audit").getResponse().getStatus()).isEqualTo(200);
            assertProblem(warehouse.get("/api/audit"), 403, "forbidden");
        }

        /**
         * Fix SEC-1: a session's permissions are those of the grants covering the request's entity, so a role granted
         * on one entity opens nothing on another (they used to be flattened over every entity of the scope).
         */
        @Test
        void permissionsApplyOnlyInTheEntitiesTheirGrantsCover() {
            DemoBrowser browser = browser();
            MvcResult login = browser.loginAs("owner");
            UUID sandbox = uuid(login, "$.tenant.id");
            UUID primary = uuid(login, "$.tenant.primaryEntityId");
            UUID other = UUID.randomUUID();
            SessionUser auditorOnOther = new SessionUser(uuid(login, "$.user.id"), sandbox, "owner",
                    List.of("auditor"), List.of(), List.of(primary, other), 0,
                    Map.of(primary, List.of(), other, List.of("audit:read")), primary);
            browser.setCookie(SessionCookies.NAME, tokens.issue(auditorOnOther).getTokenValue());

            assertProblem(browser.get("/api/audit"), 403, "forbidden");
            assertProblem(browser.send(get("/api/audit").header("X-Mizan-Entity", primary.toString())), 403,
                    "forbidden");
            assertProblem(browser.send(get("/api/audit").header("X-Mizan-Entity", "EG01")), 403, "forbidden");
            assertThat(browser.send(get("/api/audit").header("X-Mizan-Entity", other.toString()))
                    .getResponse().getStatus()).isEqualTo(200);
            // the default entity's permissions are what "who am I?" reports without a header
            assertThat(DemoBrowser.<List<String>>json(browser.get("/api/auth/me"), "$.permissions")).isEmpty();
        }

        @Test
        void resetNeedsDemoReset() {
            DemoBrowser browser = browser();
            MvcResult login = browser.loginAs("analyst");
            UUID sandbox = uuid(login, "$.tenant.id");
            SessionUser withoutReset = new SessionUser(uuid(login, "$.user.id"), sandbox, "analyst", List.of());
            browser.setCookie(SessionCookies.NAME, tokens.issue(withoutReset).getTokenValue());

            assertProblem(browser.post("/api/demo/reset", null), 403, "forbidden");
            assertThat(tenantExists(sandbox)).isTrue();
        }

        @Test
        void noTenantRoleReachesTheActuatorBeyondHealth() {
            DemoBrowser anonymous = browser();
            DemoBrowser owner = browser();
            // every sandbox has an admin holding admin:settings: a per-tenant permission that opens nothing process-wide
            owner.signedInAs("admin");

            assertThat(anonymous.get("/actuator/health").getResponse().getStatus()).isEqualTo(200);
            assertThat(anonymous.get("/actuator/health/readiness").getResponse().getStatus()).isEqualTo(200);
            for (String endpoint : List.of("/actuator", "/actuator/info", "/actuator/prometheus", "/actuator/metrics",
                    "/actuator/env", "/actuator/loggers")) {
                assertProblem(anonymous.get(endpoint), 401, "unauthorized");
                assertProblem(owner.get(endpoint), 403, "forbidden");
            }
        }
    }

    /** Sessions end for real: sign-out and persona switches revoke every copy of the cookie. */
    @Nested
    class Revocation {

        @Test
        void signingOutRevokesEveryCopyOfTheSession() {
            DemoBrowser browser = browser();
            browser.signedInAs("treasurer");
            DemoBrowser copy = browser();
            copy.setCookie(SessionCookies.NAME, browser.session());
            assertThat(copy.get("/api/auth/me").getResponse().getStatus()).isEqualTo(200);

            assertThat(browser.post("/api/auth/logout", null).getResponse().getStatus()).isEqualTo(204);

            assertProblem(copy.get("/api/auth/me"), 401, "session_expired");
        }

        @Test
        void aPersonaSwitchRevokesThePreviousPersonasSession() {
            DemoBrowser browser = browser();
            browser.signedInAs("owner");
            String ownerSession = browser.session();

            browser.signedInAs("accountant");

            DemoBrowser copy = browser();
            copy.setCookie(SessionCookies.NAME, ownerSession);
            assertProblem(copy.get("/api/audit"), 401, "session_expired");
            assertThat((String) json(browser.get("/api/auth/me"), "$.user.persona")).isEqualTo("accountant");
        }

        @Test
        void aRevokedSessionIsNoTicketBackIntoItsSandbox() {
            DemoBrowser browser = browser();
            UUID sandbox = uuid(browser.loginAs("owner"), "$.tenant.id");
            String ownerSession = browser.session();
            browser.signedInAs("treasurer");

            DemoBrowser copy = browser();
            copy.setCookie(SessionCookies.NAME, ownerSession);
            MvcResult login = copy.loginAs("owner");

            assertThat(login.getResponse().getStatus()).isEqualTo(200);
            assertThat(uuid(login, "$.tenant.id")).as("a new sandbox, not a switch").isNotEqualTo(sandbox);
        }

        @Test
        void aDeactivatedUsersSessionEnds() {
            DemoBrowser browser = browser();
            UUID user = uuid(browser.loginAs("finance_manager"), "$.user.id");

            TestcontainersConfiguration.ownerJdbc().sql("update app_user set active = false where id = :id")
                    .param("id", user).update();

            assertProblem(browser.get("/api/auth/me"), 401, "session_expired");
        }

        @Test
        void responsesNameTheSessionAndWritesMeantForAnotherSessionAreRefused() {
            DemoBrowser browser = browser();
            MvcResult login = browser.loginAs("owner");
            String sessionKey = uuid(login, "$.tenant.id") + ":" + uuid(login, "$.user.id");

            MvcResult me = browser.get("/api/auth/me");
            assertThat(me.getResponse().getHeader(TenantSessionFilter.SESSION_HEADER)).isEqualTo(sessionKey);

            // the tab still believes it is someone else (another tab switched persona meanwhile)
            MvcResult stale = browser.postWithHeader("/api/auth/logout", null, TenantSessionFilter.SESSION_HEADER,
                    UUID.randomUUID() + ":" + UUID.randomUUID());
            assertProblem(stale, 409, "session_changed");
            assertThat(browser.get("/api/auth/me").getResponse().getStatus()).as("nothing happened").isEqualTo(200);

            MvcResult current = browser.postWithHeader("/api/auth/logout", null, TenantSessionFilter.SESSION_HEADER,
                    sessionKey);
            assertThat(current.getResponse().getStatus()).isEqualTo(204);
        }
    }

    private static boolean tenantExists(UUID tenantId) {
        return TestcontainersConfiguration.ownerJdbc().sql("select count(*) from tenant where id = :id")
                .param("id", tenantId).query(Long.class).single() == 1;
    }

    static void assertProblem(MvcResult result, int status, String code) {
        assertThat(result.getResponse().getStatus()).as("status of %s", DemoBrowser.body(result)).isEqualTo(status);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat((String) json(result, "$.code")).isEqualTo(code);
        assertThat((Integer) json(result, "$.status")).isEqualTo(status);
    }
}
