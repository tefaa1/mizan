package app.mizan.platform.webhooks;

import app.mizan.platform.jobs.JobQueue;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Enqueues {@link RedactWebhookPayloadsJob} once a day (and shortly after every start), as a system job deduplicated
 * by its key, so several instances queue it once. Off with the job runner ({@code app.jobs.enabled=false}).
 */
@Component
@ConditionalOnBooleanProperty(name = "app.jobs.enabled", matchIfMissing = true)
class WebhookRetentionScheduler {

    private static final Logger log = LoggerFactory.getLogger(WebhookRetentionScheduler.class);

    private final JobQueue jobs;
    private final TransactionTemplate transaction;

    WebhookRetentionScheduler(JobQueue jobs, PlatformTransactionManager transactions) {
        this.jobs = jobs;
        this.transaction = new TransactionTemplate(transactions);
    }

    @Scheduled(initialDelayString = "${app.webhooks.payload-redaction-initial-delay:15m}",
            fixedDelayString = "${app.webhooks.payload-redaction-interval:24h}")
    void enqueue() {
        try {
            transaction.executeWithoutResult(status ->
                    jobs.enqueueOnce(RedactWebhookPayloadsJob.TYPE, "daily", Map.of()));
        } catch (RuntimeException e) {
            log.warn("Could not queue the webhook payload redaction; it is queued again on schedule", e);
        }
    }
}
