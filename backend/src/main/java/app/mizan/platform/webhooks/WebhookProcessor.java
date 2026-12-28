package app.mizan.platform.webhooks;

import java.util.Set;

/**
 * Processes webhooks of one connector kind (commerce implements the Shopify and courier-feed mocks). The platform's
 * job {@code platform.process-webhook {inboxId}} calls it with the tenant and all of its entities bound, in one
 * transaction with the inbox row's status change; it must be idempotent (a replay delivers the same envelope again).
 */
public interface WebhookProcessor {

    ConnectorKind connectorKind();

    /** Topics this processor handles; other topics of the connector are marked PROCESSED without action. */
    Set<String> topics();

    void process(WebhookEnvelope envelope);
}
