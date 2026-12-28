package app.mizan.disputes;

import java.time.LocalDate;
import java.util.List;

/**
 * Seed hooks (docs/spec/disputes.md, "Seed hooks"): synchronous entry points for the demo seed and test fixtures, which
 * otherwise would have to drain the job queue. The caller binds the tenant and the entities
 * ({@code EntityScope.runWithAll}); each call runs in its own transactions, exactly like the jobs it stands for.
 */
public interface DisputesSeedApi {

    /** Raises the drafts as {@code disputes.raise-exceptions} would; duplicates (same evidence key) change nothing. */
    int raise(List<ExceptionDraft> drafts);

    /** Runs {@code disputes.detect} as of {@code asOf} for every entity in scope. */
    DetectSummary detect(LocalDate asOf);

    /** What a detect run did. */
    record DetectSummary(int raised, int expired, int writeOffsProposed, int escalated) {
    }
}
