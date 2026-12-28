package app.mizan.platform.webhooks;

import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * A connector of the current tenant ({@code connector} row) without its secret.
 *
 * @param state     ACTIVE, PAUSED or DISABLED; only ACTIVE connectors accept deliveries
 * @param hasSecret true once a webhook secret was generated (deliveries need one)
 */
public record ConnectorView(UUID id, ConnectorKind kind, String code, String name, String state, JsonNode config,
        boolean hasSecret, String secretKeyId, int version, Instant createdAt) {
}
