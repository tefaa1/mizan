package app.mizan.platform.demo;

import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.jobs.JobProperties;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The warm pool of sandboxes (SPEC 3.5). The pool worker ({@link #maintain}, run by the job
 * {@code platform.sandbox-pool}) clones the seed into WARM sandboxes as {@code mizan_cloner}; a demo login only claims
 * one ({@code platform_claim_sandbox}, SKIP LOCKED), so request threads never clone. A login that finds the pool empty
 * asks for a refill and waits up to {@code app.demo.pool.claim-timeout}, then answers 503 {@code demo_warming_up} with
 * Retry-After.
 *
 * <p>The refill runs as the pool job when the job runner is on; otherwise (tests, a dev run without the runner) on this
 * pool's own worker thread, never on the request thread.
 */
@Component
@ConditionalOnDemoMode
class SandboxPool implements DisposableBean {

    static final String POOL_JOB = "platform.sandbox-pool";
    static final long RETRY_AFTER_SECONDS = 5;

    private static final Logger log = LoggerFactory.getLogger(SandboxPool.class);
    private static final Duration POLL = Duration.ofMillis(100);

    private final JdbcClient jdbc;
    private final SandboxCloner cloner;
    private final Sandboxes sandboxes;
    private final SandboxReaper reaper;
    private final DemoDirectory directory;
    private final JobQueue jobs;
    private final ObjectProvider<SeedTemplateBuilder> seedBuilders;
    private final DemoProperties properties;
    private final boolean jobRunnerEnabled;
    private final ReentrantLock maintaining = new ReentrantLock();
    private final AtomicBoolean refillQueued = new AtomicBoolean();
    private final AtomicBoolean warmRetiredOnStart = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofPlatform()
            .name("sandbox-pool")
            .daemon(true)
            .factory());
    private volatile String seedName;

    SandboxPool(JdbcClient jdbc, SandboxCloner cloner, Sandboxes sandboxes, SandboxReaper reaper,
            DemoDirectory directory, JobQueue jobs, ObjectProvider<SeedTemplateBuilder> seedBuilders,
            DemoProperties properties, JobProperties jobProperties) {
        this.jdbc = jdbc;
        this.cloner = cloner;
        this.sandboxes = sandboxes;
        this.reaper = reaper;
        this.directory = directory;
        this.jobs = jobs;
        this.seedBuilders = seedBuilders;
        this.properties = properties;
        this.jobRunnerEnabled = jobProperties.enabled();
    }

    /**
     * Claims a WARM sandbox in which {@code persona} can sign in, waiting for the pool worker when there is none.
     * Never clones on the calling thread. While the seed is being built nothing is handed out: WARM sandboxes left from
     * before may be clones of an outdated seed.
     *
     * @throws DomainException 503 {@code demo_warming_up} (with {@code retryAfterSeconds}) when no sandbox became
     *                         available in time, or at once while the seed is still being built
     */
    /** The scenario of the default seed (r2b 2.4). */
    static final String DEFAULT_SCENARIO = "going-live";

    /**
     * r2b 6.6: a sandbox of another scenario's SEED tenant (e.g. {@code month-end}), cloned on the calling thread (the
     * pool keeps warm sandboxes of the default seed only) and claimed at once. 404 {@code unknown_scenario}.
     */
    UUID claimScenario(String persona, String scenario) {
        UUID seed = jdbc.sql("select id from tenant where kind = 'SEED' and scenario = :s order by created_at limit 1")
                .param("s", scenario).query(UUID.class).optional()
                .orElseThrow(() -> new DomainException("unknown_scenario", "There is no demo scenario " + scenario + ".",
                        org.springframework.http.HttpStatus.NOT_FOUND));
        UUID sandboxId = Ids.newId();
        cloner.addWarmSandbox(seed, sandboxId, "Sandbox of the " + scenario + " scenario");
        return jdbc.sql("select platform_claim_sandbox(:persona, :scenario)")
                .param("persona", persona).param("scenario", scenario).query(UUID.class).optional()
                .orElseThrow(SandboxPool::warmingUp);
    }

    UUID claim(String persona) {
        if (!seedReady()) {
            throw warmingUp();
        }
        Optional<UUID> claimed = tryClaim(persona);
        if (claimed.isPresent()) {
            requestRefill();
            return claimed.get();
        }
        requestRefill();
        Instant deadline = Instant.now().plus(properties.pool().claimTimeout());
        while (Instant.now().isBefore(deadline)) {
            sleep(POLL);
            claimed = tryClaim(persona);
            if (claimed.isPresent()) {
                requestRefill();
                return claimed.get();
            }
        }
        log.info("No warm sandbox for persona {} within {}", persona, properties.pool().claimTimeout());
        throw warmingUp();
    }

    /**
     * One pool pass, as the pool worker: deletes RETIRED sandboxes (and, on the instance's first pass with a ready seed,
     * every WARM one, cloned before this instance started and possibly from an outdated seed), clones WARM sandboxes up to
     * {@code warm-size}, and enforces the sandbox cap. Nothing is cloned while the seed is not ready. Serialized within
     * the instance and, through a Postgres advisory lock (SPEC 2.10), across instances: concurrent calls wait.
     *
     * @return the number of sandboxes cloned
     */
    int maintain() {
        maintaining.lock();
        try {
            return cloner.underPoolLock(this::pass);
        } finally {
            maintaining.unlock();
        }
    }

    private int pass() {
        boolean seedReady = seedReady();
        if (seedReady && warmRetiredOnStart.compareAndSet(false, true)) {
            List<UUID> stale = cloner.retireWarm();
            if (!stale.isEmpty()) {
                log.info("Sandbox pool: retired {} warm sandbox(es) cloned before this instance started", stale.size());
            }
        }
        for (UUID retired : cloner.sandboxes("RETIRED")) {
            sandboxes.deleteQuietly(retired);
        }
        if (!seedReady) {
            return 0;
        }
        int warm = cloner.sandboxes("WARM").size();
        int cloned = 0;
        for (int i = warm; i < properties.pool().warmSize(); i++) {
            addWarmSandbox();
            cloned++;
        }
        reaper.enforceCap();
        if (cloned > 0) {
            log.info("Sandbox pool: cloned {} warm sandbox(es), {} were warm", cloned, warm);
        }
        return cloned;
    }

    /** Asks for a pool pass soon, without waiting for it (at most one queued at a time). */
    void requestRefill() {
        if (jobRunnerEnabled && properties.pool().enabled()) {
            try {
                jobs.enqueueOnce(POOL_JOB, "sandbox-pool", Map.of());
            } catch (DataAccessException e) {
                log.warn("Could not queue a sandbox pool run", e);
            }
            return;
        }
        if (refillQueued.compareAndSet(false, true)) {
            worker.execute(() -> {
                refillQueued.set(false);
                try {
                    maintain();
                } catch (RuntimeException e) {
                    log.warn("Sandbox pool run failed; the next login retries", e);
                }
            });
        }
    }

    /** The number of WARM sandboxes. */
    int warmCount() {
        Integer warm = jdbc.sql("select count(*) from tenant where kind = 'SANDBOX' and pool_state = 'WARM'")
                .query(Integer.class)
                .single();
        return warm == null ? 0 : warm;
    }

    /** True when every {@link SeedTemplateBuilder} reports ready (no builder: ready). */
    boolean seedReady() {
        return seedBuilders.orderedStream().allMatch(SeedTemplateBuilder::isReady);
    }

    /** True when a login can be served without waiting for the job runner (readiness). */
    boolean ready() {
        if (!seedReady()) {
            return false;
        }
        return !jobRunnerEnabled || !properties.pool().enabled() || warmCount() > 0;
    }

    private Optional<UUID> tryClaim(String persona) {
        return jdbc.sql("select platform_claim_sandbox(:persona)")
                .param("persona", persona)
                .query(UUID.class)
                .optional();
    }

    private void addWarmSandbox() {
        UUID sandboxId = Ids.newId();
        cloner.addWarmSandbox(properties.seedTenantId(), sandboxId, "Sandbox of " + seedName());
        log.debug("Sandbox pool: cloned warm sandbox {}", sandboxId);
    }

    private String seedName() {
        String name = seedName;
        if (name == null) {
            name = directory.tenant(properties.seedTenantId())
                    .map(DemoDirectory.TenantRecord::name)
                    .orElseThrow(() -> new IllegalStateException("Seed tenant " + properties.seedTenantId()
                            + " is missing"));
            seedName = name;
        }
        return name;
    }

    static DomainException warmingUp() {
        return new DomainException("demo_warming_up", "The demo is warming up a fresh company for you. Try again in a "
                + "few seconds.", HttpStatus.SERVICE_UNAVAILABLE, Map.of(Problems.RETRY_AFTER_SECONDS,
                RETRY_AFTER_SECONDS));
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw warmingUp();
        }
    }

    @Override
    public void destroy() {
        worker.shutdownNow();
    }
}
