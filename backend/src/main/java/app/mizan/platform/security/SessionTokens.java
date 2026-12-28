package app.mizan.platform.security;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * Issues and reads session tokens: HS256 JWTs with {@code sub} = user id, {@code tid} = tenant id, {@code persona},
 * {@code roles}, {@code perms}, {@code ents} (entity ids), {@code eperms} (per entity id, the permissions of the grants
 * covering it), {@code dent} (the default entity), {@code aud} = {@code backoffice} and {@code sv} = the user's
 * session version ({@link SessionVersions}). The token travels only in the HttpOnly {@link SessionCookies session
 * cookie}. A valid signature is necessary but not sufficient: the request filter also checks that the tenant still
 * exists and that the session has not been revoked.
 */
public class SessionTokens {

    static final String TENANT_CLAIM = "tid";
    static final String PERSONA_CLAIM = "persona";
    static final String ROLES_CLAIM = "roles";
    static final String PERMISSIONS_CLAIM = "perms";
    static final String ENTITIES_CLAIM = "ents";
    static final String SESSION_VERSION_CLAIM = "sv";
    static final String ENTITY_PERMISSIONS_CLAIM = "eperms";
    static final String DEFAULT_ENTITY_CLAIM = "dent";

    /** Value of an {@code eperms} entry whose permissions are exactly those of the {@code perms} claim. */
    static final String SAME_PERMISSIONS = "=";

    /** {@code aud} of back-office sessions; portal sessions (R2a) get their own audience. */
    static final String BACKOFFICE_AUDIENCE = "backoffice";

    /** {@code aud} of portal sessions (r2a 6.1). */
    static final String PORTAL_AUDIENCE = "portal";

    /** Portal sessions: the session's party id (r2a 6.1). */
    static final String PARTY_CLAIM = "pty";

    /** Epoch seconds of the last step-up (r2a 6.1); absent until one. */
    static final String STEP_UP_CLAIM = "sua";

    private final JwtEncoder encoder;
    private final JwtDecoder decoder;
    private final String issuer;
    private final Duration ttl;
    private final InstantSource clock;

    SessionTokens(JwtEncoder encoder, JwtDecoder decoder, String issuer, Duration ttl, InstantSource clock) {
        this.encoder = Objects.requireNonNull(encoder);
        this.decoder = Objects.requireNonNull(decoder);
        this.issuer = Objects.requireNonNull(issuer);
        this.ttl = Objects.requireNonNull(ttl);
        this.clock = Objects.requireNonNull(clock);
    }

    /** Signs a token for this user, valid for the configured session TTL. */
    public Jwt issue(SessionUser user) {
        return issue(user, SessionClaims.BACKOFFICE_SESSION);
    }

    /** Signs a token with the audience, party and step-up time of {@code extra} (r2a 6.1). */
    public Jwt issue(SessionUser user, SessionClaims extra) {
        Instant now = clock.instant();
        SessionClaims claimsExtra = extra == null ? SessionClaims.BACKOFFICE_SESSION : extra;
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(user.userId().toString())
                .audience(List.of(claimsExtra.audience()))
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .claim(TENANT_CLAIM, user.tenantId().toString())
                .claim(PERSONA_CLAIM, user.persona())
                .claim(ROLES_CLAIM, user.roles())
                .claim(PERMISSIONS_CLAIM, user.permissions())
                .claim(ENTITIES_CLAIM, user.entityIds().stream().map(Object::toString).toList())
                .claim(SESSION_VERSION_CLAIM, user.sessionVersion())
                .claims(map -> {
                    if (!user.entityPermissions().isEmpty()) {
                        // A browser drops a cookie over 4,096 bytes, so an entity whose permissions are those of
                        // the perms claim says only that.
                        Map<String, Object> perEntity = new LinkedHashMap<>();
                        user.entityPermissions().forEach((entity, perms) -> perEntity.put(entity.toString(),
                                perms.equals(user.permissions()) ? SAME_PERMISSIONS : perms));
                        map.put(ENTITY_PERMISSIONS_CLAIM, perEntity);
                    }
                    if (user.defaultEntityId() != null) {
                        map.put(DEFAULT_ENTITY_CLAIM, user.defaultEntityId().toString());
                    }
                    if (claimsExtra.partyId() != null) {
                        map.put(PARTY_CLAIM, claimsExtra.partyId().toString());
                    }
                    if (claimsExtra.stepUpAt() != null) {
                        map.put(STEP_UP_CLAIM, claimsExtra.stepUpAt().getEpochSecond());
                    }
                })
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).type("JWT").build();
        return encoder.encode(JwtEncoderParameters.from(header, claims));
    }

    /**
     * Verifies a token (signature, issuer, audience, expiry, required claims) outside the filter chain, e.g. to find out
     * whether a login request already carries a usable session. Invalid or expired tokens give an empty result, never
     * an error. Revocation is not checked here: see {@link SessionVersions#isCurrent}.
     */
    public Optional<SessionUser> read(String token) {
        try {
            return Optional.of(SessionUser.of(decoder.decode(token)));
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    Duration ttl() {
        return ttl;
    }
}
