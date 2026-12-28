package app.mizan.commerce.refunds;

import app.mizan.platform.jobs.JobHandler;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * {@code commerce.refund-payment-changed} (r2a 5.1), payload {@link app.mizan.commerce.RefundPaymentChanged}: payables
 * reports the state of a REFUND payment; commerce mirrors it on the refund.
 */
@Component
class RefundJobs implements JobHandler {

    public static final String REFUND_PAYMENT_CHANGED = "commerce.refund-payment-changed";

    private final RefundService refunds;

    RefundJobs(RefundService refunds) {
        this.refunds = refunds;
    }

    @Override
    public String type() {
        return REFUND_PAYMENT_CHANGED;
    }

    @Override
    public void handle(JsonNode payload) {
        UUID refundId = UUID.fromString(payload.path("refundId").asString());
        String paymentId = payload.path("paymentId").asString(null);
        String changedOn = payload.path("changedOn").asString(null);
        refunds.paymentChanged(refundId, paymentId == null || paymentId.isBlank() ? null : UUID.fromString(paymentId),
                payload.path("paymentState").asString(null),
                changedOn == null || changedOn.isBlank() ? null : LocalDate.parse(changedOn));
    }
}
