package app.mizan.ledger.internal;

import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.ledger.LedgerJobs;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link BusinessEvents} on {@code ledger.business_event} (docs/spec/ledger.md 8.1).
 *
 * <ol>
 *     <li>Refuse an entity outside the scope (the entity policy's WITH CHECK would refuse it too, less politely).</li>
 *     <li>Take the tenant's post-events lock in shared mode, so the posting drain (exclusive) cannot be between its last
 *     read and its commit while this transaction is open.</li>
 *     <li>{@code insert ... on conflict (tenant_id, event_key) do nothing returning id}; on conflict, return the stored
 *     event's id when it has the same type and entity, else 409.</li>
 *     <li>{@code enqueueOnce("ledger.post-events", <tenant id>, {})}.</li>
 * </ol>
 */
@Service
class JdbcBusinessEvents implements BusinessEvents {

    private final JdbcClient jdbc;
    private final JobQueue jobs;
    private final JsonMapper json;
    private final AppClock clock;

    JdbcBusinessEvents(JdbcClient jdbc, JobQueue jobs, JsonMapper json, AppClock clock) {
        this.jdbc = jdbc;
        this.jobs = jobs;
        this.json = json;
        this.clock = clock;
    }

    @Override
    @Transactional
    public UUID submit(BusinessEventDraft draft) {
        UUID tenantId = TenantContext.require();
        if (!EntityScope.contains(draft.entityId())) {
            throw DomainException.forbidden("entity_out_of_scope",
                    "The legal entity of the business event is not in the current scope.");
        }
        String payload = payloadJson(draft.payload());

        jdbc.sql("select 1 from pg_advisory_xact_lock_shared(hashtextextended(:name, 0))")
                .param("name", LedgerJobs.postEventsLockName(tenantId))
                .query(Integer.class)
                .single();

        Optional<UUID> inserted = jdbc.sql("""
                        insert into ledger.business_event (id, tenant_id, entity_id, event_type, event_key,
                                                           document_date, source_module, source_type, source_id,
                                                           payload, created_at)
                        values (:id, :tenantId, :entityId, :eventType, :eventKey, :documentDate, :sourceModule,
                                :sourceType, :sourceId, cast(:payload as jsonb), :createdAt)
                        on conflict (tenant_id, event_key) do nothing
                        returning id
                        """)
                .param("id", Ids.newId())
                .param("tenantId", tenantId)
                .param("entityId", draft.entityId())
                .param("eventType", draft.eventType())
                .param("eventKey", draft.eventKey())
                .param("documentDate", draft.documentDate())
                .param("sourceModule", draft.sourceModule())
                .param("sourceType", draft.sourceType())
                .param("sourceId", draft.sourceId())
                .param("payload", payload)
                .param("createdAt", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .query(UUID.class)
                .optional();
        UUID eventId = inserted.orElseGet(() -> existingEvent(tenantId, draft));

        jobs.enqueueOnce(LedgerJobs.POST_EVENTS, tenantId.toString(), Map.of());
        return eventId;
    }

    /** The stored event with the draft's key; it must be of the same type and entity (else the key is misused). */
    private UUID existingEvent(UUID tenantId, BusinessEventDraft draft) {
        record Stored(UUID id, UUID entityId, String eventType) {
        }
        Optional<Stored> stored = jdbc.sql("""
                        select id, entity_id, event_type
                        from ledger.business_event
                        where tenant_id = :tenantId and event_key = :eventKey
                        """)
                .param("tenantId", tenantId)
                .param("eventKey", draft.eventKey())
                .query((rs, n) -> new Stored(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                        rs.getString("event_type")))
                .optional();
        // invisible (another entity outside the scope) or different: the key is already taken by another event
        return stored.filter(s -> s.entityId().equals(draft.entityId()) && s.eventType().equals(draft.eventType()))
                .map(Stored::id)
                .orElseThrow(() -> new DomainException("business_event_key_conflict",
                        "The event key " + draft.eventKey() + " already belongs to another business event.",
                        HttpStatus.CONFLICT, Map.of("eventKey", draft.eventKey())));
    }

    private String payloadJson(Object payload) {
        JsonNode node = payload == null ? json.createObjectNode() : json.valueToTree(payload);
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("A business event payload must serialize to a JSON object");
        }
        return json.writeValueAsString(node);
    }
}
