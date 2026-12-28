package app.mizan.platform.webhooks;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The webhook inbox of the Integrations screen: every delivery, its processing state, and a replay. */
@RestController
@Tag(name = "Webhooks", description = "Signed deliveries from connected providers (store, courier feeds)")
public class WebhookInboxController {

    /**
     * One delivery as stored.
     *
     * @param payload           the delivery as received, with the customer's personal data masked
     *                          ({@link WebhookPayloadMasking}); {@code {"redacted": true}} once redacted
     * @param payloadRedactedAt when the payload was redacted after the retention period
     *                          ({@code app.webhooks.payload-retention}); null while it is kept
     */
    public record InboxEntry(UUID id, UUID connectorId, String connectorCode, String connectorName,
            ConnectorKind connectorKind, String providerEventId, String topic, Instant receivedAt, boolean signatureOk,
            String status, int attempts, String lastError, Instant processedAt, JsonNode payload,
            Instant payloadRedactedAt) {
    }

    private static final String SELECT = """
            select i.id, i.connector_id, c.code, c.name, c.kind, i.provider_event_id, i.topic, i.received_at,
                   i.signature_ok, i.status, i.attempts, i.last_error, i.processed_at, i.payload::text as payload,
                   i.payload_redacted_at
            from webhook_inbox i
            join connector c on c.id = i.connector_id
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final JobQueue jobs;
    private final AuditLog audit;

    WebhookInboxController(JdbcClient jdbc, JsonMapper json, JobQueue jobs, AuditLog audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.jobs = jobs;
        this.audit = audit;
    }

    @GetMapping("/api/webhook-inbox")
    @PreAuthorize("hasAuthority('admin:connectors')")
    @Transactional(readOnly = true)
    @Operation(summary = "List webhook deliveries, newest first (page is zero-based)",
            description = "status: RECEIVED, PROCESSED, FAILED or DUPLICATE.")
    public PageResponse<InboxEntry> list(
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "connectorId", required = false) UUID connectorId,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        StringBuilder where = new StringBuilder("where i.tenant_id = :tenantId");
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", TenantContext.require());
        if (status != null && !status.isBlank()) {
            where.append(" and i.status = :status");
            params.put("status", status.strip().toUpperCase());
        }
        if (connectorId != null) {
            where.append(" and i.connector_id = :connectorId");
            params.put("connectorId", connectorId);
        }
        long total = jdbc.sql("select count(*) from webhook_inbox i " + where).params(params).query(Long.class)
                .single();
        List<InboxEntry> items = jdbc.sql(SELECT + where + " order by i.received_at desc, i.id desc"
                        + " limit :limit offset :offset")
                .params(params)
                .param("limit", size)
                .param("offset", PageResponse.offset(page, size))
                .query(this::entry)
                .list();
        return PageResponse.of(items, page, size, total);
    }

    @PostMapping("/api/webhook-inbox/{id}/replay")
    @PreAuthorize("hasAuthority('admin:connectors')")
    @Transactional
    @Operation(summary = "Process a FAILED or PROCESSED delivery again",
            description = "Processors are idempotent, so a replay of a processed delivery changes nothing twice. 409 "
                    + "webhook_not_replayable for RECEIVED (already queued) and DUPLICATE deliveries; 409 "
                    + "webhook_payload_redacted once the payload was redacted after the retention period.")
    public ResponseEntity<InboxEntry> replay(@PathVariable("id") UUID id) {
        UUID tenantId = TenantContext.require();
        InboxEntry entry = jdbc.sql(SELECT + "where i.tenant_id = :tenantId and i.id = :id for update of i")
                .param("tenantId", tenantId)
                .param("id", id)
                .query(this::entry)
                .optional()
                .orElseThrow(() -> DomainException.notFound("Webhook delivery", id));
        if (!entry.status().equals("FAILED") && !entry.status().equals("PROCESSED")) {
            throw new DomainException("webhook_not_replayable", "Only failed or processed deliveries can be replayed; "
                    + "this one is " + entry.status() + ".", HttpStatus.CONFLICT, Map.of("status", entry.status()));
        }
        if (entry.payloadRedactedAt() != null) {
            throw new DomainException("webhook_payload_redacted", "This delivery's payload was removed after the "
                    + "retention period, so it cannot be replayed. Ask the provider to send it again.",
                    HttpStatus.CONFLICT, Map.of("payloadRedactedAt", entry.payloadRedactedAt().toString()));
        }
        jdbc.sql("""
                        update webhook_inbox set status = 'RECEIVED', last_error = null, processed_at = null
                        where tenant_id = :tenantId and id = :id
                        """)
                .param("tenantId", tenantId)
                .param("id", id)
                .update();
        jobs.enqueueOnce(WebhookIntakeService.PROCESS_JOB, "webhook:" + id, Map.of("inboxId", id.toString()));
        audit.record("webhook.replayed", "webhook_inbox", id.toString(), "Replayed the " + entry.topic()
                + " delivery " + entry.providerEventId() + " of " + entry.connectorName(),
                Map.of("previousStatus", entry.status(), "attempts", entry.attempts()));
        InboxEntry replayed = jdbc.sql(SELECT + "where i.tenant_id = :tenantId and i.id = :id")
                .param("tenantId", tenantId)
                .param("id", id)
                .query(this::entry)
                .single();
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(replayed);
    }

    private InboxEntry entry(ResultSet rs, int n) throws SQLException {
        OffsetDateTime processedAt = rs.getObject("processed_at", OffsetDateTime.class);
        OffsetDateTime redactedAt = rs.getObject("payload_redacted_at", OffsetDateTime.class);
        return new InboxEntry(rs.getObject("id", UUID.class), rs.getObject("connector_id", UUID.class),
                rs.getString("code"), rs.getString("name"), ConnectorKind.valueOf(rs.getString("kind")),
                rs.getString("provider_event_id"), rs.getString("topic"),
                rs.getObject("received_at", OffsetDateTime.class).toInstant(), rs.getBoolean("signature_ok"),
                rs.getString("status"), rs.getInt("attempts"), rs.getString("last_error"),
                processedAt == null ? null : processedAt.toInstant(),
                WebhookPayloadMasking.mask(json.readTree(rs.getString("payload"))),
                redactedAt == null ? null : redactedAt.toInstant());
    }
}
