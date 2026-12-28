package app.mizan.platform.security;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.io.UnsupportedEncodingException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * A browser tab of the SPA in tests: keeps the cookies the API sets, sends them back, and echoes the XSRF-TOKEN cookie
 * in the X-XSRF-TOKEN header on state-changing requests, exactly like {@code web/src/lib/api.ts}. Each browser has its
 * own client IP, so per-client rate limits of different tests never interfere.
 */
public final class DemoBrowser {

    public static final String XSRF_COOKIE = "XSRF-TOKEN";
    public static final String XSRF_HEADER = "X-XSRF-TOKEN";

    private static final AtomicInteger CLIENTS = new AtomicInteger();

    private final MockMvc mvc;
    private final String clientIp;
    private final Map<String, String> cookies = new LinkedHashMap<>();

    public DemoBrowser(MockMvc mvc) {
        this(mvc, nextClientIp());
    }

    public DemoBrowser(MockMvc mvc, String clientIp) {
        this.mvc = mvc;
        this.clientIp = clientIp;
    }

    /** A fresh address from 10.77.0.0/16 for each call. */
    public static String nextClientIp() {
        int n = CLIENTS.incrementAndGet();
        return "10.77." + (n / 250) + "." + (n % 250 + 1);
    }

    public String clientIp() {
        return clientIp;
    }

    public MvcResult get(String path) {
        return perform(MockMvcRequestBuilders.get(path));
    }

    /** POST as the SPA sends it, with the CSRF header (fetching the XSRF cookie first if the tab has none yet). */
    public MvcResult post(String path, String jsonBody) {
        if (cookie(XSRF_COOKIE).isEmpty()) {
            get("/api/meta/ping");
        }
        MockHttpServletRequestBuilder request = jsonPost(path, jsonBody);
        cookie(XSRF_COOKIE).ifPresent(token -> request.header(XSRF_HEADER, token));
        return perform(request);
    }

    /** POST with all cookies but without the X-XSRF-TOKEN header, i.e. what a cross-site form could send. */
    public MvcResult postWithoutCsrfHeader(String path, String jsonBody) {
        if (cookie(XSRF_COOKIE).isEmpty()) {
            get("/api/meta/ping");
        }
        return perform(jsonPost(path, jsonBody));
    }

    /** {@link #post} with one more request header, e.g. the session the tab expects to act as. */
    public MvcResult postWithHeader(String path, String jsonBody, String header, String value) {
        if (cookie(XSRF_COOKIE).isEmpty()) {
            get("/api/meta/ping");
        }
        MockHttpServletRequestBuilder request = jsonPost(path, jsonBody).header(header, value);
        cookie(XSRF_COOKIE).ifPresent(token -> request.header(XSRF_HEADER, token));
        return perform(request);
    }

    /** POST with an explicit X-XSRF-TOKEN header value. */
    public MvcResult postWithCsrfHeader(String path, String jsonBody, String headerValue) {
        return perform(jsonPost(path, jsonBody).header(XSRF_HEADER, headerValue));
    }

    /**
     * Any request as the SPA sends it: the tab's cookies and client address and the CSRF header (fetching the
     * XSRF cookie first if the tab has none yet). For PUTs with If-Match, multipart uploads, custom headers.
     */
    public MvcResult send(MockHttpServletRequestBuilder request) {
        if (cookie(XSRF_COOKIE).isEmpty()) {
            get("/api/meta/ping");
        }
        cookie(XSRF_COOKIE).ifPresent(token -> request.header(XSRF_HEADER, token));
        return perform(request);
    }

    /** Clicks a persona card: {@code POST /api/auth/demo-login}. */
    public MvcResult loginAs(String persona) {
        return post("/api/auth/demo-login", "{\"persona\":\"" + persona + "\"}");
    }

    /** {@link #loginAs} that must succeed; returns the response body. */
    public String signedInAs(String persona) {
        MvcResult result = loginAs(persona);
        if (result.getResponse().getStatus() != 200) {
            throw new AssertionError("Login as " + persona + " failed with " + result.getResponse().getStatus() + ": "
                    + body(result));
        }
        return body(result);
    }

    public Optional<String> cookie(String name) {
        return Optional.ofNullable(cookies.get(name));
    }

    public String session() {
        return cookie(SessionCookies.NAME).orElseThrow(() -> new AssertionError("No session cookie"));
    }

    public void setCookie(String name, String value) {
        cookies.put(name, value);
    }

    public void dropCookie(String name) {
        cookies.remove(name);
    }

    public static String body(MvcResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    public static <T> T json(MvcResult result, String path) {
        return JsonPath.read(body(result), path);
    }

    public static UUID uuid(MvcResult result, String path) {
        return UUID.fromString(json(result, path));
    }

    public static Optional<Cookie> responseCookie(MvcResult result, String name) {
        MockHttpServletResponse response = result.getResponse();
        Cookie found = null;
        for (Cookie cookie : response.getCookies()) {
            if (cookie.getName().equals(name)) {
                found = cookie;
            }
        }
        return Optional.ofNullable(found);
    }

    private static MockHttpServletRequestBuilder jsonPost(String path, String jsonBody) {
        return MockMvcRequestBuilders.post(path).contentType(MediaType.APPLICATION_JSON)
                .content(jsonBody == null ? "" : jsonBody);
    }

    private MvcResult perform(MockHttpServletRequestBuilder request) {
        request.with(servletRequest -> {
            servletRequest.setRemoteAddr(clientIp);
            return servletRequest;
        });
        if (!cookies.isEmpty()) {
            request.cookie(cookies.entrySet().stream()
                    .map(entry -> new Cookie(entry.getKey(), entry.getValue()))
                    .toArray(Cookie[]::new));
        }
        MvcResult result;
        try {
            result = mvc.perform(request).andReturn();
        } catch (Exception e) {
            throw new IllegalStateException("Request failed: " + e, e);
        }
        for (Cookie cookie : result.getResponse().getCookies()) {
            if (cookie.getMaxAge() == 0) {
                cookies.remove(cookie.getName());
            } else {
                cookies.put(cookie.getName(), cookie.getValue());
            }
        }
        return result;
    }
}
