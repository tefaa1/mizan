package app.mizan.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;

class SessionCookieTokenResolverTest {

    private final SessionCookieTokenResolver resolver =
            new SessionCookieTokenResolver(SecurityConfiguration.publicEndpoints(), "token-value"::equals);

    @Test
    void readsTheTokenFromTheSessionCookie() {
        assertThat(resolver.resolve(request("GET", "/api/auth/me", "token-value"))).isEqualTo("token-value");
        assertThat(resolver.resolve(request("POST", "/api/demo/reset", "token-value"))).isEqualTo("token-value");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/auth/personas", "/api/auth/demo-login", "/api/meta/ping", "/api/openapi",
            "/api/docs", "/api/webhooks/wa-sim/abc", "/actuator/health", "/actuator/health/readiness"})
    void ignoresTheCookieOnPublicEndpoints(String path) {
        assertThat(resolver.resolve(request("GET", path, "stale-token"))).isNull();
    }

    @Test
    void usesAValidCookieOnTheEndpointWithAnOptionalSession() {
        assertThat(resolver.resolve(request("GET", "/api/meta/ai", "token-value"))).isEqualTo("token-value");
        assertThat(resolver.resolve(request("GET", "/api/meta/ai", "stale-token"))).isNull();
        assertThat(resolver.resolve(request("GET", "/api/meta/ai", null))).isNull();
    }

    @Test
    void findsNothingWithoutTheCookie() {
        assertThat(resolver.resolve(request("GET", "/api/auth/me", null))).isNull();
    }

    @Test
    void ignoresAuthorizationHeaders() {
        MockHttpServletRequest request = request("GET", "/api/auth/me", null);
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer header-token");

        assertThat(resolver.resolve(request)).isNull();
    }

    private static MockHttpServletRequest request(String method, String path, String sessionToken) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        if (sessionToken != null) {
            request.setCookies(new Cookie(SessionCookies.NAME, sessionToken));
        }
        return request;
    }
}
