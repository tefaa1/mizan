package app.mizan.platform.entity;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** {@link LegalEntities} on {@code legal_entity} (tenant-scoped by RLS). */
@Component
class JdbcLegalEntities implements LegalEntities {

    private static final String COLUMNS = """
            e.id, e.code, e.name_en, e.name_ar, e.country_pack, e.mode, e.functional_currency, e.time_zone,
            e.calendar_id, e.cut_over_date, e.opening_period_end, e.go_live_state, e.settings::text as settings,
            e.version""";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AuditLog auditLog;
    private final TransactionTemplate readOnly;

    JdbcLegalEntities(JdbcClient jdbc, JsonMapper json, AuditLog auditLog, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.json = json;
        this.auditLog = auditLog;
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
    }

    @Override
    public Optional<LegalEntity> find(UUID id) {
        if (id == null) {
            return Optional.empty();
        }
        TenantContext.require();
        return readOnly.execute(status -> jdbc.sql("select " + COLUMNS + " from legal_entity e where e.id = :id")
                .param("id", id)
                .query(this::toEntity)
                .optional());
    }

    @Override
    public LegalEntity primary() {
        UUID tenantId = TenantContext.require();
        return readOnly.execute(status -> jdbc.sql("select " + COLUMNS + """
                         from tenant t join legal_entity e on e.id = t.primary_entity_id
                        where t.id = :tenantId
                        """)
                .param("tenantId", tenantId)
                .query(this::toEntity)
                .optional())
                .orElseThrow(() -> new DomainException("no_primary_entity",
                        "The workspace has no primary legal entity.", HttpStatus.CONFLICT));
    }

    @Override
    public List<LegalEntity> list() {
        TenantContext.require();
        return readOnly.execute(status -> jdbc.sql("select " + COLUMNS + " from legal_entity e order by e.code")
                .query(this::toEntity)
                .list());
    }

    @Override
    @Transactional
    public LegalEntity setGoLiveState(UUID id, GoLiveState expected, GoLiveState next) {
        if (expected == null || next == null) {
            throw new IllegalArgumentException("expected and next go-live states are required");
        }
        TenantContext.require();
        if (!EntityScope.contains(id)) {
            throw new DomainException("entity_out_of_scope", "You have no access to this legal entity.",
                    HttpStatus.FORBIDDEN);
        }
        Optional<LegalEntity> updated = jdbc.sql("update legal_entity e set go_live_state = :next, version = e.version + 1"
                        + " where e.id = :id and e.go_live_state = :expected returning " + COLUMNS)
                .param("id", id)
                .param("expected", expected.name())
                .param("next", next.name())
                .query(this::toEntity)
                .optional();
        if (updated.isEmpty()) {
            LegalEntity current = find(id).orElseThrow(() -> DomainException.notFound("Legal entity", id));
            throw new DomainException("golive_state_changed",
                    "Legal entity " + current.code() + " is in go-live state " + current.goLiveState() + ", not "
                            + expected + ".",
                    HttpStatus.CONFLICT, Map.of("currentState", current.goLiveState().name()));
        }
        LegalEntity entity = updated.get();
        auditLog.recordForEntity(entity.id(), "entity.golive_state_changed", "legal_entity", entity.id().toString(),
                "Go-live state of " + entity.code() + " moved from " + expected + " to " + next,
                Map.of("from", expected.name(), "to", next.name()));
        return entity;
    }

    private LegalEntity toEntity(ResultSet rs, int row) throws SQLException {
        return new LegalEntity(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                rs.getString("name_en"),
                rs.getString("name_ar"),
                rs.getString("country_pack"),
                EntityMode.valueOf(rs.getString("mode")),
                rs.getString("functional_currency"),
                rs.getString("time_zone"),
                rs.getObject("calendar_id", UUID.class),
                rs.getObject("cut_over_date", LocalDate.class),
                rs.getObject("opening_period_end", LocalDate.class),
                GoLiveState.valueOf(rs.getString("go_live_state")),
                json.readTree(rs.getString("settings")),
                rs.getInt("version"));
    }
}
