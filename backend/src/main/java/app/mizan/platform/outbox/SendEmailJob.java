package app.mizan.platform.outbox;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * {@code platform.send-email {documentId}}: the simulated delivery of a queued e-mail. Marks the EMAIL document SENT
 * (metadata {@code status}, {@code sentAt}) and audits it; nothing leaves the machine. Idempotent: a mail already sent
 * stays as it is.
 */
@Component
class SendEmailJob implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(SendEmailJob.class);

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final AppClock clock;

    SendEmailJob(JdbcClient jdbc, AuditLog audit, AppClock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public String type() {
        return EmailOutbox.SEND_JOB;
    }

    @Override
    public void handle(JsonNode payload) {
        UUID documentId = UUID.fromString(payload.get("documentId").asString());
        record Mail(Optional<UUID> entityId, String fileName, String subject) {
        }
        Optional<Mail> mail = jdbc.sql("""
                        update document
                        set metadata = metadata || jsonb_build_object('status', 'SENT', 'sentAt', cast(:sentAt as text))
                        where tenant_id = :tenantId and id = :id and kind = 'EMAIL'
                          and metadata ->> 'status' is distinct from 'SENT'
                        returning entity_id, file_name, metadata ->> 'subject' as subject
                        """)
                .param("sentAt", clock.instant().toString())
                .param("tenantId", TenantContext.require())
                .param("id", documentId)
                .query((rs, n) -> new Mail(Optional.ofNullable(rs.getObject("entity_id", UUID.class)),
                        rs.getString("file_name"), rs.getString("subject")))
                .optional();
        if (mail.isEmpty()) {
            log.debug("E-mail {} is already sent or gone", documentId);
            return;
        }
        String summary = "Sent the e-mail \"" + mail.get().subject() + "\" (simulated: nothing left the machine)";
        Map<String, Object> data = Map.of("fileName", mail.get().fileName(), "simulated", true);
        if (mail.get().entityId().isPresent()) {
            audit.recordForEntity(mail.get().entityId().get(), "email.sent", "document", documentId.toString(),
                    summary, data);
        } else {
            audit.record("email.sent", "document", documentId.toString(), summary, data);
        }
    }
}
