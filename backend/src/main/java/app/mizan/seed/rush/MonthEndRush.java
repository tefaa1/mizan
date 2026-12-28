package app.mizan.seed.rush;

import app.mizan.commerce.CommerceSeedHooks;
import app.mizan.intake.IntakeApi;
import app.mizan.intake.StatementKind;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.webhooks.ConnectorView;
import app.mizan.platform.webhooks.Connectors;
import app.mizan.platform.webhooks.WebhookIntake;
import app.mizan.seed.SeedIds;
import app.mizan.seed.generator.GeneratedWorld.WebhookEvent;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.GeneratorConfig.RushProfile;
import app.mizan.seed.generator.RushPack;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The month-end rush job (r3.md 9.3, 9.4): replays the {@link RushPack} through the public paths with eight parallel
 * producers, waits for the tenant's queue, numbering and audit chain to drain, and samples the lags every second and
 * the invariants every five (or as often as the report allows). Everything it reports is measured in this run.
 *
 * <p>The work runs on threads of its own, outside the job runner's transaction, so each delivery, the upload and the
 * audit events commit as they do for any client. A run that started and did not end (the server died) is not repeated:
 * its deliveries are already in, so a second attempt would measure an idle system.
 */
@Component
@ConditionalOnDemoMode
class MonthEndRush implements JobHandler {

    /** Targets of the rush (r3.md 8.3, {@code rush-lags}). */
    static final long NUMBERING_TARGET_SECONDS = 5;
    static final long CHAINER_TARGET_SECONDS = 10;
    /** A run with a longer hole between two samples measured nothing in it, so it cannot pass. */
    static final long MAX_SAMPLE_GAP_MS = 5_000;

    private static final Logger log = LoggerFactory.getLogger(MonthEndRush.class);
    private static final int PRODUCERS = 8;
    /** For the whole run; the job's lease is longer, so a slow run fails here instead of being delivered again. */
    static final Duration RUN_TIMEOUT = Duration.ofMinutes(12);
    static final Duration LEASE = RUN_TIMEOUT.plusMinutes(5);
    private static final Duration COOL_DOWN = Duration.ofSeconds(10);
    /** Store events first, then the parcels they create, then the courier's feed, as the platforms would send them. */
    private static final List<List<String>> WAVES = List.of(List.of("orders/create"), List.of("fulfillments/create"),
            List.of("shipments/status", "shipments/cod_changed"));

    /** The pack is the same for every sandbox: built on first use. */
    private static final class Pack {
        static final RushPack TOUR = GeneratorConfig.rush(RushProfile.TOUR);
        static final byte[] BANK = TOUR.render().get(RushPack.BANK);
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final Connectors connectors;
    private final WebhookIntake webhooks;
    private final IntakeApi intake;
    private final Parties parties;
    private final CommerceSeedHooks commerce;
    private final AuditLog audit;
    private final EventHub events;
    private final AppClock clock;

    MonthEndRush(JdbcClient jdbc, PlatformTransactionManager transactions, JsonMapper json, Connectors connectors,
            WebhookIntake webhooks, IntakeApi intake, Parties parties, CommerceSeedHooks commerce, AuditLog audit,
            EventHub events, AppClock clock) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.json = json;
        this.connectors = connectors;
        this.webhooks = webhooks;
        this.intake = intake;
        this.parties = parties;
        this.commerce = commerce;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    @Override
    public String type() {
        return RushStore.JOB;
    }

    @Override
    public void handle(JsonNode payload) {
        UUID tenant = TenantContext.require();
        String runId = payload.get("runId").asString();
        CompletableFuture.runAsync(() -> {
            Run run = new Run(tenant, runId);
            if (!run.recorded(RushStore.STARTED)) {
                run.execute();
            } else if (!run.recorded(RushStore.COMPLETED) && !run.recorded(RushStore.FAILED)) {
                run.fail(new IllegalStateException("The rush was interrupted"));
            }
        }, Thread.ofVirtual().name("rush-", 0)::start).join();
    }

    @Override
    public Optional<Duration> lease() {
        return Optional.of(LEASE);
    }

    /** One sample of the running system. */
    private record Sample(long processed, long queueDepth, long postings, long numberingLag, long chainerLag,
            long unnumbered, long unchained) {
    }

    private final class Run {
        final UUID tenant;
        final String runId;
        final AtomicInteger submitted = new AtomicInteger();
        final List<Long> numbering = new ArrayList<>();
        final List<Long> chainer = new ArrayList<>();
        volatile String phase = "SUBMITTING";
        volatile boolean sampling = true;
        volatile Throwable samplerFailure;
        volatile long violations;
        volatile long maxViolations;
        volatile int invariantChecks;
        volatile long slowestInvariantCheckMs;
        long maxSampleGapMs;
        Instant started;
        long deadline;
        long postingsBefore;
        Failures failuresBefore;
        UUID bankFile;

