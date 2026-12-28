package app.mizan.platform.security;

import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.PrincipalKind;
import app.mizan.platform.tenancy.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Runs the rest of an authenticated request as its tenant and entity scope: binds {@link TenantContext} and
 * {@link EntityScope} (principal kind {@code staff}, the session's {@code ents}), so every transaction sets
 * {@code app.tenant_id}, {@code app.entity_ids} and {@code app.principal_kind} and row-level security applies; puts the
 * tenant and user ids into the logging MDC, and records tenant activity.
 *
 * <p>Before that, the session must still be alive: its tenant must exist (a reset or purged sandbox is gone) and it
 * must not be revoked ({@link SessionVersions}: signed out, switched persona, deactivated user). Otherwise the answer
 * is 401 {@code session_expired}, which makes the SPA re-check who is signed in.
 *
 * <p>Every authenticated response carries {@value #SESSION_HEADER}{@code : <tenantId>:<userId>}, so a browser tab
 * notices when the shared session cookie now belongs to another persona or sandbox (changed in another tab). A
 * state-changing request may state the session it was made for in the same header; when that is not the cookie's
 * session the request is refused with 409 {@code session_changed} before anything runs, so a stale tab cannot act as
 * a persona it does not show.
 *
 * <p>Sits right after the bearer-token filter; anonymous requests pass through unbound (and would see zero rows).
 */
final class TenantSessionFilter extends OncePerRequestFilter {

    /** MDC key carrying the signed-in user id in log lines (the tenant is under {@link TenantContext#MDC_KEY}). */
    static final String USER_MDC_KEY = "user";

    /** Response: the session the request ran as. Request (optional, writes only): the session the caller expects. */
    static final String SESSION_HEADER = "X-Mizan-Session";

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    private final TenantActivityTracker activity;
    private final SessionVersions versions;
    private final AuthenticationEntryPoint entryPoint;
    private final SecurityProblemWriter problems;

    TenantSessionFilter(TenantActivityTracker activity, SessionVersions versions, AuthenticationEntryPoint entryPoint,
            SecurityProblemWriter problems) {
        this.activity = activity;
        this.versions = versions;
        this.entryPoint = entryPoint;
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<SessionUser> session = SessionUser.current();
        if (session.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        SessionUser user = session.get();
        if (SessionCookieTokenResolver.sessionOptional(request)
                && (!activity.touch(user.tenantId()) || !versions.isCurrent(user))) {
            // a public endpoint: a session that is over reads it like any visitor
            SecurityContextHolder.getContextHolderStrategy().clearContext();
            chain.doFilter(request, response);
            return;
        }
        if (!activity.touch(user.tenantId())) {
            end(request, response, new SessionTenantGoneException());
            return;
        }
        if (!versions.isCurrent(user)) {
            end(request, response, new SessionRevokedException());
            return;
        }
        response.setHeader(SESSION_HEADER, user.sessionKey());
        String expected = request.getHeader(SESSION_HEADER);
        if (expected != null && !SAFE_METHODS.contains(request.getMethod()) && !expected.equals(user.sessionKey())) {
            problems.write(request, response, HttpStatus.CONFLICT, "session_changed",
                    "The session changed in another tab (persona switch, demo reset or sign-out). Nothing was "
                            + "changed; check the page and try again.");
            return;
        }
        SessionClaims claims = SessionClaims.current().orElse(SessionClaims.BACKOFFICE_SESSION);
        if (!audienceAllows(claims, request)) {
            problems.write(request, response, HttpStatus.UNAUTHORIZED, "wrong_audience", claims.portal()
                    ? "A portal session cannot call the back-office API."
                    : "The portal API needs a portal session.");
            return;
        }
        // TenantContext puts the tenant into the MDC itself; the user is added here
        try (var userInLogs = MDC.putCloseable(USER_MDC_KEY, user.userId().toString())) {
            if (claims.portal()) {
                EntityScope.callAsPortal(user.tenantId(), user.entityIds(), claims.partyId(), user.userId(), () -> {
                    chain.doFilter(request, response);
                    return null;
                });
            } else {
                EntityScope.callAs(user.tenantId(), PrincipalKind.STAFF, user.entityIds(), () -> {
                    chain.doFilter(request, response);
                    return null;
                });
            }
        } catch (IOException | ServletException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new ServletException(e);
        }
    }

    /**
     * r2a 6.1: a portal session may call /api/portal/**, /api/auth/**, the decisions endpoint and document content;
     * /api/portal/** accepts only portal sessions.
     */
    static boolean audienceAllows(SessionClaims claims, HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        boolean portalPath = path.startsWith("/api/portal/") || path.equals("/api/portal");
        if (!claims.portal()) {
            return !portalPath;
        }
        return portalPath || path.startsWith("/api/auth/") || path.equals("/api/events")
                || ("POST".equals(request.getMethod()) && path.matches("/api/approval-requests/[^/]+/decisions"))
                || ("GET".equals(request.getMethod()) && path.matches("/api/documents/[^/]+/content"));
    }

    private void end(HttpServletRequest request, HttpServletResponse response, SessionEndedException reason)
            throws IOException, ServletException {
        SecurityContextHolder.getContextHolderStrategy().clearContext();
        entryPoint.commence(request, response, reason);
    }

    /**
     * The session token is well-formed and signed, but the session is over. The entry point answers 401 without
     * clearing the cookie: right after a reset or persona switch a request still in flight with the old cookie must not
     * delete the new cookie that the reset or switch response has just set.
     */
    abstract static sealed class SessionEndedException extends AuthenticationException
            permits SessionTenantGoneException, SessionRevokedException {

        SessionEndedException(String message) {
            super(message);
        }
    }

    /** The session's tenant (a reset or purged sandbox) no longer exists. */
    static final class SessionTenantGoneException extends SessionEndedException {

        SessionTenantGoneException() {
            super("The workspace of this session no longer exists");
        }
    }

    /** The session was revoked: signed out, superseded by a persona switch, or its user was deactivated. */
    static final class SessionRevokedException extends SessionEndedException {

        SessionRevokedException() {
            super("This session has been signed out");
        }
    }
}
