package app.mizan.platform.jobs;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Enqueues background jobs into {@code work_item}. The row is written in the caller's transaction (a transactional
 * outbox: if the business change rolls back, the job disappears with it) and belongs to the tenant bound in
 * {@code TenantContext} (none for system jobs). {@code runAt} is wall-clock time ({@code null} = now), not the
 * business date. Job types are {@code module.verb} ({@code intake.process-file}); payloads are JSON objects (records
 * or maps). Handlers run with the job's tenant and all of its entities bound ({@code EntityScope.runWithAll}).
 */
public interface JobQueue {

    int DEFAULT_MAX_ATTEMPTS = 8;

    /** Enqueues a job due now. Returns the job id. */
    default UUID enqueue(String type, Object payload) {
        return enqueue(type, payload, null, DEFAULT_MAX_ATTEMPTS);
    }

    /** Enqueues a job due at {@code runAt} (null = now) with the default number of attempts. */
    default UUID enqueue(String type, Object payload, Instant runAt) {
        return enqueue(type, payload, runAt, DEFAULT_MAX_ATTEMPTS);
    }

    /** Enqueues a job; the payload is serialized as JSON (null = {}). Returns the job id. */
    UUID enqueue(String type, Object payload, Instant runAt, int maxAttempts);

    /**
     * Enqueues a job due now unless a job of the same type and {@code dedupeKey} is already READY or RUNNING for the
     * current tenant, in which case nothing happens. Use it for "wake up and drain" jobs
     * ({@code ledger.post-events} per tenant, {@code ledger.number-journals} per entity).
     *
     * <p>A RUNNING job also suppresses the enqueue, so a drain handler must loop until it finds no more work (or
     * enqueue itself again at the end) to pick up work that arrived while it ran.
     *
     * @return the new job's id, or empty when an identical job was pending
     */
    Optional<UUID> enqueueOnce(String type, String dedupeKey, Object payload);

    /** Whether a job of this type whose {@code dedupeKey} starts with the prefix is READY or RUNNING for the tenant. */
    boolean hasPending(String type, String dedupeKeyPrefix);
}
