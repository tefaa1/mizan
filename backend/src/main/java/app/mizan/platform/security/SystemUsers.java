package app.mizan.platform.security;

import app.mizan.platform.tenancy.TenantContext;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The platform's own account in each tenant (persona {@code system}, inactive, never signs in). It is the maker of the
 * approval requests that rules, jobs and detectors open (for example a RULE match proposal or the write-off an expired
 * exception proposes), because {@code approval_request.maker_id} is never null and no human made them. Joins the
 * caller's transaction; row-level security confines it to the bound tenant, and every sandbox has its own copy.
 */
@Component
public class SystemUsers {

    /** The persona key of the system account. */
    public static final String PERSONA_KEY = "system";

    private final JdbcClient jdbc;

    SystemUsers(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The bound tenant's system user id.
     *
     * @throws IllegalStateException when the tenant has no system user (never true for seeded tenants and sandboxes)
     */
    public UUID id() {
        UUID tenantId = TenantContext.require();
        return jdbc.sql("select id from app_user where tenant_id = :tenantId and persona_key = :persona")
                .param("tenantId", tenantId)
                .param("persona", PERSONA_KEY)
                .query(UUID.class)
                .optional()
                .orElseThrow(() -> new IllegalStateException("Tenant " + tenantId + " has no system user"));
    }
}
