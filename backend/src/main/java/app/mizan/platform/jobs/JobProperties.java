package app.mizan.platform.jobs;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Job runner settings ({@code app.jobs.*}).
 *
 * @param enabled         start the background runner (off in tests unless a test enables it)
 * @param pollInterval    idle wait between polls when the queue is empty
 * @param batchSize       maximum jobs claimed per poll
 * @param concurrency     maximum jobs executing at the same time in this process
 * @param staleAfter      a RUNNING job whose lease is older than this is re-queued (its worker is presumed dead)
 * @param backoffBase     retry delay after the first failure; doubles with each attempt
 * @param backoffMax      upper bound of the retry delay
 * @param retention       DONE jobs older than this are deleted
 * @param shutdownTimeout how long a graceful shutdown waits for running jobs
 */
@ConfigurationProperties("app.jobs")
public record JobProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("500ms") Duration pollInterval,
        @DefaultValue("10") int batchSize,
        @DefaultValue("8") int concurrency,
        @DefaultValue("5m") Duration staleAfter,
        @DefaultValue("1s") Duration backoffBase,
        @DefaultValue("5m") Duration backoffMax,
        @DefaultValue("7d") Duration retention,
        @DefaultValue("20s") Duration shutdownTimeout) {

    public JobProperties {
        if (batchSize < 1 || concurrency < 1) {
            throw new IllegalArgumentException("app.jobs.batch-size and app.jobs.concurrency must be >= 1");
        }
    }

    public static JobProperties defaults() {
        return new JobProperties(true, Duration.ofMillis(500), 10, 8, Duration.ofMinutes(5), Duration.ofSeconds(1),
                Duration.ofMinutes(5), Duration.ofDays(7), Duration.ofSeconds(20));
    }
}
