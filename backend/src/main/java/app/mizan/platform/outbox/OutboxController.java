package app.mizan.platform.outbox;

import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The e-mail outbox: what the platform would have sent (simulated delivery), newest first. */
@RestController
@Tag(name = "Outbox", description = "Simulated outgoing e-mail")
public class OutboxController {

    /**
     * A queued or sent e-mail.
     *
     * @param documentId the EMAIL document (download it as .eml with {@code /api/documents/{id}/content})
     * @param status     QUEUED or SENT
     */
    public record OutboxEmail(UUID documentId, UUID entityId, List<String> to, String subject, String status,
            Instant queuedAt, Instant sentAt, List<JsonNode> attachments, String subjectType, UUID subjectId,
            Instant createdAt) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    OutboxController(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @GetMapping("/api/outbox")
    @Transactional(readOnly = true)
    @Operation(summary = "List e-mails in the outbox, newest first (page is zero-based)")
    public PageResponse<OutboxEmail> list(
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        UUID tenantId = TenantContext.require();
        // mail about user accounts (invitations) is for whoever manages users
        boolean accounts = app.mizan.platform.security.SessionUser.current()
                .map(u -> u.hasPermission(app.mizan.platform.security.Permission.ADMIN_USERS)).orElse(false);
        long total = jdbc.sql("select count(*) from document where tenant_id = :tenantId and kind = 'EMAIL'"
                        + " and (:accounts or subject_type is distinct from 'app_user')")
                .param("tenantId", tenantId)
                .param("accounts", accounts)
                .query(Long.class)
                .single();
        List<OutboxEmail> items = jdbc.sql("""
                        select id, entity_id, metadata::text as metadata, subject_type, subject_id, created_at
                        from document
                        where tenant_id = :tenantId and kind = 'EMAIL'
                          and (:accounts or subject_type is distinct from 'app_user')
                        order by created_at desc, id desc
                        limit :limit offset :offset
                        """)
                .param("tenantId", tenantId)
                .param("accounts", accounts)
                .param("limit", size)
                .param("offset", PageResponse.offset(page, size))
                .query((rs, n) -> {
                    JsonNode metadata = json.readTree(rs.getString("metadata"));
                    List<String> to = new ArrayList<>();
                    metadata.path("to").forEach(address -> to.add(address.asString()));
                    List<JsonNode> attachments = new ArrayList<>();
                    metadata.path("attachments").forEach(attachments::add);
                    return new OutboxEmail(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class), to,
                            text(metadata, "subject"), text(metadata, "status"), instant(metadata, "queuedAt"),
                            instant(metadata, "sentAt"), attachments, rs.getString("subject_type"),
                            rs.getObject("subject_id", UUID.class),
                            rs.getObject("created_at", OffsetDateTime.class).toInstant());
                })
                .list();
        return PageResponse.of(items, page, size, total);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }

    private static Instant instant(JsonNode node, String field) {
        String value = text(node, field);
        return value == null ? null : Instant.parse(value);
    }
}
