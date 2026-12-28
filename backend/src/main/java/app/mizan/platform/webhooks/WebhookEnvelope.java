package app.mizan.platform.webhooks;

import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * A received webhook as a {@link WebhookProcessor} gets it: the stored {@code webhook_inbox} row.
 *
 * @param inboxId         {@code webhook_inbox.id}
 * @param providerEventId the provider's event id (deliveries are deduplicated on it)
 * @param topic           the provider's topic, e.g. {@code orders/create}
 * @param attempts        processing attempts before this one
 */
public record WebhookEnvelope(UUID inboxId, UUID connectorId, ConnectorKind connectorKind, String providerEventId,
        String topic, Instant receivedAt, JsonNode payload, int attempts) {
}
