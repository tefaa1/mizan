package app.mizan.platform.webhooks;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.InstantSource;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@link Connectors} on the {@code connector} table (row-level security by tenant). */
@Service
class ConnectorService implements Connectors {

    private static final String SELECT = """
            select id, kind, code, name, state, config::text as config, secret_ciphertext is not null as has_secret,
                   secret_key_id, version, created_at
            from connector
            """;

    /** A connector's secret, decrypted. */
    record Secret(UUID connectorId, String value) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ConnectorSecrets secrets;
    private final AuditLog audit;
    private final InstantSource clock;

    ConnectorService(JdbcClient jdbc, JsonMapper json, ConnectorSecrets secrets, AuditLog audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.secrets = secrets;
        this.audit = audit;
        this.clock = InstantSource.system();
    }

    @Override
    @Transactional
    public ConnectorView create(ConnectorKind kind, String code, String name, JsonNode config) {
        if (code == null || code.isBlank() || name == null || name.isBlank()) {
            throw DomainException.badRequest("invalid_connector", "A connector needs a code and a name.");
        }
        UUID id = Ids.newId();
        ConnectorSecrets.Sealed sealed = secrets.encrypt(ConnectorSecrets.newSecret());
        try {
            jdbc.sql("""
                            insert into connector (id, tenant_id, kind, code, name, config, secret_ciphertext,
                                                   secret_key_id)
                            values (:id, :tenantId, :kind, :code, :name, cast(:config as jsonb), :ciphertext, :keyId)
                            """)
                    .param("id", id)
                    .param("tenantId", TenantContext.require())
                    .param("kind", kind.name())
                    .param("code", code.strip())
                    .param("name", name.strip())
                    .param("config", config == null || config.isNull() ? "{}" : json.writeValueAsString(config))
                    .param("ciphertext", sealed.ciphertext())
                    .param("keyId", sealed.keyId())
                    .update();
        } catch (DuplicateKeyException e) {
            throw new DomainException("duplicate", "A connector with the code " + code + " already exists.",
                    HttpStatus.CONFLICT, Map.of("code", code));
        }
        ConnectorView view = find(id).orElseThrow();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("kind", kind.name());
        data.put("code", view.code());
        audit.record("connector.created", "connector", id.toString(), "Created the connector " + view.name(), data);
        return view;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ConnectorView> find(UUID connectorId) {
        return jdbc.sql(SELECT + "where tenant_id = :tenantId and id = :id")
                .param("tenantId", TenantContext.require())
                .param("id", connectorId)
                .query(this::view)
                .optional();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ConnectorView> findByCode(String code) {
        return jdbc.sql(SELECT + "where tenant_id = :tenantId and code = :code")
                .param("tenantId", TenantContext.require())
                .param("code", code)
                .query(this::view)
                .optional();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConnectorView> list() {
        return jdbc.sql(SELECT + "where tenant_id = :tenantId order by code")
                .param("tenantId", TenantContext.require())
                .query(this::view)
                .list();
    }

    @Override
    @Transactional
    public Map<String, String> sign(UUID connectorId, String providerEventId, String topic, byte[] body) {
        if (providerEventId == null || providerEventId.isBlank() || topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("A signed delivery needs an event id and a topic");
        }
        String secret = ensureSecret(connectorId);
        Map<String, String> headers = new LinkedHashMap<>();
        String timestamp = Long.toString(clock.instant().getEpochSecond());
        headers.put(WebhookHeaders.HMAC, WebhookSignatures.sign(secret, timestamp, providerEventId, topic, body));
        headers.put(WebhookHeaders.TIMESTAMP, timestamp);
        headers.put(WebhookHeaders.EVENT_ID, providerEventId);
        headers.put(WebhookHeaders.TOPIC, topic);
        headers.put("content-type", "application/json");
        return headers;
    }

    /** The decrypted secret of a connector of the bound tenant; empty when it has none yet. */
    Optional<String> secret(UUID connectorId) {
        return jdbc.sql("""
                        select secret_ciphertext, secret_key_id from connector
                        where tenant_id = :tenantId and id = :id and secret_ciphertext is not null
                        """)
                .param("tenantId", TenantContext.require())
                .param("id", connectorId)
                .query((rs, n) -> secrets.decrypt(rs.getBytes("secret_ciphertext"), rs.getString("secret_key_id")))
                .optional();
    }

    /** The connector's secret, generated (and audited) first if it has none. */
    private String ensureSecret(UUID connectorId) {
        Optional<String> existing = secret(connectorId);
        if (existing.isPresent()) {
            return existing.get();
        }
        ConnectorView connector = find(connectorId)
                .orElseThrow(() -> DomainException.notFound("Connector", connectorId));
        String secret = ConnectorSecrets.newSecret();
        ConnectorSecrets.Sealed sealed = secrets.encrypt(secret);
        int updated = jdbc.sql("""
                        update connector set secret_ciphertext = :ciphertext, secret_key_id = :keyId,
                                             version = version + 1
                        where tenant_id = :tenantId and id = :id and secret_ciphertext is null
                        """)
                .param("ciphertext", sealed.ciphertext())
                .param("keyId", sealed.keyId())
                .param("tenantId", TenantContext.require())
                .param("id", connectorId)
                .update();
        if (updated == 0) {
            // someone else generated it meanwhile
            return secret(connectorId).orElseThrow();
        }
        audit.record("connector.secret_generated", "connector", connectorId.toString(),
                "Generated the webhook secret of " + connector.name(), Map.of("keyId", sealed.keyId()));
        return secret;
    }

    private ConnectorView view(ResultSet rs, int n) throws SQLException {
        return new ConnectorView(rs.getObject("id", UUID.class), ConnectorKind.valueOf(rs.getString("kind")),
                rs.getString("code"), rs.getString("name"), rs.getString("state"),
                json.readTree(rs.getString("config")), rs.getBoolean("has_secret"), rs.getString("secret_key_id"),
                rs.getInt("version"), rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
