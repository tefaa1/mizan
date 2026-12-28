package app.mizan.platform.webhooks;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link WebhookIntake}: the one path of every delivery, HTTP or in-process. The connector's tenant is looked up first
 * ({@code platform_connector_tenant}) and bound; then the signature is verified with the connector's secret BEFORE the
 * body is parsed, the timestamp is checked against real time, and the raw payload is stored in {@code webhook_inbox}
 * together with the job {@code platform.process-webhook {inboxId}} (one transaction). A repeated provider event id is
 * recorded as a DUPLICATE row of its own (its event id suffixed {@code #dup-<id>}), which is never processed.
 */
@Service
class WebhookIntakeService implements WebhookIntake {

    static final String PROCESS_JOB = "platform.process-webhook";

    private static final Logger log = LoggerFactory.getLogger(WebhookIntakeService.class);
    private static final int MAX_EVENT_ID = 200;
    private static final int MAX_TOPIC = 100;

    /** The outcome of a delivery: its inbox row, RECEIVED or DUPLICATE (then {@code originalInboxId} is set). */
    record Receipt(UUID inboxId, String status, UUID originalInboxId) {

        boolean duplicate() {
            return "DUPLICATE".equals(status);
        }
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ConnectorService connectors;
    private final JobQueue jobs;
    private final WebhookProperties properties;
    private final TransactionTemplate transaction;
    private final InstantSource clock;

    @Autowired
    WebhookIntakeService(JdbcClient jdbc, JsonMapper json, ConnectorService connectors, JobQueue jobs,
            WebhookProperties properties, PlatformTransactionManager transactionManager) {
        this(jdbc, json, connectors, jobs, properties, transactionManager, InstantSource.system());
    }

    WebhookIntakeService(JdbcClient jdbc, JsonMapper json, ConnectorService connectors, JobQueue jobs,
            WebhookProperties properties, PlatformTransactionManager transactionManager, InstantSource clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.connectors = connectors;
        this.jobs = jobs;
        this.properties = properties;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    @Override
    public UUID receive(UUID connectorId, Map<String, String> headers, byte[] body) {
        return deliver(connectorId, headers, body).inboxId();
    }

    /**
     * Receives a delivery. Without a bound tenant (the HTTP endpoint) the connector's tenant is bound for the duration;
     * with one (an in-process sender) the connector must belong to it.
     *
     * @throws DomainException 404 {@code not_found} (unknown connector), 409 {@code connector_inactive}, 400
     *                         {@code invalid_webhook} (headers missing), 401 {@code invalid_signature}, 401
     *                         {@code stale_timestamp}, 400 {@code invalid_payload} (not a JSON object), 413
     *                         {@code payload_too_large}
     */
    Receipt deliver(UUID connectorId, Map<String, String> headers, byte[] body) {
        return deliver(connectorId, headers, body, () -> { });
    }

    /**
     * As {@link #deliver(UUID, Map, byte[])}, running {@code authenticated} once the signature and the timestamp were
     * verified and before anything is stored: the HTTP endpoint spends the connector's rate limit there, so unsigned
     * requests cannot use it up (fix SEC-2).
     */
    Receipt deliver(UUID connectorId, Map<String, String> headers, byte[] body, Runnable authenticated) {
        if (body == null || body.length > properties.maxBodySize().toBytes()) {
            throw new DomainException("payload_too_large", "The delivery is larger than "
                    + properties.maxBodySize().toKilobytes() + " KB.", HttpStatus.CONTENT_TOO_LARGE);
        }
        Map<String, String> lowerCase = lowerCase(headers);
        UUID tenantId = jdbc.sql("select platform_connector_tenant(:id)")
                .param("id", connectorId)
                .query(UUID.class)
                .optional()
                .orElseThrow(() -> DomainException.notFound("Connector", connectorId));
        Optional<UUID> bound = TenantContext.current();
        if (bound.isPresent()) {
            if (!bound.get().equals(tenantId)) {
                throw DomainException.notFound("Connector", connectorId);
            }
            return transaction.execute(status -> deliverInTenant(connectorId, lowerCase, body, authenticated));
        }
        try {
            return EntityScope.callWithAll(tenantId,
                    () -> transaction.execute(status -> deliverInTenant(connectorId, lowerCase, body, authenticated)));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Receipt deliverInTenant(UUID connectorId, Map<String, String> headers, byte[] body,
            Runnable authenticated) {
        UUID tenantId = TenantContext.require();
        ConnectorView connector = connectors.find(connectorId)
                .orElseThrow(() -> DomainException.notFound("Connector", connectorId));
        if (!"ACTIVE".equals(connector.state())) {
            throw new DomainException("connector_inactive", "The connector " + connector.code() + " is "
                    + connector.state() + " and accepts no deliveries.", HttpStatus.CONFLICT);
        }
        String signature = headers.get(WebhookHeaders.HMAC);
        String timestamp = headers.get(WebhookHeaders.TIMESTAMP);
        String eventId = headers.get(WebhookHeaders.EVENT_ID);
        String topic = headers.get(WebhookHeaders.TOPIC);
        List<String> missing = new ArrayList<>();
        if (blank(signature)) {
            missing.add(WebhookHeaders.HMAC);
        }
        if (blank(timestamp)) {
            missing.add(WebhookHeaders.TIMESTAMP);
        }
        if (blank(eventId)) {
            missing.add(WebhookHeaders.EVENT_ID);
        }
        if (blank(topic)) {
            missing.add(WebhookHeaders.TOPIC);
        }
        if (!missing.isEmpty()) {
            throw new DomainException("invalid_webhook", "The delivery lacks the headers " + String.join(", ", missing)
                    + ".", HttpStatus.BAD_REQUEST, Map.of("missingHeaders", missing));
        }
        // 1. authenticity, before anything reads the body
        String secret = connectors.secret(connectorId).orElse(null);
        if (secret == null || !WebhookSignatures.matches(secret, timestamp, eventId, topic, body, signature)) {
            log.info("Rejected a delivery to connector {} of tenant {}: bad signature", connector.code(), tenantId);
            throw new DomainException("invalid_signature", "The delivery's signature does not match.",
                    HttpStatus.UNAUTHORIZED);
        }
        // 2. freshness: a captured delivery cannot be replayed later
        Instant sentAt = parseTimestamp(timestamp);
        Instant now = clock.instant();
        if (sentAt == null || Duration.between(sentAt, now).abs().compareTo(properties.timestampTolerance()) > 0) {
            throw new DomainException("stale_timestamp", "The delivery's timestamp is more than "
                    + properties.timestampTolerance().toMinutes() + " minutes away from the server's time.",
                    HttpStatus.UNAUTHORIZED);
        }
        eventId = eventId.strip();
        topic = topic.strip().toLowerCase(Locale.ROOT);
        if (eventId.length() > MAX_EVENT_ID || topic.length() > MAX_TOPIC) {
            throw new DomainException("invalid_webhook", "The event id or topic is too long.", HttpStatus.BAD_REQUEST);
        }
        authenticated.run();
        // 3. only now parse
        JsonNode payload;
        try {
            payload = json.readTree(body);
        } catch (JacksonException e) {
            payload = null;
        }
        if (payload == null || !payload.isObject()) {
            throw new DomainException("invalid_payload", "The delivery's body is not a JSON object.",
                    HttpStatus.BAD_REQUEST);
        }
        String payloadJson = json.writeValueAsString(payload);
        UUID inboxId = Ids.newId();
        Optional<UUID> inserted = jdbc.sql("""
                        insert into webhook_inbox (id, tenant_id, connector_id, provider_event_id, topic, received_at,
                                                   signature_ok, payload, status)
                        values (:id, :tenantId, :connectorId, :eventId, :topic, :receivedAt, true,
                                cast(:payload as jsonb), 'RECEIVED')
                        on conflict (tenant_id, connector_id, provider_event_id) do nothing
                        returning id
                        """)
                .param("id", inboxId)
                .param("tenantId", tenantId)
                .param("connectorId", connectorId)
                .param("eventId", eventId)
                .param("topic", topic)
                .param("receivedAt", Timestamp.from(now))
                .param("payload", payloadJson)
                .query(UUID.class)
                .optional();
        if (inserted.isPresent()) {
            jobs.enqueueOnce(PROCESS_JOB, "webhook:" + inboxId, Map.of("inboxId", inboxId.toString()));
            return new Receipt(inboxId, "RECEIVED", null);
        }
        UUID original = jdbc.sql("""
                        select id from webhook_inbox
                        where tenant_id = :tenantId and connector_id = :connectorId and provider_event_id = :eventId
                        """)
                .param("tenantId", tenantId)
                .param("connectorId", connectorId)
                .param("eventId", eventId)
                .query(UUID.class)
                .single();
        jdbc.sql("""
                        insert into webhook_inbox (id, tenant_id, connector_id, provider_event_id, topic, received_at,
                                                   signature_ok, payload, status, processed_at, last_error)
                        values (:id, :tenantId, :connectorId, :eventId, :topic, :receivedAt, true,
                                cast(:payload as jsonb), 'DUPLICATE', :receivedAt, :note)
                        """)
                .param("id", inboxId)
                .param("tenantId", tenantId)
                .param("connectorId", connectorId)
                .param("eventId", eventId + "#dup-" + inboxId)
                .param("topic", topic)
                .param("receivedAt", Timestamp.from(now))
                .param("payload", payloadJson)
                .param("note", "Duplicate of " + original)
                .update();
        log.debug("Duplicate delivery of event {} to connector {} recorded as {}", eventId, connector.code(), inboxId);
        return new Receipt(inboxId, "DUPLICATE", original);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public UUID receiveDeferred(UUID tenantId, UUID connectorId, Map<String, String> headers, byte[] body,
            Instant receivedAt) {
        // the month-end seed is built in a clone outside the sandbox pool (r2b 9.1) and only then promoted to SEED
        boolean seedBuild = jdbc.sql("""
                        select kind = 'SEED' or (kind = 'SANDBOX' and pool_state is null) from tenant where id = :id
                        """).param("id", tenantId).query(Boolean.class).optional().orElse(false);
        if (!seedBuild || !tenantId.equals(app.mizan.platform.tenancy.TenantContext.require())) {
            throw new DomainException("not_a_seed", "Deferred deliveries exist only while a seed is built.",
                    HttpStatus.CONFLICT);
        }
        String eventId = headers.getOrDefault(WebhookHeaders.EVENT_ID, Ids.newId().toString()).strip();
        String topic = headers.getOrDefault(WebhookHeaders.TOPIC, "unknown").strip().toLowerCase(Locale.ROOT);
        UUID inboxId = Ids.newId();
        jdbc.sql("""
                        insert into webhook_inbox (id, tenant_id, connector_id, provider_event_id, topic, received_at,
                                                   signature_ok, payload, status, last_error)
                        values (:id, :tenantId, :connectorId, :eventId, :topic, :receivedAt, true,
                                cast(:payload as jsonb), 'FAILED', 'deferred_by_seed')
                        """)
                .param("id", inboxId)
                .param("tenantId", tenantId)
                .param("connectorId", connectorId)
                .param("eventId", eventId)
                .param("topic", topic)
                .param("receivedAt", Timestamp.from(receivedAt))
                .param("payload", json.writeValueAsString(json.readTree(body)))
                .update();
        return inboxId;
    }

    private static Instant parseTimestamp(String value) {
        try {
            return Instant.ofEpochSecond(Long.parseLong(value.strip()));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static Map<String, String> lowerCase(Map<String, String> headers) {
        Map<String, String> result = new java.util.HashMap<>();
        if (headers != null) {
            headers.forEach((name, value) -> {
                if (name != null && value != null) {
                    result.put(name.toLowerCase(Locale.ROOT), value);
                }
            });
        }
        return result;
    }
}
