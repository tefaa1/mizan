package app.mizan.platform.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.function.Predicate;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Finds the session token in the {@link SessionCookies#NAME session cookie} (never in an Authorization header).
 *
 * <p>Public endpoints are skipped on purpose: an expired or forged cookie must not turn the persona list or the login
 * itself into a 401. The login endpoint reads the cookie on its own to decide whether a sandbox can be reused.
 *
 * <p>{@link #OPTIONAL_SESSION} is public too, but answers a back-office session with more: its cookie is used when
 * {@code usable} accepts the token and ignored otherwise.
 */
final class SessionCookieTokenResolver implements BearerTokenResolver {

    /** The public endpoint with a signed-in body (r3 3.2). */
    static final String OPTIONAL_SESSION = "/api/meta/ai";

    private final RequestMatcher publicEndpoints;
    private final Predicate<String> usable;

    SessionCookieTokenResolver(RequestMatcher publicEndpoints, Predicate<String> usable) {
        this.publicEndpoints = publicEndpoints;
        this.usable = usable;
    }

    static boolean sessionOptional(HttpServletRequest request) {
        return request.getRequestURI().equals(request.getContextPath() + OPTIONAL_SESSION);
    }

    @Override
    public String resolve(HttpServletRequest request) {
        if (sessionOptional(request)) {
            return SessionCookies.read(request).filter(usable).orElse(null);
        }
        if (publicEndpoints.matches(request)) {
            return null;
        }
        return SessionCookies.read(request).orElse(null);
    }
}
