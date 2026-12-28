package app.mizan.platform.webhooks;

import java.util.Map;
import java.util.UUID;

/**
 * Receives a webhook delivery: verifies its signature with the connector's secret, stores it in
 * {@code webhook_inbox} (a repeated provider event id is recorded as DUPLICATE) and enqueues
 * {@code platform.process-webhook}. The HTTP endpoint {@code POST /api/webhooks/{connectorId}} and the seed builder use
 * the same path.
 *
 * <p>Implemented by the platform (P2).
 */
public interface WebhookIntake {

    /**
     * @param headers the delivery's HTTP headers (names lower-case)
     * @param body    the raw body, exactly as signed
     * @return the {@code webhook_inbox} id
     */
    UUID receive(UUID connectorId, Map<String, String> headers, byte[] body);

    /**
     * r2b 11.10 (seed builder only: a SEED tenant or the month-end clone being built): stores a delivery as FAILED with {@code last_error =
     * 'deferred_by_seed'}, so R1's replay endpoint processes it later in a sandbox. No signature check.
     */
    default UUID receiveDeferred(UUID tenantId, UUID connectorId, Map<String, String> headers, byte[] body,
            java.time.Instant receivedAt) {
        throw new UnsupportedOperationException("receiveDeferred");
    }
}
