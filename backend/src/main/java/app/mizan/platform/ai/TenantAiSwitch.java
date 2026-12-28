package app.mizan.platform.ai;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The workspace's AI switch ({@code tenant.ai_enabled}, ADR-014); false for new tenants. */
@Service
public class TenantAiSwitch {

    private final JdbcClient jdbc;

    TenantAiSwitch(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public boolean enabled(UUID tenantId) {
        return jdbc.sql("select ai_enabled from tenant where id = :id").param("id", tenantId).query(Boolean.class)
                .optional().orElse(false);
    }

    /** Changes the switch of the bound tenant; the database refuses any other tenant. */
    @Transactional
    public void set(UUID tenantId, boolean enabled) {
        jdbc.sql("select platform_set_ai_enabled(:id, :enabled)").param("id", tenantId).param("enabled", enabled)
                .query(rs -> { });
    }
}
