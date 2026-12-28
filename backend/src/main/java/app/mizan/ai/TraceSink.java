package app.mizan.ai;

import java.util.Map;
import java.util.UUID;

/** Appends trace events; each in its own transaction, published on the SSE topic {@code ai-trace} after commit. */
public interface TraceSink {

    /**
     * @param actor   {@code HUMAN}, {@code RULE}, {@code AI} or {@code SYSTEM}
     * @param payload never a personal value. An optional {@code entityId} member of the first event is not stored in the
     *                payload: it scopes the whole trace to that legal entity (without it the trace is tenant-wide until
     *                the gateway's own events name the entity)
     */
    void emit(UUID correlationId, AiTraceKind kind, String actor, Map<String, Object> payload);

    /**
     * Whether a model turn of this run already started. Events commit on their own, so a job that is delivered again
     * finds what its first attempt began and must not pay for it a second time.
     */
    boolean turnStarted(UUID correlationId);
}
