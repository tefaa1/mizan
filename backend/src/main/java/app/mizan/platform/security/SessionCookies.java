package app.mizan.platform.security;

import app.mizan.platform.security.PlatformSecurityProperties.CookieSecure;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.util.StringUtils;
import org.springframework.web.util.WebUtils;

/**
 * The session cookie: {@value #NAME}, HttpOnly (scripts never see the token), SameSite=Lax, Path=/, as long-lived as
 * the token, and Secure as configured by {@code app.security.cookie-secure} ({@link CookieSecure}: by default when the
 * request arrived over HTTPS as the servlet container sees it).
 */
public class SessionCookies {

    public static final String NAME = "MIZAN_SESSION";

    private final Duration maxAge;
    private final CookieSecure secure;

    SessionCookies(Duration maxAge, CookieSecure secure) {
        this.maxAge = maxAge;
        this.secure = secure;
    }

    /** The raw session token sent by the browser, if any. */
    public static Optional<String> read(HttpServletRequest request) {
        Cookie cookie = WebUtils.getCookie(request, NAME);
        return Optional.ofNullable(cookie).map(Cookie::getValue).filter(StringUtils::hasText);
    }

    public void write(HttpServletRequest request, HttpServletResponse response, Jwt token) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(request, token.getTokenValue(), maxAge).toString());
    }

    /** Tells the browser to drop the session cookie. */
    public void clear(HttpServletRequest request, HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(request, "", Duration.ZERO).toString());
    }

    private ResponseCookie cookie(HttpServletRequest request, String value, Duration maxAge) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(secure.secure(request))
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build();
    }
}
