package app.mizan.disputes;

import java.util.List;
import java.util.Objects;

/**
 * Payload of the job {@value DisputesJobs#RAISE_EXCEPTIONS} (SPEC 4.2), enqueued by settlement and banking in the
 * transaction that detected the exceptions:
 *
 * <pre>{@code jobQueue.enqueue(DisputesJobs.RAISE_EXCEPTIONS, new RaiseExceptions(drafts));}</pre>
 *
 * <p>The handler is idempotent per {@code (entityId, evidenceKey)}, so a retried or duplicated job raises nothing twice.
 * An empty list is allowed: after processing a statement a producer may enqueue one anyway, and disputes then runs its
 * detectors ({@value DisputesJobs#DETECT}) for the business date.
 *
 * @param drafts the exceptions to raise, in any order; at most {@link #MAX_DRAFTS}
 */
public record RaiseExceptions(List<ExceptionDraft> drafts) {

    /** Upper bound per job; producers split larger batches into several jobs. */
    public static final int MAX_DRAFTS = 1000;

    public RaiseExceptions {
        drafts = drafts == null ? List.of() : List.copyOf(drafts);
        drafts.forEach(draft -> Objects.requireNonNull(draft, "drafts must not contain null"));
        if (drafts.size() > MAX_DRAFTS) {
            throw new IllegalArgumentException("at most " + MAX_DRAFTS + " drafts per job, got " + drafts.size());
        }
    }
}
