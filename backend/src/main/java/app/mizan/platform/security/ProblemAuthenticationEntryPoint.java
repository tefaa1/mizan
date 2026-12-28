package app.mizan.platform.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

/**
 * 401 as problem+json. Codes: {@code unauthorized} (no session, same code as the MVC advice uses) and
 * {@code session_expired} (the cookie is expired, forged, revoked, or points at a deleted sandbox).
 *
 * <p>A cookie whose token is invalid (expired, forged, signed with another key) is cleared. A valid token whose session
 * ended (its sandbox is gone, or it was revoked) is <em>not</em> cleared: that happens right after a demo reset or a
 * persona switch, and a request still in flight with the old cookie must not overwrite the fresh cookie the reset or
 * switch response has just set. The stale cookie is harmless (every protected request answers 401, and the next login
 * replaces it).
 */
final class ProblemAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final SecurityProblemWriter problems;
    private final SessionCookies cookies;

    ProblemAuthenticationEntryPoint(SecurityProblemWriter problems, SessionCookies cookies) {
        this.problems = problems;
        this.cookies = cookies;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        boolean invalidToken = exception instanceof OAuth2AuthenticationException;
        boolean invalidSession = invalidToken || exception instanceof TenantSessionFilter.SessionEndedException;
        if (invalidToken && SessionCookies.read(request).isPresent()) {
            cookies.clear(request, response);
        }
        if (invalidSession) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");
            problems.write(request, response, HttpStatus.UNAUTHORIZED, "session_expired",
                    "Your session has expired or is no longer valid. Sign in again.");
        } else {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            problems.write(request, response, HttpStatus.UNAUTHORIZED, "unauthorized", "Sign in to continue.");
        }
    }
}
