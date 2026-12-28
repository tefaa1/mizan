package app.mizan.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

class SessionTokensTest {

    private static final PlatformSecurityProperties PROPERTIES =
            new PlatformSecurityProperties(null, Duration.ofHours(8), "mizan", Duration.ofMinutes(5),
                    PlatformSecurityProperties.CookieSecure.AUTO, Duration.ofSeconds(30));
    private static final SessionSigningKey KEY = SessionSigningKey.resolve("test-secret-0123456789-0123456789-abc", null);
    private static final SessionSigningKey OTHER_KEY = SessionSigningKey.resolve("another-secret-0123456789-0123456789", null);

    private final SecurityConfiguration configuration = new SecurityConfiguration();
    private final UUID entity = UUID.randomUUID();
    private final SessionUser hana = new SessionUser(UUID.randomUUID(), UUID.randomUUID(), "owner", List.of("owner"),
            List.of("approvals:final", "demo:reset", "audit:read"), List.of(entity), 0);

    /** Tokens signed with {@code signingKey} by {@code issuer}, verified like production (our key, issuer "mizan"). */
    private SessionTokens tokens(SessionSigningKey signingKey, String issuer, InstantSource clock) {
        return new SessionTokens(configuration.sessionJwtEncoder(signingKey),
                configuration.sessionJwtDecoder(KEY, PROPERTIES), issuer, PROPERTIES.sessionTtl(), clock);
    }

    private SessionTokens tokens() {
        return tokens(KEY, "mizan", InstantSource.system());
    }

