package app.mizan.platform.webhooks;

import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.tenancy.TenantContext;
import java.sql.Timestamp;
import java.time.InstantSource;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code platform.process-webhook {inboxId}}: hands an inbox row to the {@link WebhookProcessor} beans of its connector
 * kind that handle its topic, in the job's transaction, and marks it PROCESSED with it. Topics no processor handles
 * are PROCESSED without action. The deliveries of one connector are applied one at a time and in the order the intake
 * accepted them (PRODUCT 6, "apply in source order"): under a transaction-scoped advisory lock per connector, a job
 * applies the connector's oldest RECEIVED row, which is its own unless an earlier one is still waiting (every RECEIVED
 * row has a job, so the earlier row's job applies the later one). A processor failure rolls its work back, records
 * FAILED with the attempt count and the error (in a transaction of its own, so it survives), and rethrows: the job
 * runner retries that row with exponential backoff until the job's attempts are used up, and later deliveries do not
 * wait for it (a failed row is replayed from the inbox, {@code POST /api/webhook-inbox/{id}/replay}).
 */
@Component
class ProcessWebhookJob implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(ProcessWebhookJob.class);
    private static final int MAX_ERROR = 2000;
    private static final String LOCK_PREFIX = "platform.webhook-connector:";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ObjectProvider<WebhookProcessor> processors;
    private final TransactionTemplate separateTransaction;
    private final InstantSource clock = InstantSource.system();

    ProcessWebhookJob(JdbcClient jdbc, JsonMapper json, ObjectProvider<WebhookProcessor> processors,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.json = json;
        this.processors = processors;
        this.separateTransaction = new TransactionTemplate(transactionManager);
        this.separateTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public String type() {
        return WebhookIntakeService.PROCESS_JOB;
    }

    @Override
    public void handle(JsonNode payload) {
        UUID inboxId = UUID.fromString(payload.get("inboxId").asString());
        UUID tenantId = TenantContext.require();
        Optional<UUID> connectorId = jdbc.sql("""
                        select connector_id from webhook_inbox where tenant_id = :tenantId and id = :id
                        """)
                .param("tenantId", tenantId)
                .param("id", inboxId)
                .query(UUID.class)
                .optional();
        if (connectorId.isEmpty()) {
            log.debug("Webhook {} is gone", inboxId);
            return;
        }
        // One delivery of a connector at a time, until this job's transaction ends (PRODUCT 6: apply in source order).
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", LOCK_PREFIX + connectorId.get())
                .query((RowCallbackHandler) row -> {
                });
        // The job retries its own failed delivery; otherwise it applies the connector's oldest waiting delivery, which
        // is its own unless an earlier one has not been applied yet (that one's job then finds this one waiting).
        Optional<WebhookEnvelope> found = jdbc.sql("""
                        select i.id, i.connector_id, c.kind, i.provider_event_id, i.topic, i.received_at,
                               i.payload::text as payload, i.attempts, i.status
                        from webhook_inbox i
                        join connector c on c.id = i.connector_id
                        where i.tenant_id = :tenantId and i.connector_id = :connectorId
                          and (i.status = 'RECEIVED' or (i.id = :id and i.status = 'FAILED'))
                        order by (i.id = :id and i.status = 'FAILED') desc, i.received_at, i.id
                        limit 1
                        """)
                .param("tenantId", tenantId)
                .param("connectorId", connectorId.get())
                .param("id", inboxId)
                .query((rs, n) -> new WebhookEnvelope(rs.getObject("id", UUID.class),
                        rs.getObject("connector_id", UUID.class), ConnectorKind.valueOf(rs.getString("kind")),
                        rs.getString("provider_event_id"), rs.getString("topic"),
                        rs.getObject("received_at", OffsetDateTime.class).toInstant(),
                        json.readTree(rs.getString("payload")), rs.getInt("attempts")))
                .optional();
        if (found.isEmpty()) {
            log.debug("Webhook {} is processed already and its connector has nothing waiting", inboxId);
            return;
        }
        WebhookEnvelope envelope = found.get();
        List<WebhookProcessor> handling = processors.orderedStream()
                .filter(p -> p.connectorKind() == envelope.connectorKind() && p.topics().contains(envelope.topic()))
                .toList();
        try {
            for (WebhookProcessor processor : handling) {
                processor.process(envelope);
            }
        } catch (RuntimeException e) {
            recordFailure(tenantId, envelope.inboxId(), e);
            throw e;
        }
        jdbc.sql("""
                        update webhook_inbox
                        set status = 'PROCESSED', attempts = attempts + 1, last_error = null, processed_at = :now
                        where tenant_id = :tenantId and id = :id
                        """)
                .param("now", Timestamp.from(clock.instant()))
                .param("tenantId", tenantId)
                .param("id", envelope.inboxId())
                .update();
        if (handling.isEmpty()) {
            log.debug("No processor handles {} of {}; webhook {} marked processed", envelope.topic(),
                    envelope.connectorKind(), envelope.inboxId());
        }
    }

    private void recordFailure(UUID tenantId, UUID inboxId, RuntimeException failure) {
        String message = failure.getClass().getSimpleName() + ": " + failure.getMessage();
        String error = message.length() > MAX_ERROR ? message.substring(0, MAX_ERROR) : message;
        try {
            separateTransaction.executeWithoutResult(status -> jdbc.sql("""
                            update webhook_inbox
                            set status = 'FAILED', attempts = attempts + 1, last_error = :error
                            where tenant_id = :tenantId and id = :id
                            """)
                    .param("error", error)
                    .param("tenantId", tenantId)
                    .param("id", inboxId)
                    .update());
        } catch (RuntimeException e) {
            log.warn("Could not record the failure of webhook {}", inboxId, e);
        }
    }
}
