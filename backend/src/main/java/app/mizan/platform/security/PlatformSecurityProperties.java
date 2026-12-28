package app.mizan.platform.security;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Session settings ({@code app.security.*}). Every value has a default, so the demo runs with no configuration.
 *
 * @param jwtSecret            HMAC-SHA256 secret that signs session tokens, at least 32 bytes. When empty, the
 *                             {@code MIZAN_JWT_SECRET} environment variable is used; when that is empty too, a random
 *                             secret is generated at startup (logged as a warning: sessions then do not survive a
 *                             restart).
 * @param sessionTtl           lifetime of the session token and of its cookie
 * @param issuer               {@code iss} claim written into every token and required on every request
 * @param activityInterval     how often an active tenant's {@code last_active_at} is refreshed (the sandbox purge reads
 *                             it)
 * @param cookieSecure         when the session and CSRF cookies are {@code Secure} ({@link CookieSecure})
 * @param sessionCheckInterval how long a successful revocation check of a user's sessions is reused
 *                             ({@link SessionVersions}); revocations made by this instance apply at once regardless
 */
@ConfigurationProperties("app.security")
public record PlatformSecurityProperties(
        String jwtSecret,
        @DefaultValue("8h") Duration sessionTtl,
        @DefaultValue("mizan") String issuer,
        @DefaultValue("5m") Duration activityInterval,
        @DefaultValue("auto") CookieSecure cookieSecure,
        @DefaultValue("30s") Duration sessionCheckInterval) {

    /**
     * The {@code Secure} attribute of the cookies the API sets. With {@code auto} it follows
     * {@link HttpServletRequest#isSecure()}, i.e. the scheme the servlet container saw, which behind proxies depends on
     * every hop forwarding {@code X-Forwarded-Proto} correctly. A deployment that is served over HTTPS should say
     * {@code always} ({@code MIZAN_COOKIE_SECURE=always}) instead of relying on that.
     */
    public enum CookieSecure {
        AUTO,
        ALWAYS,
        NEVER;

        boolean secure(HttpServletRequest request) {
            return switch (this) {
                case AUTO -> request.isSecure();
                case ALWAYS -> true;
                case NEVER -> false;
            };
        }
    }
}
