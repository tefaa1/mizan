package app.mizan.platform.security;

import app.mizan.platform.tenancy.TenantContext;
import java.sql.Array;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reads role grants as the authorization source of record: the roles a user holds on a business date, per legal entity
 * and up to an amount cap. Approval decisions are checked here rather than against the session's claims, so a grant
 * revoked or expired a minute ago, or an amount above a delegation's cap, never decides anything. Joins the caller's
 * transaction (row-level security confines it to the bound tenant).
 */
@Component
public class UserGrants {

    /**
     * An ACTIVE grant valid on the date it was read for.
     *
     * @param entityIds      the entities it covers; null = every entity of the tenant
     * @param amountCapMinor the largest amount it decides; null = no cap
     */
    public record ValidGrant(UUID id, Role role, List<UUID> entityIds, Long amountCapMinor) {

        /** True when the grant's role holds the permission for this entity and amount. */
        public boolean covers(Permission permission, UUID entityId, Long amountMinor) {
            return role.permissions().contains(permission)
                    && (entityIds == null || entityIds.contains(entityId))
                    && (amountCapMinor == null || amountMinor == null || amountMinor <= amountCapMinor);
        }
    }

    private final JdbcClient jdbc;

    UserGrants(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The user's ACTIVE grants valid on {@code asOf} (inclusive validity range), roles unknown to R1 skipped. */
    public List<ValidGrant> validGrants(UUID userId, LocalDate asOf) {
        return jdbc.sql("""
                        select id, role, entity_ids, amount_cap_minor
                        from role_grant
                        where tenant_id = :tenantId and user_id = :userId and state = 'ACTIVE'
                          and valid_from <= :asOf and (valid_to is null or valid_to >= :asOf)
                        order by role, id
                        """)
                .param("tenantId", TenantContext.require())
                .param("userId", userId)
                .param("asOf", asOf)
                .query((rs, row) -> {
                    UUID id = rs.getObject("id", UUID.class);
                    Optional<Role> role = Role.fromKey(rs.getString("role"));
                    List<UUID> entityIds = uuids(rs.getArray("entity_ids"));
                    long cap = rs.getLong("amount_cap_minor");
                    Long amountCap = rs.wasNull() ? null : cap;
                    return role.map(r -> new ValidGrant(id, r, entityIds, amountCap));
                })
                .list()
                .stream()
                .flatMap(Optional::stream)
                .toList();
    }

    /** True when one of {@code grants} gives the permission for the entity and amount. */
    /**
     * r2a 6.1 delegation caps: a money command of {@code amountMinor} needs a valid grant with the permission whose
     * {@code amount_cap_minor} (if any) covers it; otherwise 403 {@code amount_cap_exceeded} (member {@code capMinor},
     * the largest cap held). Call after the state, version and SoD checks and before {@link StepUp#require()}.
     */
    public void requireWithinCap(UUID userId, Permission permission, UUID entityId, long amountMinor, LocalDate asOf) {
        List<ValidGrant> grants = validGrants(userId, asOf).stream()
                .filter(g -> g.role().permissions().contains(permission)
                        && (g.entityIds() == null || g.entityIds().contains(entityId)))
                .toList();
        if (grants.isEmpty() || grants.stream().anyMatch(g -> g.covers(permission, entityId, amountMinor))) {
            return;
        }
        long cap = grants.stream().map(ValidGrant::amountCapMinor).filter(java.util.Objects::nonNull)
                .mapToLong(Long::longValue).max().orElse(0);
        throw new app.mizan.platform.web.DomainException("amount_cap_exceeded", "This amount is above the cap of your "
                + "grant (" + cap + " minor units).", org.springframework.http.HttpStatus.FORBIDDEN,
                java.util.Map.of("capMinor", cap));
    }

    public static boolean covers(List<ValidGrant> grants, Permission permission, UUID entityId, Long amountMinor) {
        return grants.stream().anyMatch(grant -> grant.covers(permission, entityId, amountMinor));
    }

    private static List<UUID> uuids(Array array) {
        if (array == null) {
            return null;
        }
        try {
            Object values = array.getArray();
            if (values instanceof UUID[] ids) {
                return List.of(ids);
            }
            return Arrays.stream((Object[]) values).map(value -> UUID.fromString(value.toString())).toList();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
