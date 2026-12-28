package app.mizan.platform.demo;

import app.mizan.platform.auth.Totp;
import app.mizan.platform.demo.DemoDirectory.DemoUser;
import app.mizan.platform.demo.DemoDirectory.TenantRecord;
import app.mizan.platform.security.AuthProperties;
import app.mizan.platform.security.Role;
import app.mizan.platform.security.SessionClaims;
import app.mizan.platform.security.SessionTokens;
import app.mizan.platform.security.SessionUser;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.NamedInterface;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * Builds the session of a user in every auth mode (demo persona login, prod login, step-up re-issue): roles, per-entity
 * permissions and scope from the grants valid on the tenant's business date, plus the R2a claims (r2a 6.1): audience
 * {@code portal} with the user's party ({@code pty}) for portal users, and {@code sua} after a step-up. Runs inside a
 * transaction bound to the tenant.
 */
@NamedInterface("platform-demo")
@Component
public class SessionIssuer {

    /** A signed session and the body for the SPA. */
    @NamedInterface("platform-demo")
    public record Issued(Jwt token, MeResponse me) {
    }

    private final DemoDirectory directory;
    private final SessionTokens tokens;
    private final JdbcClient jdbc;
    private final boolean demoMode;

    SessionIssuer(DemoDirectory directory, SessionTokens tokens, JdbcClient jdbc, AuthProperties auth) {
        this.directory = directory;
        this.tokens = tokens;
        this.jdbc = jdbc;
        this.demoMode = auth.personaLoginEnabled();
    }

    /** The session of {@code userId}, with {@code stepUpAt} as its {@code sua} (null: none). */
    public Issued issue(UUID tenantId, UUID userId, Instant stepUpAt) {
        DemoUser user = directory.user(tenantId, userId).orElseThrow(UserSessions::sessionGone);
        return issue(tenantId, user, List.of(), stepUpAt);
    }

    Issued issue(UUID tenantId, DemoUser user, List<PersonaView> personas, Instant stepUpAt) {
        TenantRecord tenant = directory.tenant(tenantId).orElseThrow(UserSessions::sessionGone);
        List<DemoDirectory.Grant> grants = directory.validGrants(tenantId, user.id(), tenant.asOfDate());
        List<MeResponse.EntityInfo> entities = directory.entities(tenantId);
        List<Role> roles = grants.stream()
                .map(grant -> Role.fromKey(grant.role()))
                .flatMap(Optional::stream)
                .distinct()
                .toList();
        List<UUID> scope = entityScope(grants, entities);
        Map<UUID, List<String>> perEntity = entityPermissions(grants, scope);
        UUID defaultEntity = tenant.primaryEntityId() != null && scope.contains(tenant.primaryEntityId())
                ? tenant.primaryEntityId() : scope.isEmpty() ? null : scope.getFirst();
        SessionUser session = new SessionUser(user.id(), tenantId, user.persona(),
                roles.stream().map(Role::key).toList(),
                defaultEntity == null ? List.of() : perEntity.getOrDefault(defaultEntity, List.of()),
                scope, user.sessionVersion(), perEntity, defaultEntity);
        SessionClaims claims = SessionClaims.PORTAL.equals(user.app())
                ? new SessionClaims(SessionClaims.PORTAL, partyOf(tenantId, user.id()), stepUpAt)
                : new SessionClaims(SessionClaims.BACKOFFICE, null, stepUpAt);
        MeResponse me = UserSessions.meResponse(session, user, personas, tenant, entities);
        return new Issued(tokens.issue(session, claims), withAuthenticator(me, user.persona(), demoMode));
    }

    /** r2a 6.3: {@code demoAuthenticator} in demo mode only. */
    static MeResponse withAuthenticator(MeResponse me, String persona, boolean demoMode) {
        if (!demoMode) {
            return me;
        }
        Instant now = Instant.now();
        long step = Totp.step(now);
        int remaining = (int) (Totp.STEP_SECONDS - Math.floorMod(now.getEpochSecond(), Totp.STEP_SECONDS));
        return me.withDemoAuthenticator(new MeResponse.DemoAuthenticator(persona,
                Totp.code(Totp.demoSecret(persona), step), remaining));
    }

    private UUID partyOf(UUID tenantId, UUID userId) {
        return jdbc.sql("select id from party where tenant_id = :tenantId and user_id = :userId order by code limit 1")
                .param("tenantId", tenantId)
                .param("userId", userId)
                .query(UUID.class)
                .optional()
                .orElse(null);
    }

    static Map<UUID, List<String>> entityPermissions(List<DemoDirectory.Grant> grants, List<UUID> scope) {
        Map<UUID, List<String>> perEntity = new LinkedHashMap<>();
        for (UUID entity : scope) {
            List<Role> covering = grants.stream()
                    .filter(grant -> grant.entityIds() == null || grant.entityIds().contains(entity))
                    .map(grant -> Role.fromKey(grant.role()))
                    .flatMap(Optional::stream)
                    .distinct()
                    .toList();
            perEntity.put(entity, List.copyOf(Role.permissionsOf(covering)));
        }
        return perEntity;
    }

    static List<UUID> entityScope(List<DemoDirectory.Grant> grants, List<MeResponse.EntityInfo> entities) {
        if (grants.stream().anyMatch(grant -> grant.entityIds() == null)) {
            return entities.stream().map(MeResponse.EntityInfo::id).toList();
        }
        Set<UUID> granted = new HashSet<>();
        grants.forEach(grant -> granted.addAll(grant.entityIds()));
        return entities.stream().map(MeResponse.EntityInfo::id).filter(granted::contains).toList();
    }
}
