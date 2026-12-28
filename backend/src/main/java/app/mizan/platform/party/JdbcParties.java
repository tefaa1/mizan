package app.mizan.platform.party;

import app.mizan.platform.tenancy.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** {@link Parties} on {@code party} (tenant-scoped by RLS). */
@Component
class JdbcParties implements Parties {

    private static final String SELECT = """
            select id, kind, code, name_en, name_ar, tax_id, email, user_id, manager_user_id, settings::text as settings,
                   version
            from party
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final TransactionTemplate readOnly;

    JdbcParties(JdbcClient jdbc, JsonMapper json, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.json = json;
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
    }

    @Override
    public Optional<Party> find(UUID id) {
        if (id == null) {
            return Optional.empty();
        }
        TenantContext.require();
        return readOnly.execute(status -> jdbc.sql(SELECT + "where id = :id")
                .param("id", id)
                .query(this::toParty)
                .optional());
    }

    @Override
    public Optional<Party> findByCode(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        UUID tenantId = TenantContext.require();
        return readOnly.execute(status -> jdbc.sql(SELECT + "where tenant_id = :tenantId and code = :code")
                .param("tenantId", tenantId)
                .param("code", code.strip())
                .query(this::toParty)
                .optional());
    }

    @Override
    public List<Party> list(PartyKind kind) {
        UUID tenantId = TenantContext.require();
        return readOnly.execute(status -> kind == null
                ? jdbc.sql(SELECT + "where tenant_id = :tenantId order by code")
                        .param("tenantId", tenantId)
                        .query(this::toParty)
                        .list()
                : jdbc.sql(SELECT + "where tenant_id = :tenantId and kind = :kind order by code")
                        .param("tenantId", tenantId)
                        .param("kind", kind.name())
                        .query(this::toParty)
                        .list());
    }

    private Party toParty(ResultSet rs, int row) throws SQLException {
        return new Party(
                rs.getObject("id", UUID.class),
                PartyKind.valueOf(rs.getString("kind")),
                rs.getString("code"),
                rs.getString("name_en"),
                rs.getString("name_ar"),
                rs.getString("tax_id"),
                rs.getString("email"),
                rs.getObject("user_id", UUID.class),
                rs.getObject("manager_user_id", UUID.class),
                json.readTree(rs.getString("settings")),
                rs.getInt("version"));
    }
}
