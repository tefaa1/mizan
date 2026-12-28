package app.mizan.platform.webhooks;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/** Fix SEC-3: a webhook body larger than the limit is refused before it is read whole. */
class WebhookBodyLimitFilterTest {

    private static final int LIMIT = 1024;

    private final WebhookBodyLimitFilter filter = new WebhookBodyLimitFilter(LIMIT, JsonMapper.builder().build());

    /** A request whose body is endless and counts what was read of it; {@code declared} is its Content-Length. */
    private static MockHttpServletRequest endless(long declared, AtomicLong read) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/webhooks/x") {
            @Override
            public long getContentLengthLong() {
                return declared;
            }

            @Override
            public ServletInputStream getInputStream() {
                return new DelegatingServletInputStream(new java.io.InputStream() {
                    @Override
                    public int read() {
                        read.incrementAndGet();
                        return 'a';
                    }
                });
            }
        };
        return request;
    }

    @Test
    void aDeclaredOversizedBodyIsRefusedWithoutReadingIt() throws Exception {
        AtomicLong read = new AtomicLong();
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(endless(30L * 1024 * 1024, read), response, chain);
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getContentAsString()).contains("\"code\":\"payload_too_large\"");
        assertThat(read.get()).isZero();
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void anUndeclaredBodyIsReadOnlyUpToTheLimit() throws Exception {
        AtomicLong read = new AtomicLong();
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(endless(-1, read), response, chain);
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(read.get()).isEqualTo(LIMIT + 1);
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void aBodyWithinTheLimitReachesTheEndpointIntact() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/webhooks/x");
        request.setContent("{\"a\": 1}".getBytes());
        AtomicReference<String> seen = new AtomicReference<>();
        MockFilterChain chain = new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res)
                    throws IOException {
                seen.set(new String(((HttpServletRequest) req).getInputStream().readAllBytes()));
            }
        };
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(seen.get()).isEqualTo("{\"a\": 1}");
    }
}