        Run(UUID tenant, String runId) {
            this.tenant = tenant;
            this.runId = runId;
        }

        boolean recorded(String action) {
            return inTenant(() -> jdbc.sql("""
                            select exists (select 1 from audit_event where action = :action and subject_id = :run)
                            """).param("action", action).param("run", runId).query(Boolean.class).single());
        }

        void execute() {
            Thread sampler;
            Thread invariants;
            try {
                RushPack pack = Pack.TOUR;
                started = clock.instant();
                deadline = System.nanoTime() + RUN_TIMEOUT.toNanos();
                postingsBefore = inTenant(this::postings);
                failuresBefore = inTenant(this::failures);
                List<WebhookEvent> all = pack.world().webhooks();
                inTenant(() -> {
                    audit.record(RushStore.STARTED, "month_end_rush", runId, "Month-end rush started: "
                            + pack.profile().orders() + " orders", Map.of("orders", pack.profile().orders(),
                            "events", all.size(), "files", 1));
                    return null;
                });
                sampler = Thread.ofVirtual().name("rush-sampler").start(this::sampleLoop);
                invariants = Thread.ofVirtual().name("rush-invariants").start(this::invariantLoop);
                Map<String, UUID> byKind = new LinkedHashMap<>();
                for (ConnectorView c : inTenant(connectors::list)) {
                    if (c.code().equals(SeedIds.STORE_CONNECTOR) || c.code().equals(SeedIds.COURIER_CONNECTOR)) {
                        byKind.put(c.kind().name(), c.id());
                    }
                }
                upload();
                for (List<String> wave : WAVES) {
                    submit(all.stream().filter(e -> wave.contains(e.topic())).toList(), byKind);
                    drain(false);
                }
                phase = "SETTLING";
                inTenant(() -> {
                    commerce.sweepShipments(entity());
                    return null;
                });
                drain(true);
                Instant drained = clock.instant();
                phase = "COOLING_DOWN";
                Thread.sleep(COOL_DOWN);
                sampling = false;
                sampler.join();
                invariants.join();
                if (samplerFailure != null) {
                    throw new IllegalStateException("The rush could not be measured", samplerFailure);
                }
                checkInvariants();
                complete(Duration.between(started, drained));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail(e);
            } catch (RuntimeException e) {
                fail(e);
            } finally {
                sampling = false;
            }
        }

        private void upload() {
            bankFile = inTenant(() -> intake.upload(new IntakeApi.FileUpload(entity(),
                    "rush-dtb-statement-2026-12-02.mt940", "text/plain", Pack.BANK, StatementKind.BANK,
                    parties.findByCode("DTB").map(Party::id).orElseThrow()))).importFileId();
        }

        /** Delivers the wave with {@link #PRODUCERS} threads; one order's events stay with one producer, in order. */
        private void submit(List<WebhookEvent> wave, Map<String, UUID> connectorIds) {
            List<List<WebhookEvent>> parts = new ArrayList<>();
            for (int i = 0; i < PRODUCERS; i++) {
                parts.add(new ArrayList<>());
            }
            for (WebhookEvent e : wave) {
                String key = e.body().path("awb").asString(e.body().path("name").asString(""));
                parts.get(Math.floorMod(key.hashCode(), PRODUCERS)).add(e);
            }
            List<CompletableFuture<Void>> producers = parts.stream().map(part -> CompletableFuture.runAsync(() ->
                    EntityScope.runWithAll(tenant, () -> {
                        for (WebhookEvent e : part) {
                            byte[] body = json.writeValueAsBytes(e.body());
                            UUID connector = connectorIds.get(e.connector());
                            webhooks.receive(connector, connectors.sign(connector, e.providerEventId(), e.topic(),
                                    body), body);
                            submitted.incrementAndGet();
                        }
                    }), task -> Thread.ofVirtual().name("rush-producer").start(task))).toList();
            producers.forEach(CompletableFuture::join);
        }

        /** Until the tenant's queue is empty; {@code all}: and every journal is numbered and every audit row chained. */
        private void drain(boolean all) throws InterruptedException {
            while (true) {
                Sample s = inTenant(this::sample);
                if (s.queueDepth() == 0 && (!all || s.unnumbered() == 0 && s.unchained() == 0)) {
                    return;
                }
                if (System.nanoTime() - deadline > 0) {
                    throw new IllegalStateException("The rush did not drain within " + RUN_TIMEOUT + ": " + s);
                }
                Thread.sleep(200);
            }
        }

