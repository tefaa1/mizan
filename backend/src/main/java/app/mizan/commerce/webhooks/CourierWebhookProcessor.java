package app.mizan.commerce.webhooks;

import app.mizan.commerce.sync.CommerceSync;
import app.mizan.platform.webhooks.ConnectorKind;
import app.mizan.platform.webhooks.WebhookEnvelope;
import app.mizan.platform.webhooks.WebhookProcessor;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * {@code COURIER_FEED_MOCK}: shipment statuses and COD changes (docs/spec/commerce.md 8.3). Runs in the platform's
 * {@code platform.process-webhook} transaction with the tenant and all entities bound.
 */
@Component
class CourierWebhookProcessor implements WebhookProcessor {

    static final String STATUS = "shipments/status";
    static final String COD_CHANGED = "shipments/cod_changed";

    private final CommerceSync sync;

    CourierWebhookProcessor(CommerceSync sync) {
        this.sync = sync;
    }

    @Override
    public ConnectorKind connectorKind() {
        return ConnectorKind.COURIER_FEED_MOCK;
    }

    @Override
    public Set<String> topics() {
        return Set.of(STATUS, COD_CHANGED);
    }

    @Override
    public void process(WebhookEnvelope envelope) {
        CommerceSync.Source source = new CommerceSync.Source(envelope.connectorId(), envelope.inboxId(),
                envelope.providerEventId(), envelope.topic());
        if (STATUS.equals(envelope.topic())) {
            sync.applyCourierStatus(envelope.payload(), source);
        } else if (COD_CHANGED.equals(envelope.topic())) {
            sync.applyCodChanged(envelope.payload(), source);
        }
    }
}
