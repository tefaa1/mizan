package app.mizan.platform.security;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Who is calling: the user, tenant, persona, roles, permissions and entity scope carried by the session token of the
 * current request.
 *
 * <p>Read the permissions from here (or {@link CurrentUser}) rather than from {@code Authentication#getAuthorities()}:
 * Spring Security also adds framework authorities there (for example {@code FACTOR_BEARER}).
 *
 * @param userId         {@code app_user.id} ({@code sub} claim)
 * @param tenantId       the tenant the session is bound to ({@code tid} claim)
 * @param persona        {@code app_user.persona_key} ({@code persona} claim)
 * @param roles          sorted, distinct role keys of the user's valid grants ({@code roles} claim)
 * @param permissions    sorted, distinct permission strings in effect for this request: the permissions of the request's
 *                       entity ({@code X-Mizan-Entity}, else the default entity) from {@code entityPermissions}; the
 *                       {@code perms} claim for tokens without per-entity permissions
 * @param entityIds      the legal entities the session may see ({@code ents} claim): the union of the grants' entities,
 *                       or every entity of the tenant when a grant covers all entities
 * @param sessionVersion {@code app_user.session_version} when the token was issued ({@code sv} claim, 0 when absent);
 *                       the token is revoked once the user's version moves on ({@link SessionVersions})
 * @param entityPermissions per entity of the scope, the permissions of the grants that cover it ({@code eperms}
 *                       claim; fix SEC-1: a role granted on one entity gives nothing on another); empty for tokens
 *                       issued without it
 * @param defaultEntityId the entity of requests without an {@code X-Mizan-Entity} header ({@code dent} claim): the
 *                       primary entity when in scope, else the first of the scope; null when not known
 */
public record SessionUser(UUID userId, UUID tenantId, String persona, List<String> roles, List<String> permissions,
        List<UUID> entityIds, int sessionVersion, Map<UUID, List<String>> entityPermissions, UUID defaultEntityId) {

    /** The request header naming the entity a back-office request works in ({@code EntityContext.HEADER}). */
    static final String ENTITY_HEADER = "X-Mizan-Entity";

    public SessionUser {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(persona, "persona");
        roles = roles == null ? List.of() : roles.stream().filter(Objects::nonNull).distinct().sorted().toList();
        permissions = permissions == null ? List.of()
                : permissions.stream().filter(Objects::nonNull).distinct().sorted().toList();
        entityIds = entityIds == null ? List.of() : entityIds.stream().filter(Objects::nonNull).distinct().toList();
        Map<UUID, List<String>> copy = new LinkedHashMap<>();
        if (entityPermissions != null) {
            entityPermissions.forEach((entity, perms) -> copy.put(entity, perms == null ? List.of()
                    : perms.stream().filter(Objects::nonNull).distinct().sorted().toList()));
        }
        entityPermissions = Map.copyOf(copy);
    }

    /** A session without per-entity permissions: {@code permissions} apply in every entity of the scope. */
    public SessionUser(UUID userId, UUID tenantId, String persona, List<String> roles, List<String> permissions,
            List<UUID> entityIds, int sessionVersion) {
        this(userId, tenantId, persona, roles, permissions, entityIds, sessionVersion, Map.of(), null);
    }

    /** A session without roles or entities (tests of the security plumbing). */
    public SessionUser(UUID userId, UUID tenantId, String persona, List<String> permissions, int sessionVersion) {
        this(userId, tenantId, persona, List.of(), permissions, List.of(), sessionVersion);
    }

    /** A session at version 0, the version every user starts with, without roles or entities. */
    public SessionUser(UUID userId, UUID tenantId, String persona, List<String> permissions) {
        this(userId, tenantId, persona, List.of(), permissions, List.of(), 0);
    }

    public boolean hasPermission(String permission) {
        return permissions.contains(permission);
    }

    public boolean hasPermission(Permission permission) {
        return permission != null && permissions.contains(permission.wire());
    }

    /**
     * {@code <tenantId>:<userId>}: who the session is, as the {@code X-Mizan-Session} header reports it to the SPA (and
     * as the SPA states which session it expects on writes, see {@link TenantSessionFilter}).
     */
    public String sessionKey() {
        return tenantId + ":" + userId;
    }

    /** The session of the current request, or empty when the request is anonymous. */
    public static Optional<SessionUser> current() {
        Authentication authentication = SecurityContextHolder.getContextHolderStrategy().getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken token) {
            return Optional.of(of(token.getToken()));
        }
        return Optional.empty();
    }

    /** The session of the current request; for code that only runs on authenticated endpoints. */
    public static SessionUser require() {
        return current().orElseThrow(() -> new AuthenticationCredentialsNotFoundException("No authenticated session"));
    }

    /** When the session token of the current request expires; empty when anonymous or the token has no expiry. */
    public static Optional<Instant> currentExpiry() {
        Authentication authentication = SecurityContextHolder.getContextHolderStrategy().getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken token) {
            return Optional.ofNullable(token.getToken().getExpiresAt());
        }
        return Optional.empty();
    }

    /**
     * Reads a verified token. Missing {@code roles}/{@code ents} claims (tests' hand-made tokens) mean none. With an
     * {@code eperms} claim the permissions are those of the request's entity ({@link #requestEntityHeader()}, else
     * the default entity); a header naming an entity outside the map, or not an id at all, gives none (fix SEC-1).
     */
    static SessionUser of(Jwt jwt) {
        Object version = jwt.getClaims().get(SessionTokens.SESSION_VERSION_CLAIM);
        List<String> entities = jwt.getClaimAsStringList(SessionTokens.ENTITIES_CLAIM);
        Map<UUID, List<String>> perEntity =
                entityPermissions(jwt.getClaims().get(SessionTokens.ENTITY_PERMISSIONS_CLAIM),
                        jwt.getClaimAsStringList(SessionTokens.PERMISSIONS_CLAIM));
        String defaultEntity = jwt.getClaimAsString(SessionTokens.DEFAULT_ENTITY_CLAIM);
        UUID defaultEntityId = defaultEntity == null ? null : UUID.fromString(defaultEntity);
        List<String> permissions = perEntity.isEmpty() ? jwt.getClaimAsStringList(SessionTokens.PERMISSIONS_CLAIM)
                : effectivePermissions(perEntity, defaultEntityId, requestEntityHeader());
        return new SessionUser(
                UUID.fromString(jwt.getSubject()),
                UUID.fromString(jwt.getClaimAsString(SessionTokens.TENANT_CLAIM)),
                jwt.getClaimAsString(SessionTokens.PERSONA_CLAIM),
                jwt.getClaimAsStringList(SessionTokens.ROLES_CLAIM),
                permissions,
                entities == null ? List.of() : entities.stream().map(UUID::fromString).toList(),
                version instanceof Number number ? number.intValue() : 0,
                perEntity,
                defaultEntityId);
    }

    /** The permissions of {@code header}'s entity, or of the default entity without a header. */
    static List<String> effectivePermissions(Map<UUID, List<String>> perEntity, UUID defaultEntityId, String header) {
        UUID entity;
        if (header == null || header.isBlank()) {
            entity = defaultEntityId;
        } else {
            try {
                entity = UUID.fromString(header.strip());
            } catch (IllegalArgumentException e) {
                return List.of();
            }
        }
        return entity == null ? List.of() : perEntity.getOrDefault(entity, List.of());
    }

    private static Map<UUID, List<String>> entityPermissions(Object claim, List<String> same) {
        if (!(claim instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<UUID, List<String>> result = new LinkedHashMap<>();
        map.forEach((key, value) -> {
            if (key != null && SessionTokens.SAME_PERMISSIONS.equals(value)) {
                result.put(UUID.fromString(key.toString()), same == null ? List.of() : List.copyOf(same));
            } else if (key != null && value instanceof Collection<?> values) {
                result.put(UUID.fromString(key.toString()), values.stream().map(String::valueOf).toList());
            }
        });
        return result;
    }

    /**
     * The {@code X-Mizan-Entity} header of the current web request (the same header {@code EntityContext} reads), or
     * null outside a request.
     */
    static String requestEntityHeader() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servlet) {
            return servlet.getRequest().getHeader(ENTITY_HEADER);
        }
        return null;
    }
}