        // --- measuring ------------------------------------------------------------------------------------------

        private void sampleLoop() {
            try {
                long previous = System.nanoTime();
                while (sampling) {
                    long t0 = System.nanoTime();
                    Sample s = inTenant(this::sample);
                    numbering.add(s.numberingLag());
                    chainer.add(s.chainerLag());
                    long tookMs = (System.nanoTime() - t0) / 1_000_000;
                    if (tookMs > 1_000) {
                        log.warn("Month-end rush {}: a sample took {} ms", runId, tookMs);
                    }
                    maxSampleGapMs = Math.max(maxSampleGapMs, (System.nanoTime() - previous) / 1_000_000);
                    previous = System.nanoTime();
                    Map<String, Object> progress = new LinkedHashMap<>();
                    progress.put("runId", runId);
                    progress.put("phase", phase);
                    progress.put("submitted", submitted.get());
                    progress.put("processed", s.processed());
                    progress.put("queueDepth", s.queueDepth());
                    progress.put("postings", s.postings() - postingsBefore);
                    progress.put("numberingLagSeconds", s.numberingLag());
                    progress.put("chainerLagSeconds", s.chainerLag());
                    progress.put("invariantViolations", violations);
                    events.publish(tenant, RushTopic.NAME, "rush.progress", progress);
                    Thread.sleep(Math.max(1, 1000 - (System.nanoTime() - t0) / 1_000_000));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                samplerFailure = e;
            } catch (RuntimeException e) {
                samplerFailure = e;
            }
        }

        /** Every five seconds, on a thread of its own: a slow report must not leave a hole in the lag samples. */
        private void invariantLoop() {
            try {
                while (sampling) {
                    long t0 = System.nanoTime();
                    checkInvariants();
                    for (long left = 5_000 - (System.nanoTime() - t0) / 1_000_000; sampling && left > 0; left -= 200) {
                        Thread.sleep(Math.min(200, left));
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                samplerFailure = e;
            } catch (RuntimeException e) {
                samplerFailure = e;
            }
        }

        private Sample sample() {
            Instant now = clock.instant();
            Lag numberingLag = jdbc.sql("""
                            select coalesce(sum(unnumbered), 0) as waiting, min(oldest_unnumbered_at) as oldest
                            from ledger.v_numbering_lag
                            """).query((rs, n) -> new Lag(rs.getLong("waiting"), rs.getTimestamp("oldest"))).single();
            Lag chainerLag = jdbc.sql("""
                            select unchained_count as waiting, oldest_unchained_at as oldest
                            from platform_audit_chain_verify()
                            """).query((rs, n) -> new Lag(rs.getLong("waiting"), rs.getTimestamp("oldest"))).single();
            long processed = jdbc.sql("""
                            select count(*) from webhook_inbox where received_at >= :since
                              and status in ('PROCESSED', 'DUPLICATE')
                            """).param("since", Timestamp.from(started)).query(Long.class).single();
            long depth = jdbc.sql("""
                            select count(*) from work_item where tenant_id = :t and status in ('READY', 'RUNNING')
                              and type <> :rush
                            """).param("t", tenant).param("rush", RushStore.JOB).query(Long.class).single();
            return new Sample(processed, depth, postings(), numberingLag.seconds(now), chainerLag.seconds(now),
                    numberingLag.waiting(), chainerLag.waiting());
        }

        /** Work that is over and failed: it leaves the queue, breaks no invariant and has no lag. */
        private Failures failures() {
            return new Failures(jdbc.sql("select count(*) from work_item where tenant_id = :t and status = 'DEAD'")
                    .param("t", tenant).query(Long.class).single(),
                    jdbc.sql("select count(*) from ledger.v_business_event where status = 'FAILED'")
                            .query(Long.class).single());
        }

        private long postings() {
            return jdbc.sql("select count(*) from ledger.v_posting").query(Long.class).single();
        }

        private void checkInvariants() {
            long t0 = System.nanoTime();
            violations = inTenant(() -> {
                // row security hides the row counts from the planner; its nested loops took 92 s under the rush's load
                jdbc.sql("set local enable_nestloop = off").update();
                return jdbc.sql("select coalesce(sum(violations), 0) from ledger.fn_invariant_report()")
                        .query(Long.class).single();
            });
            maxViolations = Math.max(maxViolations, violations);
            invariantChecks++;
            slowestInvariantCheckMs = Math.max(slowestInvariantCheckMs, (System.nanoTime() - t0) / 1_000_000);
        }

        // --- the end --------------------------------------------------------------------------------------------

        private void complete(Duration took) {
            long postings = inTenant(this::postings) - postingsBefore;
            long failedWebhooks = inTenant(() -> jdbc.sql("""
                            select count(*) from webhook_inbox where received_at >= :since
                              and status not in ('PROCESSED', 'DUPLICATE')
                            """).param("since", Timestamp.from(started)).query(Long.class).single());
            Failures failures = inTenant(this::failures).since(failuresBefore);
            boolean published = inTenant(() -> jdbc.sql("""
                            select state = 'PUBLISHED' from intake.v_import_file where id = :id
                            """).param("id", bankFile).query(Boolean.class).single());
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("runId", runId);
            summary.put("orders", Pack.TOUR.profile().orders());
            summary.put("events", submitted.get());
            summary.put("processed", inTenant(this::sample).processed());
            summary.put("failedWebhooks", failedWebhooks);
            summary.put("deadJobs", failures.deadJobs());
            summary.put("failedEvents", failures.events());
            summary.put("bankFilePublished", published);
            summary.put("postings", postings);
            summary.put("durationSeconds", Math.round(took.toMillis() / 100.0) / 10.0);
            summary.put("postingsPerSecond", Math.round(postings * 10_000.0 / Math.max(1, took.toMillis())) / 10.0);
            summary.put("numberingLagMaxSeconds", max(numbering));
            summary.put("numberingLagP95Seconds", p95(numbering));
            summary.put("chainerLagMaxSeconds", max(chainer));
            summary.put("chainerLagP95Seconds", p95(chainer));
            summary.put("numberingLagTargetSeconds", NUMBERING_TARGET_SECONDS);
            summary.put("chainerLagTargetSeconds", CHAINER_TARGET_SECONDS);
            summary.put("samples", numbering.size());
            summary.put("maxSampleGapMs", maxSampleGapMs);
            summary.put("invariantViolationsMax", maxViolations);
            summary.put("invariantChecks", invariantChecks);
            summary.put("slowestInvariantCheckMs", slowestInvariantCheckMs);
            summary.put("pass", pass(summary));
            inTenant(() -> {
                audit.record(RushStore.COMPLETED, "month_end_rush", runId, "Month-end rush completed: " + postings
                        + " postings, " + maxViolations + " invariant violations", summary);
                events.publish(tenant, RushTopic.NAME, "rush.completed", summary);
                return null;
            });
            log.info("Month-end rush {}: {}", runId, summary);
        }

        private void fail(Exception e) {
            log.error("Month-end rush {} failed", runId, e);
            inTenant(() -> {
                audit.record(RushStore.FAILED, "month_end_rush", runId, "Month-end rush failed",
                        Map.of("error", e.getClass().getSimpleName()));
                events.publish(tenant, RushTopic.NAME, "rush.failed", Map.of("runId", runId));
                return null;
            });
        }

        private UUID entity() {
            return jdbc.sql("select id from legal_entity where code = 'EG01'").query(UUID.class).single();
        }

        private <T> T inTenant(Callable<T> work) {
            try {
                return EntityScope.callWithAll(tenant, () -> tx.execute(status -> {
                    try {
                        return work.call();
                    } catch (RuntimeException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }));
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    record Failures(long deadJobs, long events) {

        Failures since(Failures before) {
            return new Failures(Math.max(0, deadJobs - before.deadJobs), Math.max(0, events - before.events));
        }
    }

    /** Whether everything arrived, nothing failed and the lags kept their targets, without a hole in the samples. */
    static boolean pass(Map<String, Object> summary) {
        return Boolean.TRUE.equals(summary.get("bankFilePublished"))
                && List.of("failedWebhooks", "deadJobs", "failedEvents", "invariantViolationsMax").stream()
                        .allMatch(key -> number(summary, key) == 0)
                && number(summary, "maxSampleGapMs") <= MAX_SAMPLE_GAP_MS
                && number(summary, "numberingLagMaxSeconds") <= NUMBERING_TARGET_SECONDS
                && number(summary, "chainerLagMaxSeconds") <= CHAINER_TARGET_SECONDS;
    }

    private static long number(Map<String, Object> summary, String key) {
        return ((Number) summary.get(key)).longValue();
    }

    private record Lag(long waiting, Timestamp oldest) {

        long seconds(Instant now) {
            return oldest == null ? 0 : Math.max(0, Duration.between(oldest.toInstant(), now).toSeconds());
        }
    }

    static long max(List<Long> values) {
        return values.stream().mapToLong(Long::longValue).max().orElse(0);
    }

    /** Nearest-rank 95th percentile. */
    static long p95(List<Long> values) {
        List<Long> sorted = values.stream().sorted().toList();
        return sorted.isEmpty() ? 0 : sorted.get((int) Math.ceil(sorted.size() * 0.95) - 1);
    }
}
