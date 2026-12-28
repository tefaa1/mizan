package app.mizan.platform.webhooks;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * The connectors of the current tenant (SPEC 3.1 {@code connector}): the store and courier-feed mocks that deliver
 * webhooks. Their secrets are AES-GCM encrypted with the data key ({@code MIZAN_DATA_KEY}, a key id per row) and never
 * leave the platform: in-process senders (the seed builder replaying {@code webhooks.jsonl}, the {@code /mock}
 * endpoints) get signed headers from {@link #sign} instead. Calls join the caller's transaction.
 */
public interface Connectors {

    /** Creates an ACTIVE connector with a fresh random secret; audited. 409 {@code duplicate} for a taken code. */
    ConnectorView create(ConnectorKind kind, String code, String name, JsonNode config);

    Optional<ConnectorView> find(UUID connectorId);

    Optional<ConnectorView> findByCode(String code);

    /** Every connector of the tenant, by code. */
    List<ConnectorView> list();

    /**
     * Signs a delivery exactly like the provider would: the {@link WebhookHeaders} for the body, timestamped now.
     * Generates the connector's secret first if it has none yet (seeded connectors, V7).
     *
     * @return lower-case header names to values, ready for {@link WebhookIntake#receive}
     */
    Map<String, String> sign(UUID connectorId, String providerEventId, String topic, byte[] body);
}
