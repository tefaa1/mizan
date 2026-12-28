package app.mizan.platform.jobs;

import java.time.Duration;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * Executes one kind of background job. Implementations are Spring beans; the runner routes each job to the handler
 * whose {@link #type()} matches.
 *
 * <p>{@link #handle} runs in its own transaction, with the job's tenant and all of its legal entities bound
 * ({@code EntityScope.runWithAll}, principal kind {@code system}; system jobs run
 * without a tenant). Returning normally commits the handler's work together with the job's DONE state; throwing rolls
 * the work back and schedules a retry with exponential backoff, until the job's attempts are used up and it becomes
 * DEAD. Delivery is at-least-once, so handlers should be idempotent, and should finish well within their
 * {@link #lease()} ({@code app.jobs.stale-after}, 5 minutes, unless the handler says otherwise).
 */
public interface JobHandler {

    /** The job type this handler executes, e.g. {@code sandbox.purge}. */
    String type();

    void handle(JsonNode payload) throws Exception;

    /** How long an attempt may take before the job counts as abandoned; empty = {@code app.jobs.stale-after}. */
    default Optional<Duration> lease() {
        return Optional.empty();
    }
}
