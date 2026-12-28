package app.mizan.platform.jobs;

import app.mizan.platform.jobs.JobStore.ClaimedJob;
import app.mizan.platform.jobs.JobStore.FailureOutcome;
import app.mizan.platform.jobs.JobStore.StaleJob;
import app.mizan.platform.audit.Correlation;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.PrincipalKind;
import app.mizan.platform.tenancy.TenantContext;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.SmartLifecycle;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Polls the {@code work_item} table and executes due jobs with their {@link JobHandler}s.
 *
 * <p>The poller claims at most as many jobs as there are free execution slots ({@code concurrency}, at most
 * {@code batchSize} per poll) with {@code FOR UPDATE SKIP LOCKED}, so any number of runners (threads, processes,
 * machines) share the queue without claiming a job twice. Each job runs on its own virtual thread, inside
 * {@link EntityScope#runWithAll} for its tenant (with {@link TenantContext}) and inside one transaction that also marks the job DONE, so a handler's
 * work and the job's completion commit together. Failures are retried with exponential backoff and jitter
 * ({@link JobBackoff}) until {@code max_attempts}, then the job is DEAD. Jobs whose worker died are re-queued once
 * their lease ({@code staleAfter}) expires. Every claim carries its own lease token: completing or failing an attempt
 * must present it, so an attempt whose lease expired never commits, even if this same runner has re-claimed the job
 * meanwhile. A runner only claims job types it has a handler for.
 *
 * <p>Stopping is graceful: the poller stops claiming and running jobs get {@code shutdownTimeout} to finish.
 */
public class JobRunner implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(JobRunner.class);
    private static final String MDC_JOB = "job";
    private static final Duration STALE_CHECK_INTERVAL = Duration.ofSeconds(30);
    private static final Duration PURGE_INTERVAL = Duration.ofMinutes(10);

    private final JobStore store;
    private final TransactionOperations transactions;
    private final Supplier<? extends Collection<JobHandler>> handlerSource;
    private final JobProperties properties;
    private final JsonMapper json;
    private final String workerId;
    private final JobBackoff backoff;
    private final Semaphore slots;
    private final Semaphore wakeUps = new Semaphore(0);
    private final ThreadFactory jobThreads;
    private final Object lifecycleMonitor = new Object();

    private volatile Map<String, JobHandler> handlers;
    private volatile boolean running;
    private Thread poller;

    /**
     * @param handlerSource resolved on first use rather than at construction, so handlers may depend on
     *                      {@link JobQueue} (to enqueue follow-up jobs) without a bean cycle
     */
    JobRunner(JobStore store, TransactionOperations transactions, Supplier<? extends Collection<JobHandler>> handlerSource,
            JobProperties properties, JsonMapper json, String workerId) {
        this.store = store;
        this.transactions = transactions;
        this.handlerSource = handlerSource;
        this.properties = properties;
        this.json = json;
        this.workerId = workerId;
        this.backoff = new JobBackoff(properties.backoffBase(), properties.backoffMax());
        this.slots = new Semaphore(properties.concurrency());
        this.jobThreads = Thread.ofVirtual().name("job-" + workerId + "-", 0).factory();
    }

    public String workerId() {
        return workerId;
    }

    /** Job types this runner claims. */
    public Set<String> handledTypes() {
        return handlers().keySet();
    }

    /** Polls right away instead of waiting for the poll interval, e.g. after a due job was enqueued. */
    public void wakeUp() {
        if (wakeUps.availablePermits() == 0) {
            wakeUps.release();
        }
    }

    // --- lifecycle --------------------------------------------------------------------------------------------------

    @Override
    public void start() {
        synchronized (lifecycleMonitor) {
            if (running) {
                return;
            }
            handlers();
            running = true;
            poller = Thread.ofVirtual().name("job-poller-" + workerId).start(this::pollLoop);
            log.info("Job runner {} started: types {}, concurrency {}, poll every {} ms", workerId, handledTypes(),
                    properties.concurrency(), properties.pollInterval().toMillis());
        }
    }

    @Override
    public void stop(Runnable callback) {
        Thread stoppingPoller;
        synchronized (lifecycleMonitor) {
            if (!running) {
                callback.run();
                return;
            }
            running = false;
            stoppingPoller = poller;
        }
        wakeUp();
        Thread.ofVirtual().name("job-runner-stop-" + workerId).start(() -> {
            try {
                awaitIdle(stoppingPoller);
            } finally {
                callback.run();
            }
        });
    }

    @Override
    public void stop() {
        CountDownLatch stopped = new CountDownLatch(1);
        stop(stopped::countDown);
        try {
            stopped.await(properties.shutdownTimeout().toMillis() + 1000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return properties.enabled();
    }

    private void awaitIdle(Thread stoppingPoller) {
        long deadline = System.nanoTime() + properties.shutdownTimeout().toNanos();
        try {
            if (stoppingPoller != null) {
                stoppingPoller.join(properties.shutdownTimeout());
            }
            long remaining = Math.max(0, deadline - System.nanoTime());
            if (slots.tryAcquire(properties.concurrency(), remaining, TimeUnit.NANOSECONDS)) {
                slots.release(properties.concurrency());
                log.info("Job runner {} stopped", workerId);
            } else {
                log.warn("Job runner {} stopped while jobs were still running; they are re-queued when their lease "
                        + "expires", workerId);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // --- polling ----------------------------------------------------------------------------------------------------

    private void pollLoop() {
        long nextStaleCheck = System.nanoTime();
        long nextPurge = System.nanoTime();
        while (running) {
            try {
                long now = System.nanoTime();
                if (now - nextStaleCheck >= 0) {
                    recoverStale();
                    nextStaleCheck = now + STALE_CHECK_INTERVAL.toNanos();
                }
                if (now - nextPurge >= 0) {
                    purgeDone();
                    nextPurge = now + PURGE_INTERVAL.toNanos();
                }
                if (!claimAndDispatch()) {
                    awaitWakeUp(properties.pollInterval());
                }
            } catch (RuntimeException e) {
                log.warn("Job runner {} could not poll the queue; retrying", workerId, e);
                awaitWakeUp(properties.pollInterval());
            }
        }
    }

    /** Claims due jobs for the free slots and starts them. True when the queue probably has more due jobs. */
    private boolean claimAndDispatch() {
        int free = slots.availablePermits();
        if (free == 0) {
            return false;
        }
        int limit = Math.min(free, properties.batchSize());
        List<ClaimedJob> jobs = store.claim(workerId, limit, handledTypes());
        for (ClaimedJob job : jobs) {
            slots.acquireUninterruptibly();
            jobThreads.newThread(() -> {
                try {
                    execute(job);
                } finally {
                    slots.release();
                    wakeUp();
                }
            }).start();
        }
        return jobs.size() == limit;
    }

    private void awaitWakeUp(Duration timeout) {
        try {
            if (wakeUps.tryAcquire(timeout.toNanos(), TimeUnit.NANOSECONDS)) {
                wakeUps.drainPermits();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    /** Claims and executes due jobs on the calling thread, one by one. For tests and maintenance tasks. */
    int runDue() {
        List<ClaimedJob> jobs = store.claim(workerId, properties.batchSize(), handledTypes());
        jobs.forEach(this::execute);
        return jobs.size();
    }

    int recoverStale() {
        Map<String, Duration> leases = new HashMap<>();
        handlers().forEach((type, handler) -> handler.lease().ifPresent(lease -> leases.put(type, lease)));
        List<StaleJob> recovered = store.recoverStale(properties.staleAfter(), leases);
        for (StaleJob job : recovered) {
            log.warn("Re-queued job {} ({}): worker {} did not finish it within {}", job.id(), job.type(),
                    job.lockedBy(), leases.getOrDefault(job.type(), properties.staleAfter()));
        }
        return recovered.size();
    }

    private void purgeDone() {
        int purged = store.purgeDone(properties.retention());
        if (purged > 0) {
            log.info("Deleted {} finished job(s) older than {}", purged, properties.retention());
        }
    }

    // --- execution --------------------------------------------------------------------------------------------------

    /**
     * Runs one claimed job. A job of a tenant runs (and logs) with that tenant and all of its legal entities bound as
     * the {@code system} principal ({@link EntityScope#runWithAll}), so RLS applies to its work.
     */
    void execute(ClaimedJob job) {
        if (job.tenantId() == null) {
            attempt(job);
            return;
        }
        List<UUID> entities;
        try {
            entities = EntityScope.allOf(job.tenantId());
        } catch (RuntimeException e) {
            recordFailure(job, e);
            return;
        }
        EntityScope.runAs(job.tenantId(), PrincipalKind.SYSTEM, entities, () -> attempt(job));
    }

    private void attempt(ClaimedJob job) {
        String previousMdc = MDC.get(MDC_JOB);
        String previousCorrelation = MDC.get(Correlation.MDC_KEY);
        MDC.put(MDC_JOB, job.type() + "/" + job.id());
        // audit events written by the job carry the work item id as their correlation id
        MDC.put(Correlation.MDC_KEY, job.id().toString());
        try {
            JobHandler handler = handlers().get(job.type());
            if (handler == null) {
                throw new IllegalStateException("No handler for job type " + job.type());
            }
            JsonNode payload = json.readTree(job.payload());
            // The handler's work and the DONE mark commit together, or not at all.
            transactions.executeWithoutResult(status -> {
                invoke(handler, payload);
                if (!store.markDone(job.id(), job.leaseId())) {
                    throw new LeaseLostException(job.id());
                }
            });
            log.debug("Job {} ({}) done", job.id(), job.type());
        } catch (LeaseLostException e) {
            log.warn("Job {} ({}) lost its lease while running; its work was rolled back and it runs again later",
                    job.id(), job.type());
        } catch (Throwable failure) {
            Throwable cause = failure instanceof HandlerFailure wrapped ? wrapped.getCause() : failure;
            recordFailure(job, cause);
            if (cause instanceof VirtualMachineError fatal) {
                throw fatal;
            }
        } finally {
            restoreMdc(MDC_JOB, previousMdc);
            restoreMdc(Correlation.MDC_KEY, previousCorrelation);
        }
    }

    private static void restoreMdc(String key, String previous) {
        if (previous == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, previous);
        }
    }

    private static void invoke(JobHandler handler, JsonNode payload) {
        try {
            handler.handle(payload);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Exception e) {
            throw new HandlerFailure(e);
        }
    }

    /**
     * Records a failed attempt. The full exception goes to the server log under a fresh error id; {@code last_error},
     * which the tenant's admins see on the jobs page, gets only the exception type and that id. Exception messages can
     * carry SQL, hosts, URLs with credentials or other customers' data, so they never leave the server log (the same
     * rule as for unexpected API errors, see {@code ProblemDetailsAdvice}).
     */
    private void recordFailure(ClaimedJob job, Throwable cause) {
        int attempt = job.attempts() + 1;
        Duration delay = backoff.delayAfter(attempt);
        String errorId = UUID.randomUUID().toString();
        try {
            Optional<FailureOutcome> outcome = store.markFailed(job.id(), job.leaseId(), publicError(cause, errorId),
                    delay);
            if (outcome.isEmpty()) {
                log.warn("Job {} ({}) failed after losing its lease [error {}]", job.id(), job.type(), errorId, cause);
            } else if (outcome.get().status() == JobStatus.DEAD) {
                log.error("Job {} ({}) is DEAD after {} attempts [error {}]", job.id(), job.type(),
                        outcome.get().attempts(), errorId, cause);
            } else {
                log.warn("Job {} ({}) failed, attempt {} of {}; retrying in {} ms [error {}]", job.id(), job.type(),
                        attempt, job.maxAttempts(), delay.toMillis(), errorId, cause);
            }
        } catch (RuntimeException e) {
            log.error("Could not record the failure of job {} ({}) [error {}]; it is retried when its lease expires",
                    job.id(), job.type(), errorId, cause);
            log.error("Recording the failure of job {} failed with", job.id(), e);
        }
    }

    /** What the jobs page shows for a failed attempt: the exception type and the error id of the logged details. */
    static String publicError(Throwable cause, String errorId) {
        String type = cause.getClass().getSimpleName();
        if (type.isEmpty()) {
            type = cause.getClass().getName();
        }
        return type + " (error " + errorId + "; details in the server log)";
    }

    private Map<String, JobHandler> handlers() {
        Map<String, JobHandler> resolved = handlers;
        if (resolved == null) {
            synchronized (lifecycleMonitor) {
                if (handlers == null) {
                    handlers = handlerSource.get().stream()
                            .collect(Collectors.toUnmodifiableMap(JobHandler::type, Function.identity(), (a, b) -> {
                                throw new IllegalStateException("Two job handlers for type " + a.type() + ": "
                                        + a.getClass().getName() + " and " + b.getClass().getName());
                            }));
                }
                resolved = handlers;
            }
        }
        return resolved;
    }

    /** Carries a checked exception of a handler through the transaction callback. */
    private static final class HandlerFailure extends RuntimeException {
        HandlerFailure(Exception cause) {
            super(cause);
        }
    }

    /** The job was re-queued by someone else while it ran (lease expired); its work must not commit. */
    private static final class LeaseLostException extends RuntimeException {
        LeaseLostException(UUID jobId) {
            super("Lost the lease of job " + jobId);
        }
    }
}
