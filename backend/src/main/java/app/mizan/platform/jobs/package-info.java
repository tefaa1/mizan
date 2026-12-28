/**
 * Background jobs: {@link app.mizan.platform.jobs.JobQueue} enqueues work into a Postgres-backed queue that
 * {@link app.mizan.platform.jobs.JobHandler} beans process, with retries and exponential backoff.
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-jobs}.
 */
@NamedInterface("platform-jobs")
package app.mizan.platform.jobs;

import org.springframework.modulith.NamedInterface;
