package app.mizan.platform.webhooks;

import app.mizan.platform.jobs.JobHandler;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * {@code platform.redact-webhook-payloads}: a system job (no tenant) that replaces the raw payload of every final
 * delivery (PROCESSED, DUPLICATE, FAILED) received longer than {@code app.webhooks.payload-retention} ago (default 30
 * days) with {@code {"redacted": true}} and stamps {@code payload_redacted_at}, across all tenants, through the SECURITY
 * DEFINER function {@code platform_redact_webhook_payloads} (V8). RECEIVED deliveries keep their payload until they are
 * applied. Enqueued daily by {@link WebhookRetentionScheduler}; running it twice changes nothing twice.
 */
@Component
class RedactWebhookPayloadsJob implements JobHandler {

    static final String TYPE = "platform.redact-webhook-payloads";

    private static final Logger log = LoggerFactory.getLogger(RedactWebhookPayloadsJob.class);

    private final JdbcClient jdbc;
    private final Duration retention;

    RedactWebhookPayloadsJob(JdbcClient jdbc, WebhookProperties properties) {
        this.jdbc = jdbc;
        this.retention = properties.payloadRetention();
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void handle(JsonNode payload) {
        int redacted = redact();
        if (redacted > 0) {
            log.info("Redacted the payload of {} webhook deliveries older than {}", redacted, retention);
        }
    }

    /** Redacts what is due now; returns the number of deliveries redacted. */
    int redact() {
        Integer redacted = jdbc.sql("select platform_redact_webhook_payloads(make_interval(secs => :seconds))")
                .param("seconds", (double) retention.toSeconds())
                .query(Integer.class)
                .single();
        return redacted == null ? 0 : redacted;
    }
}
