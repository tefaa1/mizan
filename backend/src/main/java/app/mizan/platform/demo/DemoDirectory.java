package app.mizan.platform.demo;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Read queries over tenants, users, role grants and legal entities.
 *
 * <p>Everything except {@link #tenant} reads tenant-scoped tables: call it inside a transaction started while the tenant
 * is bound in {@code TenantContext}, or row-level security returns nothing. The explicit {@code tenant_id} filters are
 * not what isolates tenants (RLS is); they let Postgres use the {@code (tenant_id, ...)} indexes.
 */
@Component
class DemoDirectory {

    /** A row of {@code app_user}; {@code sessionVersion} goes into the tokens issued for the user. */
    record DemoUser(UUID id, String persona, String displayName, String title, String locale, String app,
            String description, int sessionVersion) {
    }

    /** A row of {@code tenant}; {@code poolState} is WARM, CLAIMED, RETIRED or null (V6). */
    record TenantRecord(UUID id, String name, String kind, Instant createdAt, LocalDate asOfDate,
            UUID primaryEntityId, String poolState) {

        boolean isSandbox() {
            return "SANDBOX".equals(kind);
        }

        /** A sandbox its visitor has reset: its sessions are over and the pool worker deletes it. */
        boolean isRetired() {
            return "RETIRED".equals(poolState);
        }
    }

    /** A valid grant of a user: the role key and its entities ({@code null}: every entity of the tenant). */
    record Grant(String role, List<UUID> entityIds) {
    }

    /** Users of this app can sign in to the back office; portal users ({@code portal}) cannot in R1. */
    static final String BACKOFFICE_APP = "backoffice";

    /** The platform's own user (grants the seed roles); never listed, never signs in. */
    static final String SYSTEM_PERSONA = "system";

    private static final String USER_COLUMNS =
            "id, persona_key, display_name, title, locale, app, description, session_version";

    private final JdbcClient jdbc;

    DemoDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Tenants have no row-level security; this works with or without a bound tenant. */
    Optional<TenantRecord> tenant(UUID tenantId) {
        return jdbc.sql("""
                        select id, name, kind, created_at, as_of_date, primary_entity_id, pool_state
                        from tenant where id = :id
                        """)
                .param("id", tenantId)
                .query((rs, row) -> new TenantRecord(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("kind"), rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("as_of_date", LocalDate.class), rs.getObject("primary_entity_id", UUID.class),
                        rs.getString("pool_state")))
                .optional();
    }

    /**
     * Active users as personas, back-office users first, each in seed order. Portal users are listed as unavailable
     * (they sign in from R2a); the system user is never listed.
     */
    List<PersonaView> personas(UUID tenantId) {
        return jdbc.sql("""
                        select persona_key, display_name, title, description, app
                        from app_user
                        where tenant_id = :tenantId and active and persona_key <> :system
                        order by app <> :backoffice, created_at, display_name
                        """)
                .param("tenantId", tenantId)
                .param("system", SYSTEM_PERSONA)
                .param("backoffice", BACKOFFICE_APP)
                .query((rs, row) -> new PersonaView(rs.getString("persona_key"), rs.getString("display_name"),
                        rs.getString("title"), rs.getString("description"), rs.getString("app"),
                        true))
                .list();
    }

    Optional<DemoUser> activeUser(UUID tenantId, String persona) {
        return jdbc.sql("select " + USER_COLUMNS + " from app_user"
                        + " where tenant_id = :tenantId and persona_key = :persona and active")
                .param("tenantId", tenantId)
                .param("persona", persona)
                .query(DemoDirectory::user)
                .optional();
    }

    Optional<DemoUser> user(UUID tenantId, UUID userId) {
        return jdbc.sql("select " + USER_COLUMNS + " from app_user where tenant_id = :tenantId and id = :userId")
                .param("tenantId", tenantId)
                .param("userId", userId)
                .query(DemoDirectory::user)
                .optional();
    }

    /** The user's ACTIVE grants valid on the business date {@code asOf} (inclusive validity range). */
    List<Grant> validGrants(UUID tenantId, UUID userId, LocalDate asOf) {
        return jdbc.sql("""
                        select role, entity_ids
                        from role_grant
                        where tenant_id = :tenantId and user_id = :userId and state = 'ACTIVE'
                          and valid_from <= :asOf and (valid_to is null or valid_to >= :asOf)
                        order by role
                        """)
                .param("tenantId", tenantId)
                .param("userId", userId)
                .param("asOf", asOf)
                .query((rs, row) -> new Grant(rs.getString("role"), uuids(rs.getArray("entity_ids"))))
                .list();
    }

    /** The tenant's legal entities, by code. */
    List<MeResponse.EntityInfo> entities(UUID tenantId) {
        return jdbc.sql("""
                        select id, code, name_en, name_ar, mode, functional_currency, time_zone
                        from legal_entity
                        where tenant_id = :tenantId
                        order by code
                        """)
                .param("tenantId", tenantId)
                .query((rs, row) -> new MeResponse.EntityInfo(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("name_en"), rs.getString("name_ar"), rs.getString("mode"),
                        rs.getString("functional_currency"), rs.getString("time_zone")))
                .list();
    }

    private static List<UUID> uuids(Array array) throws SQLException {
        if (array == null) {
            return null;
        }
        Object values = array.getArray();
        if (values instanceof UUID[] ids) {
            return Arrays.asList(ids);
        }
        return Arrays.stream((Object[]) values).map(value -> UUID.fromString(value.toString())).toList();
    }

    private static DemoUser user(ResultSet rs, int row) throws SQLException {
        return new DemoUser(rs.getObject("id", UUID.class), rs.getString("persona_key"), rs.getString("display_name"),
                rs.getString("title"), rs.getString("locale"), rs.getString("app"), rs.getString("description"),
                rs.getInt("session_version"));
    }
}
