package app.mizan.disputes;

import java.time.LocalDate;
import java.util.Objects;

/**
 * Payload of the job {@value DisputesJobs#DETECT}: run every detector of the job's tenant as of {@code asOf}. The
 * detectors are date-idempotent (running twice for one date changes nothing the second time), so a clock advance of
 * several business days runs them once, for the new date.
 *
 * @param asOf the business date to detect as of (the tenant's {@code AppClock.today()} when enqueued)
 */
public record Detect(LocalDate asOf) {

    public Detect {
        Objects.requireNonNull(asOf, "asOf");
    }

    /** The {@code enqueueOnce} deduplication key: one pending detection per tenant and date. */
    public String dedupeKey() {
        return "detect:" + asOf;
    }
}
