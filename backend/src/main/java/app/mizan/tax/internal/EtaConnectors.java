package app.mizan.tax.internal;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the tenant's ACTIVE {@code ETA_MOCK} connectors (r2a 9.1: {@code config.entityId}, {@code taxpayerId},
 * {@code receivedSyncedThrough}). Read only: the platform's {@code Connectors} API does not list ETA_MOCK yet (its Java
 * enum lacks the kind), so this reads the row directly.
 */
@Component
public class EtaConnectors {

    /** One connector. */
    public record Connector(UUID id, UUID entityId, String taxpayerId, JsonNode config) {

        public LocalDate syncedThrough(String direction) {
            String key = "SENT".equals(direction) ? "sentSyncedThrough" : "receivedSyncedThrough";
            String value = config.path(key).asString(null);
            return value == null || value.isBlank() ? null : LocalDate.parse(value);
        }
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    EtaConnectors(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Optional<Connector> forEntity(UUID entityId) {
        return all().stream().filter(c -> entityId.equals(c.entityId())).findFirst();
    }

    public List<Connector> all() {
        return jdbc.sql("""
                        select id, config::text as config from connector
                        where kind = 'ETA_MOCK' and state = 'ACTIVE' order by code
                        """)
                .query((rs, i) -> {
                    JsonNode config = json.readTree(rs.getString("config"));
                    String entity = config.path("entityId").asString(null);
                    return new Connector(rs.getObject("id", UUID.class),
                            entity == null ? null : UUID.fromString(entity),
                            config.path("taxpayerId").asString(""), config);
                })
                .list();
    }
}
