package app.mizan.platform.security;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * The R2a session claims beyond {@link SessionUser} (r2a 6.1): the app audience ({@code backoffice} or {@code portal}),
 * the portal party ({@code pty}) and the time of the last step-up ({@code sua}).
 */
public record SessionClaims(String audience, UUID partyId, Instant stepUpAt) {

    public static final String BACKOFFICE = SessionTokens.BACKOFFICE_AUDIENCE;
    public static final String PORTAL = SessionTokens.PORTAL_AUDIENCE;

    static final SessionClaims BACKOFFICE_SESSION = new SessionClaims(BACKOFFICE, null, null);

    public SessionClaims {
        audience = audience == null ? BACKOFFICE : audience;
    }

    public boolean portal() {
        return PORTAL.equals(audience);
    }

    public SessionClaims withStepUp(Instant at) {
        return new SessionClaims(audience, partyId, at);
    }

    /** The claims of the current request's session; empty when anonymous. */
    public static Optional<SessionClaims> current() {
        Authentication authentication = SecurityContextHolder.getContextHolderStrategy().getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken token) {
            return Optional.of(of(token.getToken()));
        }
        return Optional.empty();
    }

    static SessionClaims of(Jwt jwt) {
        List<String> aud = jwt.getAudience();
        String audience = aud != null && aud.contains(PORTAL) ? PORTAL : BACKOFFICE;
        String party = jwt.getClaimAsString(SessionTokens.PARTY_CLAIM);
        Object sua = jwt.getClaims().get(SessionTokens.STEP_UP_CLAIM);
        Instant stepUp = sua instanceof Number n ? Instant.ofEpochSecond(n.longValue())
                : sua instanceof Instant i ? i : null;
        return new SessionClaims(audience, party == null ? null : UUID.fromString(party), stepUp);
    }
}
