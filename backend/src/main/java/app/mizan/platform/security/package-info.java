/**
 * Security: {@link app.mizan.platform.security.Permission} and {@link app.mizan.platform.security.Role} (SPEC 3.4), the
 * signed-in user ({@link app.mizan.platform.security.CurrentUser}, {@link app.mizan.platform.security.SessionUser}) and
 * the session token plumbing (HS256 JWT in an HttpOnly cookie, CSRF double submit, session versions).
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-security}.
 */
@NamedInterface("platform-security")
package app.mizan.platform.security;

import org.springframework.modulith.NamedInterface;
