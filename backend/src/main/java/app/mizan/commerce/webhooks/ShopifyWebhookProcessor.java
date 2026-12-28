package app.mizan.commerce.webhooks;

import app.mizan.commerce.sync.CommerceSync;
import app.mizan.commerce.sync.StorePayments;
import app.mizan.platform.webhooks.ConnectorKind;
import app.mizan.platform.webhooks.WebhookEnvelope;
import app.mizan.platform.webhooks.WebhookProcessor;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * {@code SHOPIFY_MOCK}: orders and fulfillments of the store (docs/spec/commerce.md 8.2). Runs in the platform's
 * {@code platform.process-webhook} transaction with the tenant and all entities bound.
 */
@Component
class ShopifyWebhookProcessor implements WebhookProcessor {

    static final Set<String> ORDER_TOPICS = Set.of("orders/create", "orders/updated", "orders/cancelled");
    static final String FULFILLMENT = "fulfillments/create";

    static final String PAID = "orders/paid";
    static final String REFUND = "refunds/create";

    private final CommerceSync sync;
    private final StorePayments payments;

    ShopifyWebhookProcessor(CommerceSync sync, StorePayments payments) {
        this.sync = sync;
        this.payments = payments;
    }

    @Override
    public ConnectorKind connectorKind() {
        return ConnectorKind.SHOPIFY_MOCK;
    }

    @Override
    public Set<String> topics() {
        return Set.of("orders/create", "orders/updated", "orders/cancelled", FULFILLMENT, PAID, REFUND);
    }

    @Override
    public void process(WebhookEnvelope envelope) {
        CommerceSync.Source source = new CommerceSync.Source(envelope.connectorId(), envelope.inboxId(),
                envelope.providerEventId(), envelope.topic());
        if (PAID.equals(envelope.topic())) {
            payments.applyPaid(envelope.payload(), source);
        } else if (REFUND.equals(envelope.topic())) {
            payments.applyRefund(envelope.payload(), source);
        } else if (FULFILLMENT.equals(envelope.topic())) {
            sync.applyFulfillment(envelope.payload(), source);
        } else if (ORDER_TOPICS.contains(envelope.topic())) {
            sync.applyOrder(envelope.payload(), source);
        }
    }
}
