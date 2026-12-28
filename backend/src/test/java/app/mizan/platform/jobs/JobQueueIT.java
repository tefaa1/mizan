package app.mizan.platform.jobs;

import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.inTenant;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.PrincipalKind;
import app.mizan.platform.tenancy.TenantContext;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Postgres job queue with real runners. Every test uses job types of its own, and its runners only claim those, so
 * tests never pick up each other's jobs. The application's own runner is disabled in tests.
 */
@PlatformDataTest
class JobQueueIT {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JobQueue queue;

    @Autowired
    AuditLog auditLog;

    @Autowired
    MockMvc mvc;

    private final List<JobRunner> runners = new ArrayList<>();
    private String prefix;
    private JobStore store;
    private UUID tenant;
    private UUID admin;

    @BeforeEach
    void setUp() {
        prefix = "test.t" + HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
        store = new JobStore(jdbc, json);
        tenant = createTenant("REAL");
        admin = createUser(tenant, "owner", "Ola Owner");
    }

    @AfterEach
    void stopRunners() {
        runners.forEach(JobRunner::stop);
    }

    @Test
    void enqueueStoresTheJobForTheBoundTenant() throws Exception {
        String type = prefix + ".invoice.remind";
        UUID id = TenantContext.callAs(tenant, () -> queue.enqueue(type, Map.of("invoiceId", "INV-1", "amount", 12.5)));
        Instant later = Instant.now().plus(Duration.ofHours(1));
        UUID scheduled = queue.enqueue(type, null, later);
        UUID limited = queue.enqueue(type, Map.of(), null, 3);

        Map<String, Object> job = row(id);
        assertThat(job).containsEntry("tenant_id", tenant)
                .containsEntry("type", type)
                .containsEntry("status", "READY")
                .containsEntry("attempts", 0)
                .containsEntry("max_attempts", JobQueue.DEFAULT_MAX_ATTEMPTS);
        assertThat(json.readTree(job.get("payload").toString()))
                .isEqualTo(json.readTree("{\"invoiceId\":\"INV-1\",\"amount\":12.5}"));
        assertThat(instant(job, "run_at")).isBefore(Instant.now().plusSeconds(1));

        Map<String, Object> system = row(scheduled);
        assertThat(system.get("tenant_id")).isNull();
        assertThat(system).containsEntry("payload", "{}");
        assertThat(instant(system, "run_at")).isCloseTo(later, within(1, ChronoUnit.MILLIS));
        assertThat(row(limited)).containsEntry("max_attempts", 3);

        assertThatThrownBy(() -> queue.enqueue(" ", Map.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> queue.enqueue(type, Map.of(), null, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aJobEnqueuedInARolledBackTransactionNeverExists() {
        String type = prefix + ".rolled.back";

        inTenant(new TransactionTemplate(transactionManager), tenant, status -> {
            queue.enqueue(type, Map.of());
            status.setRollbackOnly();
            return null;
        });

        assertThat(countOfType(type)).isZero();
    }

    @Test
    void concurrentRunnersProcessEveryJobExactlyOnce() {
        String type = prefix + ".count";
        int jobs = 200;
        ConcurrentHashMap<Integer, AtomicInteger> runs = new ConcurrentHashMap<>();
        JobHandler counting = handler(type, payload -> {
            runs.computeIfAbsent(payload.get("n").asInt(), n -> new AtomicInteger()).incrementAndGet();
            Thread.sleep(ThreadLocalRandom.current().nextInt(3));
        });
        for (int n = 0; n < jobs; n++) {
            store.insert(tenant, type, "{\"n\": " + n + "}", null, 8);
        }

        for (int r = 0; r < 4; r++) {
            runner("runner-" + r, properties(Duration.ofMillis(20), 10, 4, Duration.ofSeconds(1)), counting).start();
        }

        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(100))
                .until(() -> countOfType(type, "DONE") == jobs);
        assertThat(runs).hasSize(jobs);
        assertThat(runs.values()).allSatisfy(count -> assertThat(count.get()).isEqualTo(1));
        assertThat(owner().sql("select count(distinct locked_by) from work_item where type = :type")
                .param("type", type).query(Long.class).single()).isGreaterThanOrEqualTo(2);
        assertThat(owner().sql("select max(attempts) from work_item where type = :type")
                .param("type", type).query(Integer.class).single()).isZero();
    }

    @Test
    void handlersRunAsTheJobsTenantInsideATransaction() throws Exception {
        String type = prefix + ".tenant.check";
        AtomicReference<Optional<UUID>> boundTenant = new AtomicReference<>();
        AtomicBoolean inTransaction = new AtomicBoolean();
        JobRunner runner = runner("tenant-checker", properties(Duration.ofMillis(20), 10, 2, Duration.ofSeconds(1)),
                handler(type, payload -> {
                    boundTenant.set(TenantContext.current());
                    inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
                    // RLS only accepts this insert if the transaction runs as the job's tenant
                    auditLog.record(Actor.system(), "job.ran", "job", payload.get("ref").asString(), "Ran", Map.of());
                }));
        UUID id = TenantContext.callAs(tenant, () -> queue.enqueue(type, Map.of("ref", "R-1")));

        assertThat(runner.runDue()).isEqualTo(1);

        assertThat(boundTenant.get()).contains(tenant);
        assertThat(inTransaction).isTrue();
        assertThat(row(id)).containsEntry("status", "DONE").containsEntry("locked_by", "tenant-checker");
        assertThat(auditCount("job.ran")).isEqualTo(1);
    }

    @Test
    void handlersRunAsTheSystemPrincipalWithAllEntitiesOfTheTenantAndTheJobAsCorrelationId() throws Exception {
        String type = prefix + ".entity.check";
        UUID eg01 = createEntity(tenant, "EG01");
        UUID eg02 = createEntity(tenant, "EG02");
        AtomicReference<List<UUID>> scope = new AtomicReference<>();
        AtomicReference<Optional<PrincipalKind>> principal = new AtomicReference<>();
        JobRunner runner = runner("entity-checker", properties(Duration.ofMillis(20), 10, 2, Duration.ofSeconds(1)),
                handler(type, payload -> {
                    scope.set(EntityScope.current());
                    principal.set(EntityScope.principalKind());
                    // an entity-owned row: the entity_scope policy only accepts it inside the entity scope
                    auditLog.recordForEntity(eg02, Actor.system(), "job.ran", "job", "R-2", "Ran for EG02", Map.of());
                }));
        UUID id = TenantContext.callAs(tenant, () -> queue.enqueue(type, Map.of()));

        assertThat(runner.runDue()).isEqualTo(1);

        assertThat(scope.get()).containsExactly(eg01, eg02);
        assertThat(principal.get()).contains(PrincipalKind.SYSTEM);
        assertThat(row(id)).containsEntry("status", "DONE");
        assertThat(owner().sql("select correlation_id from audit_event where tenant_id = :t and action = 'job.ran'")
                .param("t", tenant).query(UUID.class).single()).isEqualTo(id);
    }

    @Test
    void enqueueOnceSkipsWhileAnIdenticalJobIsReadyOrRunning() throws Exception {
        String type = prefix + ".drain";
        UUID otherTenant = createTenant("REAL");

        Optional<UUID> first = TenantContext.callAs(tenant, () -> queue.enqueueOnce(type, "posting", Map.of("n", 1)));
        Optional<UUID> second = TenantContext.callAs(tenant, () -> queue.enqueueOnce(type, "posting", Map.of("n", 2)));
        Optional<UUID> otherKey = TenantContext.callAs(tenant, () -> queue.enqueueOnce(type, "numbering", Map.of()));
        Optional<UUID> otherTenantsJob = TenantContext.callAs(otherTenant,
                () -> queue.enqueueOnce(type, "posting", Map.of()));

        assertThat(first).isPresent();
        assertThat(second).as("an identical job is READY").isEmpty();
        assertThat(otherKey).isPresent();
        assertThat(otherTenantsJob).as("keys are per tenant").isPresent();
        assertThat(row(first.get())).containsEntry("payload", "{\"n\": 1}");
        assertThat(owner().sql("select dedupe_key from work_item where id = :id").param("id", first.get())
                .query(String.class).single()).isEqualTo(tenant + "|posting");

        owner().sql("update work_item set status = 'RUNNING' where id = :id").param("id", first.get()).update();
        assertThat(TenantContext.callAs(tenant, () -> queue.enqueueOnce(type, "posting", Map.of())))
                .as("an identical job is RUNNING").isEmpty();

        owner().sql("update work_item set status = 'DONE' where id = :id").param("id", first.get()).update();
        assertThat(TenantContext.callAs(tenant, () -> queue.enqueueOnce(type, "posting", Map.of())))
                .as("the previous job is finished").isPresent();
        assertThat(countOfType(type, "READY")).isEqualTo(3);

        inTenant(new TransactionTemplate(transactionManager), tenant, status -> {
            assertThat(queue.enqueueOnce(type, "rolled-back", Map.of())).isPresent();
            status.setRollbackOnly();
            return null;
        });
        assertThat(TenantContext.callAs(tenant, () -> queue.enqueueOnce(type, "rolled-back", Map.of())))
                .as("the rolled-back job never existed").isPresent();
        assertThatThrownBy(() -> queue.enqueueOnce(type, " ", Map.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void failedAttemptsRollBackAndRetryWithExponentialBackoffUntilDead() throws Exception {
        String type = prefix + ".always.fails";
        AtomicInteger invocations = new AtomicInteger();
        JobRunner runner = runner("failing", properties(Duration.ofMillis(20), 10, 2, Duration.ofSeconds(1)),
                handler(type, payload -> {
                    invocations.incrementAndGet();
                    auditLog.record(Actor.system(), "job.partial", "job", "J", "Half done", Map.of());
                    throw new IllegalStateException("carrier API down");
                }));
        UUID id = TenantContext.callAs(tenant, () -> queue.enqueue(type, Map.of(), null, 3));

        assertThat(runner.runDue()).isEqualTo(1);
        Map<String, Object> first = row(id);
        assertThat(first).containsEntry("status", "READY").containsEntry("attempts", 1);
        assertThat(first.get("locked_by")).isNull();
        // the jobs page shows the exception type and an error id; the message stays in the server log
        assertThat(first.get("last_error").toString())
                .matches("IllegalStateException \\(error [0-9a-f-]{36}; details in the server log\\)")
                .doesNotContain("carrier API down");
        assertThat(retryDelaySeconds(id)).isBetween(1.5, 2.0);
        assertThat(auditCount("job.partial")).as("the failed attempt's work is rolled back").isZero();
        assertThat(runner.runDue()).as("not due before its backoff").isZero();

        makeDue(id);
        assertThat(runner.runDue()).isEqualTo(1);
        assertThat(row(id)).containsEntry("status", "READY").containsEntry("attempts", 2);
        assertThat(retryDelaySeconds(id)).isBetween(3.0, 4.0);

        makeDue(id);
        assertThat(runner.runDue()).isEqualTo(1);
        assertThat(row(id)).containsEntry("status", "DEAD").containsEntry("attempts", 3);

        makeDue(id);
        assertThat(runner.runDue()).as("dead jobs are not claimed").isZero();
        assertThat(invocations).hasValue(3);
    }

    @Test
    void aJobThatSucceedsOnRetryEndsDone() throws Exception {
        String type = prefix + ".flaky";
        AtomicInteger invocations = new AtomicInteger();
        JobRunner runner = runner("flaky", properties(Duration.ofMillis(20), 10, 2, Duration.ofMillis(1)),
                handler(type, payload -> {
                    if (invocations.incrementAndGet() == 1) {
                        throw new IOException("timeout talking to the SMS gateway");
                    }
                }));
        UUID id = TenantContext.callAs(tenant, () -> queue.enqueue(type, Map.of()));

        runner.runDue();
        assertThat(row(id)).containsEntry("status", "READY").containsEntry("attempts", 1);
        assertThat(row(id).get("last_error").toString()).startsWith("IOException (error ").doesNotContain("SMS gateway");

        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(20)).until(() -> {
            runner.runDue();
            return "DONE".equals(row(id).get("status"));
        });
        assertThat(row(id)).containsEntry("attempts", 1);
        assertThat(invocations).hasValue(2);
    }

    @Test
    void jobsOfWorkersThatDiedAreRequeued() {
        UUID stale = insertRunning(prefix + ".stale", "dead-worker", Duration.ofMinutes(10));
        UUID fresh = insertRunning(prefix + ".fresh", "live-worker", Duration.ofMinutes(1));
        JobRunner runner = runner("janitor", properties(Duration.ofMillis(20), 10, 2, Duration.ofSeconds(1)));

        try {
            assertThat(runner.recoverStale()).isGreaterThanOrEqualTo(1);

            assertThat(row(stale)).containsEntry("status", "READY").containsEntry("attempts", 1);
            assertThat(row(stale).get("locked_by")).isNull();
            assertThat(row(stale).get("last_error").toString()).contains("Lease expired").doesNotContain("dead-worker");
            assertThat(row(fresh)).containsEntry("status", "RUNNING").containsEntry("locked_by", "live-worker");
        } finally {
            owner().sql("delete from work_item where id in (:ids)").param("ids", List.of(stale, fresh)).update();
        }
    }

    /** A handler that waits for an outside service names a longer lease, so its healthy attempt is not repeated. */
    @Test
    void aHandlersOwnLeaseReplacesTheDefault() {
        UUID waiting = insertRunning(prefix + ".long", "live-worker", Duration.ofMinutes(10));
        UUID dead = insertRunning(prefix + ".long", "dead-worker", Duration.ofMinutes(40));
        JobRunner runner = runner("janitor", properties(Duration.ofMillis(20), 10, 2, Duration.ofSeconds(1)),
                new JobHandler() {
                    @Override
                    public String type() {
                        return prefix + ".long";
                    }

                    @Override
                    public void handle(JsonNode payload) {
                    }

                    @Override
                    public Optional<Duration> lease() {
                        return Optional.of(Duration.ofMinutes(30));
                    }
                });
        try {
            runner.recoverStale();
            assertThat(row(waiting)).containsEntry("status", "RUNNING");
            assertThat(row(dead)).containsEntry("status", "READY");
        } finally {
            owner().sql("delete from work_item where id in (:ids)").param("ids", List.of(waiting, dead)).update();
        }
    }

    @Test
    void aWorkerThatLostItsLeaseDoesNotCommitItsWork() throws Exception {
        String type = prefix + ".lease";
        AtomicReference<UUID> jobId = new AtomicReference<>();
        JobRunner runner = runner("slow-worker", properties(Duration.ofMillis(20), 10, 2, Duration.ofSeconds(1)),
                handler(type, payload -> {
                    // meanwhile the lease expired and another worker took the job over (a new claim, a new lease)
                    owner().sql("update work_item set locked_by = 'other-worker', lease_id = gen_random_uuid() where id = :id")
                            .param("id", jobId.get()).update();
                    auditLog.record(Actor.system(), "job.duplicate", "job", "J", "Would duplicate", Map.of());
                }));
        jobId.set(TenantContext.callAs(tenant, () -> queue.enqueue(type, Map.of())));

        try {
            assertThat(runner.runDue()).isEqualTo(1);

            assertThat(auditCount("job.duplicate")).isZero();
            assertThat(row(jobId.get())).containsEntry("status", "RUNNING").containsEntry("locked_by", "other-worker");
        } finally {
            owner().sql("delete from work_item where id = :id").param("id", jobId.get()).update();
        }
    }

    @Test
    void aStaleAttemptCannotFinishAJobItsOwnWorkerHasReclaimed() throws Exception {
        String type = prefix + ".reclaimed";
        String worker = "same-worker";
        UUID id = TenantContext.callAs(tenant, () -> queue.enqueue(type, Map.of()));

        JobStore.ClaimedJob stale = store.claim(worker, 10, List.of(type)).getFirst();
        // the attempt hangs past its lease, the job is re-queued, and the same worker process claims it again
        owner().sql("update work_item set locked_at = now() - interval '10 minutes' where id = :id").param("id", id).update();
        assertThat(store.recoverStale(Duration.ofMinutes(5), Map.of())).extracting(JobStore.StaleJob::id).contains(id);
        JobStore.ClaimedJob fresh = store.claim(worker, 10, List.of(type)).getFirst();

        assertThat(fresh.id()).isEqualTo(id);
        assertThat(fresh.leaseId()).isNotNull().isNotEqualTo(stale.leaseId());
        assertThat(store.markDone(id, stale.leaseId())).as("the stale attempt cannot complete the job").isFalse();
        assertThat(store.markFailed(id, stale.leaseId(), "late failure", Duration.ofSeconds(1))).isEmpty();
        assertThat(row(id)).containsEntry("status", "RUNNING").containsEntry("attempts", 1)
                .containsEntry("locked_by", worker);
        assertThat(store.markDone(id, fresh.leaseId())).isTrue();
        assertThat(row(id)).containsEntry("status", "DONE");
    }

    @Test
    void jobsWithoutAHandlerAreLeftForOtherWorkers() {
        UUID orphan = queue.enqueue(prefix + ".unknown", Map.of());
        JobRunner runner = runner("picky", properties(Duration.ofMillis(20), 10, 2, Duration.ofSeconds(1)),
                handler(prefix + ".known", payload -> {
                }));

        assertThat(runner.runDue()).isZero();
        assertThat(row(orphan)).containsEntry("status", "READY").containsEntry("attempts", 0);
    }

    @Test
    void stoppingWaitsForRunningJobs() throws Exception {
        String type = prefix + ".slow";
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JobRunner runner = runner("graceful", properties(Duration.ofMillis(20), 10, 2, Duration.ofSeconds(1)),
                handler(type, payload -> {
                    started.countDown();
                    if (!release.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("never released");
                    }
                }));
        runner.start();
        UUID id = TenantContext.callAs(tenant, () -> queue.enqueue(type, Map.of()));
        runner.wakeUp();
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

        AtomicBoolean stopped = new AtomicBoolean();
        runner.stop(() -> stopped.set(true));

        assertThat(runner.isRunning()).isFalse();
        await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2)).until(() -> !stopped.get());
        release.countDown();
        await().atMost(Duration.ofSeconds(10)).untilTrue(stopped);
        assertThat(row(id)).containsEntry("status", "DONE");
    }

    @Test
    void theAdminEndpointShowsAndRetriesTheCallersJobsOnly() throws Exception {
        String type = prefix + ".admin";
        UUID ready = TenantContext.callAs(tenant, () -> queue.enqueue(type, Map.of("n", 1)));
        UUID dead = TenantContext.callAs(tenant, () -> queue.enqueue(type, Map.of("n", 2)));
        owner().sql("update work_item set status = 'DEAD', attempts = 8, last_error = 'boom' where id = :id")
                .param("id", dead).update();
        UUID otherTenant = createTenant("REAL");
        UUID foreign = TenantContext.callAs(otherTenant, () -> queue.enqueue(type, Map.of("n", 3)));

        mvc.perform(get("/api/admin/jobs").param("type", type).with(session(tenant, admin, "admin:settings")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[*].id", Matchers.containsInAnyOrder(ready.toString(), dead.toString())));
        mvc.perform(get("/api/admin/jobs").param("status", "DEAD").with(session(tenant, admin, "admin:settings")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(dead.toString()))
                .andExpect(jsonPath("$.items[0].lastError").value("boom"))
                .andExpect(jsonPath("$.items[0].payload.n").value(2));
        mvc.perform(get("/api/admin/jobs").param("status", "STUCK").with(session(tenant, admin, "admin:settings")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("status"))
                .andExpect(jsonPath("$.errors[0].message").value("must be one of READY, RUNNING, DONE, DEAD"));
        mvc.perform(get("/api/admin/jobs/stats").with(session(tenant, admin, "admin:settings")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.READY").value(1))
                .andExpect(jsonPath("$.DEAD").value(1))
                .andExpect(jsonPath("$.DONE").value(0));

        mvc.perform(post("/api/admin/jobs/{id}/retry", dead).with(session(tenant, admin, "admin:settings")).with(xsrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.attempts").value(0));
        mvc.perform(post("/api/admin/jobs/{id}/retry", ready).with(session(tenant, admin, "admin:settings")).with(xsrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("job_not_dead"));
        mvc.perform(post("/api/admin/jobs/{id}/retry", foreign).with(session(tenant, admin, "admin:settings")).with(xsrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("not_found"));
        assertThat(auditCount("job.retry")).isEqualTo(1);
        assertThat(row(foreign)).containsEntry("status", "READY");

        mvc.perform(get("/api/admin/jobs").with(session(tenant, admin, "audit:read")))
                .andExpect(status().isForbidden());
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    @FunctionalInterface
    interface Body {
        void run(JsonNode payload) throws Exception;
    }

    private static JobHandler handler(String type, Body body) {
        return new JobHandler() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public void handle(JsonNode payload) throws Exception {
                body.run(payload);
            }
        };
    }

    private JobRunner runner(String workerId, JobProperties properties, JobHandler... handlers) {
        JobRunner runner = new JobRunner(store, new TransactionTemplate(transactionManager), () -> List.of(handlers),
                properties, json, workerId);
        runners.add(runner);
        return runner;
    }

    private static JobProperties properties(Duration pollInterval, int batchSize, int concurrency, Duration backoffBase) {
        return new JobProperties(true, pollInterval, batchSize, concurrency, Duration.ofMinutes(5), backoffBase,
                Duration.ofMinutes(5), Duration.ofDays(7), Duration.ofSeconds(10));
    }

    private static Map<String, Object> row(UUID id) {
        return owner().sql("""
                        select tenant_id, type, payload::text as payload, status, attempts, max_attempts, run_at,
                               locked_by, locked_at, last_error
                        from work_item where id = :id
                        """)
                .param("id", id).query().singleRow();
    }

    private static Instant instant(Map<String, Object> row, String column) {
        return ((java.sql.Timestamp) row.get(column)).toInstant();
    }

    private static long countOfType(String type) {
        return owner().sql("select count(*) from work_item where type = :type").param("type", type).query(Long.class).single();
    }

    private static long countOfType(String type, String status) {
        return owner().sql("select count(*) from work_item where type = :type and status = :status")
                .param("type", type).param("status", status).query(Long.class).single();
    }

    private long auditCount(String action) {
        return owner().sql("select count(*) from audit_event where tenant_id = :t and action = :action")
                .param("t", tenant).param("action", action).query(Long.class).single();
    }

    private static double retryDelaySeconds(UUID id) {
        return owner().sql("select extract(epoch from run_at - updated_at)::float8 from work_item where id = :id")
                .param("id", id).query(Double.class).single();
    }

    private static void makeDue(UUID id) {
        owner().sql("update work_item set run_at = now() - interval '1 second' where id = :id").param("id", id).update();
    }

    private UUID insertRunning(String type, String worker, Duration lockedFor) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into work_item (id, tenant_id, type, payload, status, locked_by, locked_at)
                        values (:id, :t, :type, '{}', 'RUNNING', :worker, now() - make_interval(secs => :seconds))
                        """)
                .param("id", id).param("t", tenant).param("type", type).param("worker", worker)
                .param("seconds", (double) lockedFor.toSeconds())
                .update();
        return id;
    }
}
