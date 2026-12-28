package app.mizan.ai.trace;

import app.mizan.ai.AiTraceKind;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.ai.TraceSink;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Writes trace rows, each in its own transaction, and announces them on {@code ai-trace} after commit. */
@Component
@ConditionalOnAiEnabled
public class JdbcTraceSink implements TraceSink {

    /**
     * The SSE message: that a run has a new event, not what it says. The topic reaches every {@code ai:read} user of the
     * tenant, whatever their entities; the event itself is read through {@code GET /api/ai/calls} and row security.
     */
    public record TraceMessage(UUID correlationId, int seq, String kind) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate own;
    private final JsonMapper json;
    private final EventHub events;
    private final AppClock clock;

    JdbcTraceSink(JdbcClient jdbc, PlatformTransactionManager transactions, JsonMapper json, EventHub events,
            AppClock clock) {
        this.jdbc = jdbc;
        this.own = new TransactionTemplate(transactions);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.json = json;
        this.events = events;
        this.clock = clock;
    }

    @Override
    public void emit(UUID correlationId, AiTraceKind kind, String actor, Map<String, Object> payload) {
        Map<String, Object> body = new LinkedHashMap<>(payload);
        Object entity = body.remove("entityId");
        write(correlationId, entity == null ? null : UUID.fromString(entity.toString()), null, kind, actor, body);
    }

    /** The gateway's own events: they know their entity and, after the model answered, their call. */
    public void write(UUID correlationId, UUID entityId, UUID callId, AiTraceKind kind, String actor,
            Map<String, Object> payload) {
        UUID tenantId = TenantContext.require();
        Instant at = clock.instant();
        own.executeWithoutResult(status -> {
            jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:correlation, 0))")
                    .param("correlation", correlationId.toString()).query(rs -> { });
            int seq = jdbc.sql("""
                            insert into ai.ai_trace_event (id, tenant_id, entity_id, correlation_id, call_id, seq, at,
                                                           kind, actor, payload)
                            select :id, :tenant,
                                   coalesce(cast(:entity as uuid),
                                            (select e.entity_id from ai.ai_trace_event e
                                             where e.correlation_id = :correlation and e.entity_id is not null limit 1)),
                                   :correlation, cast(:call as uuid),
                                   coalesce((select max(e.seq) from ai.ai_trace_event e
                                             where e.correlation_id = :correlation), 0) + 1,
                                   :at, :kind, :actor, cast(:payload as jsonb)
                            returning seq
                            """)
                    .param("id", Ids.newId()).param("tenant", tenantId).param("entity", entityId)
                    .param("correlation", correlationId).param("call", callId).param("at", Timestamp.from(at))
                    .param("kind", kind.name()).param("actor", actor).param("payload", json.writeValueAsString(payload))
                    .query(Integer.class).single();
            events.publish(tenantId, "ai-trace", "ai.trace",
                    new TraceMessage(correlationId, seq, kind.name()));
        });
    }

    @Override
    public boolean turnStarted(UUID correlationId) {
        return jdbc.sql("""
                        select exists (select 1 from ai.ai_trace_event
                                       where correlation_id = :correlation and kind = 'MODEL_TURN_STARTED')
                        """).param("correlation", correlationId).query(Boolean.class).single();
    }
}