    @Test
    void issuedTokenCarriesTheSessionClaimsAndExpiresAfterTheSessionTtl() {
        Jwt jwt = tokens().issue(hana);

        assertThat(jwt.getHeaders()).containsEntry("alg", MacAlgorithm.HS256).containsEntry("typ", "JWT");
        assertThat(jwt.getSubject()).isEqualTo(hana.userId().toString());
        assertThat(jwt.getClaimAsString("tid")).isEqualTo(hana.tenantId().toString());
        assertThat(jwt.getClaimAsString("persona")).isEqualTo("owner");
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("owner");
        assertThat(jwt.getClaimAsStringList("perms")).containsExactly("approvals:final", "audit:read", "demo:reset");
        assertThat(jwt.getClaimAsStringList("ents")).containsExactly(entity.toString());
        assertThat(jwt.getAudience()).containsExactly("backoffice");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("mizan");
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofHours(8));
    }

    @Test
    void readReturnsTheSessionOfAValidToken() {
        SessionTokens tokens = tokens();

        assertThat(tokens.read(tokens.issue(hana).getTokenValue())).contains(hana);
    }

    @Test
    void theSessionVersionTravelsInTheToken() {
        SessionUser afterTwoSignOuts = new SessionUser(hana.userId(), hana.tenantId(), "owner", hana.roles(),
                hana.permissions(), hana.entityIds(), 2);
        SessionTokens tokens = tokens();

        Jwt jwt = tokens.issue(afterTwoSignOuts);

        assertThat(((Number) jwt.getClaims().get("sv")).intValue()).isEqualTo(2);
        assertThat(tokens.read(jwt.getTokenValue())).contains(afterTwoSignOuts);
    }

    /** Fix SEC-1: per-entity permissions travel in the token; outside a request the default entity's apply. */
    @Test
    void perEntityPermissionsTravelInTheTokenAndTheRequestsEntityPicksThem() {
        UUID other = UUID.randomUUID();
        SessionUser split = new SessionUser(hana.userId(), hana.tenantId(), "owner", List.of("accountant", "auditor"),
                List.of("ledger:post"), List.of(entity, other), 0,
                Map.of(entity, List.of("ledger:post"), other, List.of("audit:read")), entity);
        SessionTokens tokens = tokens();

        Jwt jwt = tokens.issue(split);

        assertThat(jwt.getClaimAsString("dent")).isEqualTo(entity.toString());
        assertThat(tokens.read(jwt.getTokenValue())).contains(split);
        Map<UUID, List<String>> perEntity = split.entityPermissions();
        assertThat(SessionUser.effectivePermissions(perEntity, entity, null)).containsExactly("ledger:post");
        assertThat(SessionUser.effectivePermissions(perEntity, entity, " " + other + " "))
                .containsExactly("audit:read");
        assertThat(SessionUser.effectivePermissions(perEntity, entity, UUID.randomUUID().toString())).isEmpty();
        assertThat(SessionUser.effectivePermissions(perEntity, entity, "EG01")).isEmpty();
    }

    /** Browsers drop a cookie over 4,096 bytes: every permission on two entities must still fit. */
    @Test
    void theTokenOfAUserWithEveryPermissionOnTwoEntitiesFitsACookie() {
        UUID other = UUID.randomUUID();
        List<String> all = java.util.Arrays.stream(Permission.values()).map(Permission::wire).sorted().toList();
        SessionUser everything = new SessionUser(hana.userId(), hana.tenantId(), "owner", List.of("owner"), all,
                List.of(entity, other), 0, Map.of(entity, all, other, all), entity);
        SessionTokens tokens = tokens();

        String token = tokens.issue(everything).getTokenValue();

        assertThat(token.length()).isLessThan(3_500);
        assertThat(tokens.read(token)).contains(everything);
    }

    @Test
    void aTokenWithoutASessionVersionIsAtVersionZero() {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("mizan").subject(hana.userId().toString()).issuedAt(now).expiresAt(now.plusSeconds(60))
                .audience(List.of("backoffice"))
                .claim("tid", hana.tenantId().toString()).claim("persona", "owner")
                .claim("roles", List.of("admin")).claim("perms", List.of("admin:settings")).claim("ents", List.of())
                .build();
        String withoutVersion = configuration.sessionJwtEncoder(KEY)
                .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).type("JWT").build(), claims))
                .getTokenValue();

        assertThat(tokens().read(withoutVersion)).hasValueSatisfying(
                session -> assertThat(session.sessionVersion()).isZero());
    }

    @Test
    void rejectsATokenSignedWithAnotherKey() {
        String forged = tokens(OTHER_KEY, "mizan", InstantSource.system()).issue(hana).getTokenValue();

        assertThat(tokens().read(forged)).isEmpty();
    }

    @Test
    void rejectsATokenWhosePayloadWasEdited() {
        String[] parts = tokens().issue(hana).getTokenValue().split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replace("\"owner\"", "\"admin\"");
        String edited = parts[0] + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "." + parts[2];

        assertThat(tokens().read(edited)).isEmpty();
    }

    @Test
    void rejectsAnUnsignedToken() {
        String header = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = tokens().issue(hana).getTokenValue().split("\\.")[1];

        assertThat(tokens().read(header + "." + payload + ".")).isEmpty();
    }

    @Test
    void rejectsAnExpiredToken() {
        InstantSource nineHoursAgo = InstantSource.fixed(Instant.now().minus(Duration.ofHours(9)));
        String expired = tokens(KEY, "mizan", nineHoursAgo).issue(hana).getTokenValue();

        assertThat(tokens().read(expired)).isEmpty();
    }

    @Test
    void rejectsATokenFromAnotherIssuer() {
        String foreign = tokens(KEY, "someone-else", InstantSource.system()).issue(hana).getTokenValue();

        assertThat(tokens().read(foreign)).isEmpty();
    }

    @Test
    void rejectsATokenWithoutTheTenantClaim() {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("mizan").subject(hana.userId().toString()).issuedAt(now).expiresAt(now.plusSeconds(60))
                .audience(List.of("backoffice"))
                .claim("persona", "owner").claim("roles", List.of("admin")).claim("perms", List.of("admin:settings"))
                .claim("ents", List.of())
                .build();
        String withoutTenant = configuration.sessionJwtEncoder(KEY)
                .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).type("JWT").build(), claims))
                .getTokenValue();

        assertThat(tokens().read(withoutTenant)).isEmpty();
    }

    @Test
    void rejectsATokenWithoutTheEntityScopeOrForAnotherAudience() {
        // R2a: "portal" is a valid audience now (the filter fences it to portal paths); "reporting" is not
        Instant now = Instant.now();
        JwtClaimsSet withoutEntities = JwtClaimsSet.builder()
                .issuer("mizan").subject(hana.userId().toString()).issuedAt(now).expiresAt(now.plusSeconds(60))
                .audience(List.of("backoffice"))
                .claim("tid", hana.tenantId().toString()).claim("persona", "owner")
                .claim("roles", List.of("owner")).claim("perms", List.of("audit:read"))
                .build();
        JwtClaimsSet portal = JwtClaimsSet.builder()
                .issuer("mizan").subject(hana.userId().toString()).issuedAt(now).expiresAt(now.plusSeconds(60))
                .audience(List.of("reporting"))
                .claim("tid", hana.tenantId().toString()).claim("persona", "owner")
                .claim("roles", List.of("owner")).claim("perms", List.of("audit:read")).claim("ents", List.of())
                .build();

        for (JwtClaimsSet claims : List.of(withoutEntities, portal)) {
            String token = configuration.sessionJwtEncoder(KEY)
                    .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).type("JWT").build(), claims))
                    .getTokenValue();
            assertThat(tokens().read(token)).isEmpty();
        }
    }

    @Test
    void rejectsGarbage() {
        assertThat(tokens().read("not-a-token")).isEmpty();
        assertThat(tokens().read("")).isEmpty();
    }

    @Nested
    class SigningKey {

        @Test
        void rejectsSecretsShorterThan256Bits() {
            assertThatThrownBy(() -> SessionSigningKey.resolve("too-short", null))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("at least 32 bytes");
        }

        @Test
        void prefersTheConfiguredSecretOverTheEnvironment() {
            SessionSigningKey key = SessionSigningKey.resolve("configured-0123456789-0123456789-xy", "environment-0123456789-0123456789-x");

            assertThat(key.secretKey().getEncoded())
                    .isEqualTo("configured-0123456789-0123456789-xy".getBytes(StandardCharsets.UTF_8));
        }

        @Test
        void fallsBackToTheEnvironmentSecret() {
            SessionSigningKey key = SessionSigningKey.resolve(" ", "environment-0123456789-0123456789-x");

            assertThat(key.secretKey().getEncoded())
                    .isEqualTo("environment-0123456789-0123456789-x".getBytes(StandardCharsets.UTF_8));
        }

        @Test
        void generatesARandom256BitKeyWhenNoSecretIsConfigured() {
            byte[] first = SessionSigningKey.resolve(null, null).secretKey().getEncoded();
            byte[] second = SessionSigningKey.resolve("", "").secretKey().getEncoded();

            assertThat(first).hasSize(32);
            assertThat(first).isNotEqualTo(second);
        }

        @Test
        void neverPrintsTheKey() {
            assertThat(KEY.toString()).doesNotContain("test-secret").contains("redacted");
        }
    }
}
