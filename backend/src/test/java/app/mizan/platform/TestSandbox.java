package app.mizan.platform;

import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.security.DemoBrowser;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * A fresh demo sandbox (a clone of the seed company, claimed through a real demo login) and its seed personas, for the
 * platform service tests. Personas act through session tokens built here, so several of them can work in the same
 * sandbox at once; their permissions in the service layer still come from their real grants.
 *
 * @param tenantId the sandbox
 * @param entityId its entity EG01
 * @param browser  the browser that signed in (as the owner)
 */
public record TestSandbox(UUID tenantId, UUID entityId, DemoBrowser browser) {

    public static final UUID SEED_ENTITY = UUID.fromString("00000000-0000-0000-0004-000000000001");

    public static final int OWNER = 1;
    public static final int FINANCE_MANAGER = 2;
    public static final int ACCOUNTANT = 3;
    public static final int ANALYST = 4;
    public static final int TREASURER = 5;
    public static final int AUDITOR = 6;
    public static final int ADMIN = 7;

    /** Signs in as the owner of a new sandbox. */
    public static TestSandbox create(MockMvc mvc) {
        DemoBrowser browser = new DemoBrowser(mvc);
        UUID tenantId = DemoBrowser.uuid(browser.loginAs("owner"), "$.tenant.id");
        return new TestSandbox(tenantId, Ids.remap(SEED_ENTITY, tenantId), browser);
    }

    /** The sandbox's copy of seed user {@code n} ({@code 00000000-0000-0000-0002-0000000000nn}). */
    public UUID user(int n) {
        return Ids.remap(UUID.fromString(String.format("00000000-0000-0000-0002-%012d", n)), tenantId);
    }

    /**
     * A current session of seed user {@code n} with the entity and the given permissions (the claims
     * {@code @PreAuthorize} sees): its session version ({@code sv}) is the user's version right now.
     */
    public RequestPostProcessor as(int n, String... permissions) {
        return as(n, sessionVersion(n), permissions);
    }

    /** A current session of seed user {@code n} that stepped up just now (claim {@code sua}, r2a 6.1). */
    public RequestPostProcessor asSteppedUp(int n, String... permissions) {
        return jwt()
                .jwt(token -> token
                        .subject(user(n).toString())
                        .audience(List.of("backoffice"))
                        .claim("tid", tenantId.toString())
                        .claim("persona", "tester")
                        .claim("roles", List.of())
                        .claim("perms", List.of(permissions))
                        .claim("ents", List.of(entityId.toString()))
                        .claim("sv", sessionVersion(n))
                        .claim("sua", java.time.Instant.now().getEpochSecond()))
                .authorities(Arrays.stream(permissions).<GrantedAuthority>map(SimpleGrantedAuthority::new).toList());
    }

    /** A session of seed user {@code n} issued at session version {@code version}. */
    public RequestPostProcessor as(int n, int version, String... permissions) {
        return jwt()
                .jwt(token -> token
                        .subject(user(n).toString())
                        .audience(List.of("backoffice"))
                        .claim("tid", tenantId.toString())
                        .claim("persona", "tester")
                        .claim("roles", List.of())
                        .claim("perms", List.of(permissions))
                        .claim("ents", List.of(entityId.toString()))
                        .claim("sv", version))
                .authorities(Arrays.stream(permissions).<GrantedAuthority>map(SimpleGrantedAuthority::new).toList());
    }

    /** {@code app_user.session_version} of seed user {@code n}. */
    public int sessionVersion(int n) {
        return owner().sql("select session_version from app_user where id = :id").param("id", user(n))
                .query(Integer.class).single();
    }
}
