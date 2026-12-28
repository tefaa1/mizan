package app.mizan.seed;

import app.mizan.commerce.CommerceSeedHooks;
import app.mizan.commerce.ProductCatalog;
import app.mizan.commerce.ProductCostEntry;
import app.mizan.commerce.ProductCostSource;
import app.mizan.commerce.ProductUpsert;
import app.mizan.disputes.DisputesSeedApi;
import app.mizan.intake.IntakeApi;
import app.mizan.intake.IntakeSeedApi;
import app.mizan.intake.StatementKind;
import app.mizan.ledger.LedgerSeedHooks;
import app.mizan.ledger.LedgerSetup;
import app.mizan.banking.BankingSeedApi;
import app.mizan.platform.demo.SeedTemplateBuilder;
import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.webhooks.ConnectorKind;
import app.mizan.platform.webhooks.ConnectorView;
import app.mizan.platform.webhooks.Connectors;
import app.mizan.platform.webhooks.WebhookIntake;
import app.mizan.postingrules.PostingRulesets;
import app.mizan.seed.generator.Catalog;
import app.mizan.seed.generator.DecemberBank;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.WorldFiles;
import app.mizan.settlement.SettlementSeedApi;
import app.mizan.tax.TaxSetup;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Builds the SEED tenant "going live today" (SPEC 6.1-6.3, docs/spec/seed.md) through the real services on the first
 * start of the api, then freezes it so the warm pool can clone it.
 *
 * <p>Runs as an {@link ApplicationRunner}: Spring Boot reports readiness ({@code ACCEPTING_TRAFFIC}) only after every
 * runner has returned, and {@link #isReady()} keeps the platform's {@code demoPool} indicator DOWN and the pool idle
 * until the template is frozen. A failed build (a DEAD job, a FAILED business event or webhook, a rejected file, or any
 * invariant violation) throws, which fails the startup loudly. A restart finds the READY row of {@code
 * seed.template_build} and only marks itself ready.
 *
 * <p>Needs the job runner ({@code app.jobs.enabled}): intake, settlement, banking, commerce's webhook processor and the
 * posting worker run as jobs, and the builder waits until the SEED tenant's queue has drained. Off with
 * {@code app.seed.build-on-startup=false} (tests that do not need the story). Only in {@code app.auth.mode=demo}: the
 * SEED tenant serves the demo sandboxes, which do not exist in prod.
 *
 * <p>{@code app.seed.stages} (default: all, in order {@code r1,r2a,r2c,month-end}) is a development aid: a run without
 * {@code month-end} builds the named stages on the database it finds and leaves the template BUILDING, so a database
 * copy can serve as a checkpoint for the next stage.
 */
@Component
@ConditionalOnBooleanProperty(name = {"app.seed.build-on-startup", "app.jobs.enabled"}, matchIfMissing = true)
@ConditionalOnDemoMode
public class SeedBuilder implements SeedTemplateBuilder, ApplicationRunner, Ordered {

    /** Bump when the seed's content changes: a READY row of another version is rebuilt (on a fresh volume). */
    public static final String VERSION = "r3-1";

    private static final Logger log = LoggerFactory.getLogger(SeedBuilder.class);
    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    /** The tour's sample files (SPEC 6.3): name, tour step, description. */
    static final List<String[]> SAMPLES = List.of(
            new String[] {"swift-statement-2026-10.csv", "5",
                    "Swift Courier's October statement (known layout): clears pre-go-live AWBs"},
            new String[] {"nile-statement-2026-11-26.xlsx", "6",
                    "Nile Express 26-30 Nov in its new layout (merged Arabic headers, Arabic-Indic digits)"},
            new String[] {"swift-statement-2026-10-rev2.csv", "7",
                    "Swift's corrected re-issue of the October statement"},
            new String[] {"pcb-statement-2026-11.xlsx", "8",
                    "Pyramid Commercial Bank's November statement (Arabic narrations)"},
            new String[] {DecemberBank.FILE, "R3-B",
                    "Pyramid Commercial Bank's statement of 1-2 December (match suggestions)"},
            new String[] {WorldFiles.CLAIM_RESPONSE, "11", "Swift's answer to the delivered-not-remitted claim"});

    private final SeedWorld world;
    private final SeedQueue queue;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final LedgerSetup ledgerSetup;
    private final TaxSetup taxSetup;
    private final PostingRulesets rulesets;
    private final LedgerSeedHooks ledgerHooks;
    private final SettlementSeedApi settlementSeed;
    private final IntakeSeedApi intakeSeed;
    private final IntakeApi intake;
    private final BankingSeedApi bankingSeed;
    private final ProductCatalog catalog;
    private final CommerceSeedHooks commerceSeed;
    private final DisputesSeedApi disputesSeed;
    private final Connectors connectors;
    private final WebhookIntake webhooks;
    private final Documents documents;
    private final Parties parties;
    private final R2aSeedSteps r2a;
    private final R2cSeedSteps r2c;
    private final R2bSeedSteps monthEnd;
    private final Set<String> stages;

    private volatile boolean ready;
    /** The tenant the steps, the queue and the checks work on: going-live, then its month-end clone. */
    private volatile UUID tenant = SeedIds.TENANT;
    private volatile BuildStats lastBuild;

    /** What the last build on this instance took (null when the template was already READY at startup). */
    public record BuildStats(long buildMs, int webhooks, int uploads, int drains, int posted) {
    }

    SeedBuilder(SeedWorld world, SeedQueue queue, JdbcClient jdbc, PlatformTransactionManager transactionManager,
            JsonMapper json, LedgerSetup ledgerSetup, TaxSetup taxSetup, PostingRulesets rulesets,
            LedgerSeedHooks ledgerHooks, SettlementSeedApi settlementSeed, IntakeSeedApi intakeSeed, IntakeApi intake,
            BankingSeedApi bankingSeed, ProductCatalog catalog, CommerceSeedHooks commerceSeed,
            DisputesSeedApi disputesSeed, Connectors connectors, WebhookIntake webhooks, Documents documents,
            Parties parties, R2aSeedSteps r2a, R2cSeedSteps r2c, R2bSeedSteps monthEnd,
            @Value("${app.seed.stages:r1,r2a,r2c,month-end}") Set<String> stages) {
        this.world = world;
        this.queue = queue;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactionManager);
        this.json = json;
        this.ledgerSetup = ledgerSetup;
        this.taxSetup = taxSetup;
        this.rulesets = rulesets;
        this.ledgerHooks = ledgerHooks;
        this.settlementSeed = settlementSeed;
        this.intakeSeed = intakeSeed;
        this.intake = intake;
        this.bankingSeed = bankingSeed;
        this.catalog = catalog;
        this.commerceSeed = commerceSeed;
        this.disputesSeed = disputesSeed;
        this.connectors = connectors;
        this.webhooks = webhooks;
        this.documents = documents;
        this.parties = parties;
        this.r2a = r2a;
        this.r2c = r2c;
        this.monthEnd = monthEnd;
        this.stages = stages;
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    /** Timings of the build this instance ran, if any. */
    public Optional<BuildStats> lastBuild() {
        return Optional.ofNullable(lastBuild);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public void run(ApplicationArguments args) {
        Optional<String> state = inSeed(() -> jdbc.sql("""
                        select state from seed.template_build where tenant_id = :t and version = :v
                        """).param("t", SeedIds.TENANT).param("v", VERSION).query(String.class).optional());
        if (state.filter("READY"::equals).isPresent()) {
            log.info("Seed template {} is READY; nothing to build", VERSION);
            ready = true;
            return;
        }
        build();
    }

    /** Builds, checks and freezes the template. Public for the seed tests; the runner calls it once. */
    public synchronized void build() {
        Instant started = Instant.now();
        long t0 = System.nanoTime();
        log.info("Building seed template {} (generator seed {})", VERSION, world.generatorSeed());
        inSeed(() -> jdbc.sql("""
                        insert into seed.template_build (tenant_id, version, generator_seed, state, started_at)
                        values (:t, :v, :g, 'BUILDING', :at)
                        on conflict (tenant_id) do update
                            set version = excluded.version, generator_seed = excluded.generator_seed,
                                state = 'BUILDING', started_at = excluded.started_at, finished_at = null,
                                build_ms = null, last_error = null
                        """).param("t", SeedIds.TENANT).param("v", VERSION).param("g", world.generatorSeed())
                .param("at", Timestamp.from(started)).update());
        try {
            Counters counters = new Counters();
            queue.since(started);
            if (stages.contains("r1")) {
                steps(counters);
            }
            SeedSteps.Hooks hooks = hooks(counters);
            if (stages.contains("r2a")) {
                r2a.run(hooks);
            }
            if (stages.contains("r2c")) {
                r2c.run(hooks);
            } else if (stages.contains("r2c-finish")) {
                r2c.finish(hooks);
            }
            if (!stages.contains("month-end")) {
                verify(started);
                log.info("Seed stages {} done; the template stays BUILDING", stages);
                return;
            }
            List<Map<String, Object>> invariants = verify(started);
            ObjectNode fingerprint = fingerprint();
            fingerprint.set("monthEnd", buildMonthEnd(started, hooks));
            long ms = Duration.ofNanos(System.nanoTime() - t0).toMillis();
            inSeed(() -> jdbc.sql("""
                            update seed.template_build
                            set state = 'READY', finished_at = :at, build_ms = :ms,
                                fingerprint = cast(:fp as jsonb), invariants = cast(:inv as jsonb)
                            where tenant_id = :t
                            """).param("at", Timestamp.from(Instant.now())).param("ms", ms)
                    .param("fp", json.writeValueAsString(fingerprint))
                    .param("inv", json.writeValueAsString(invariants)).param("t", SeedIds.TENANT).update());
            lastBuild = new BuildStats(ms, counters.webhooks, counters.uploads, queue.drains(), counters.posted);
            ready = true;
            log.info("Seed template {} READY in {} ms: {}", VERSION, ms, fingerprint);
        } catch (RuntimeException e) {
            use(SeedIds.TENANT);
            log.error("Seed template {} FAILED", VERSION, e);
            String message = String.valueOf(e.getMessage());
            inSeed(() -> jdbc.sql("""
                            update seed.template_build set state = 'FAILED', finished_at = :at, last_error = :err
                            where tenant_id = :t
                            """).param("at", Timestamp.from(Instant.now()))
                    .param("err", message.length() > 4000 ? message.substring(0, 4000) : message)
                    .param("t", SeedIds.TENANT).update());
            throw new IllegalStateException("The seed template could not be built: " + message, e);
        }
    }

    /** r2b 9.1: the second SEED tenant, a clone of the verified going-live seed driven to 7 December. */
    private ObjectNode buildMonthEnd(Instant started, SeedSteps.Hooks hooks) {
        monthEnd.cloneSeed();
        use(SeedIds.MONTH_END_TENANT);
        try {
            monthEnd.run(hooks);
            verify(started);
            ObjectNode fingerprint = fingerprint();
            monthEnd.promote();
            return fingerprint;
        } finally {
            use(SeedIds.TENANT);
        }
    }

    private void use(UUID tenantId) {
        this.tenant = tenantId;
        queue.tenant(tenantId);
    }

    private static final class Counters {
        int webhooks;
        int uploads;
        int posted;
    }

    // --- the build, in the order of docs/spec/integration-notes.md section 3 --------------------------------------------

    private void steps(Counters counters) {
        UUID entity = SeedIds.EG01;
        // 0. ADR-014: demo sandboxes inherit the tenant's AI switch from the seed; the mode still decides (r3.md D10)
        inSeed(() -> jdbc.sql("select platform_set_ai_enabled(:t, true)").param("t", tenant).query((rs, n) -> n).list());
        // 1. ledger: chart, periods, tax codes, system rulesets
        inSeed(() -> {
            ledgerSetup.installEntity(entity);
            taxSetup.installCountryPack("EG");
            rulesets.installSystemRulesets(entity);
            return null;
        });
        // 2. settlement: provider contracts (before any statement is published)
        inSeed(() -> settlementSeed.installSeedContracts(entity));
        // 3. intake: the 10 seed templates, verified against the generator's own files (Nile V2 stays out)
        inSeed(() -> intakeSeed.installSeedTemplates(world::file));
        // 4. go-live files: published, go-live IMPORTED (the tour ties them out and approves them)
        upload(counters, WorldFiles.OPENING_TB, "text/csv", StatementKind.OPENING_TB, null);
        upload(counters, WorldFiles.OPENING_PENDING_COD, "text/csv", StatementKind.OPENING_ITEMS, null);
        upload(counters, WorldFiles.OPENING_REMITTANCE, "text/csv", StatementKind.OPENING_ITEMS, null);
        upload(counters, WorldFiles.OPENING_BANKS, "text/csv", StatementKind.OPENING_ITEMS, null);
        // 5. banking: money accounts PCB-EGP / DTB-EGP and the bank rules
        inSeed(() -> bankingSeed.installSeed(entity, SeedIds.CUT_OVER));
        // 6. commerce: catalog and costs, the pre-cut-over backfill, then November's webhooks
        inSeed(() -> {
            Catalog products = Catalog.load();
            catalog.upsertProducts(products.products().stream()
                    .map(p -> new ProductUpsert(p.sku(), p.nameEn(), p.nameAr(), p.category(), p.grams(),
                            "EG-VAT-14", p.priceMinor(), "EGP"))
                    .toList());
            catalog.recordCosts(entity, products.products().stream()
                    .map(p -> new ProductCostEntry(p.sku(), LocalDate.of(2026, 1, 1), p.unitCostMinor(), "EGP",
                            ProductCostSource.SEED, "seed/catalog/products.json"))
                    .toList());
            return null;
        });
        inSeed(() -> commerceSeed.backfillFromSources(entity));
        queue.drain();
        counters.webhooks = replayWebhooks();
        counters.posted += settle();
        // 7. the pre-tour statements: Nile 1-25 Nov and ShipHub's weeks (settlement), then DTB's MT940 (banking)
        List<GeneratedWorld.ProviderStatement> statements = world.world().statements().stream()
                .filter(s -> "SEED_UPLOAD".equals(s.role()))
                .sorted(Comparator.comparing(GeneratedWorld.ProviderStatement::statementDate)
                        .thenComparing(GeneratedWorld.ProviderStatement::fileName))
                .toList();
        for (GeneratedWorld.ProviderStatement s : statements) {
            upload(counters, s.fileName(), s.fileName().endsWith(".csv") ? "text/csv" : XLSX,
                    StatementKind.REMITTANCE, party(s.providerCode()));
        }
        counters.posted += settle();
        for (GeneratedWorld.BankStatement b : world.world().bankStatements()) {
            if ("SEED_UPLOAD".equals(b.role())) {
                upload(counters, b.fileName(), b.fileName().endsWith(".xlsx") ? XLSX : "text/plain",
                        StatementKind.BANK, party(b.moneyAccountCode().split("-")[0]));
            }
        }
        // 8. sweep parcels that waited for a sequence gap, post everything
        inSeed(() -> commerceSeed.sweepShipments(entity));
        counters.posted += settle();
        // 9. disputes: the detectors as of the business date
        inSeed(() -> disputesSeed.detect(SeedIds.BUSINESS_DATE));
        counters.posted += settle();
        // 6.3: the tour's sample files
        storeSamples();
    }

    /** What the R2 steps (r2-integration 8.1) use of this builder. */
    private SeedSteps.Hooks hooks(Counters counters) {
        return new SeedSteps.Hooks() {
            @Override
            public <V> V inSeed(Callable<V> work) {
                return SeedBuilder.this.inSeed(work);
            }

            @Override
            public void drain() {
                queue.drain();
            }

            @Override
            public int settle() {
                int posted = SeedBuilder.this.settle();
                counters.posted += posted;
                return posted;
            }

            @Override
            public void upload(String fileName, String contentType, byte[] bytes, StatementKind kind,
                    UUID counterparty) {
                upload(SeedIds.EG01, fileName, contentType, bytes, kind, counterparty);
            }

            @Override
            public void upload(UUID entity, String fileName, String contentType, byte[] bytes, StatementKind kind,
                    UUID counterparty) {
                IntakeApi.UploadOutcome outcome = SeedBuilder.this.inSeed(() -> intake.upload(new IntakeApi.FileUpload(
                        entity, fileName, contentType, bytes, kind, counterparty)));
                counters.uploads++;
                log.info("Seed upload {}: {}", fileName, outcome.state());
                queue.drain();
            }

            @Override
            public void storeSample(String name, String contentType, byte[] bytes, String description,
                    String tourStep) {
                SeedBuilder.this.storeSample(SeedIds.EG01, name, contentType, bytes, description, tourStep);
            }

            @Override
            public void storeSample(UUID entity, String name, String contentType, byte[] bytes, String description,
                    String tourStep) {
                SeedBuilder.this.storeSample(entity, name, contentType, bytes, description, tourStep);
            }
        };
    }

    private void storeSample(UUID entity, String name, String contentType, byte[] bytes, String description,
            String tourStep) {
        inSeed(() -> {
            String key = "seed-sample:" + name;
            if (documents.findBySubjectKey(key).isEmpty()) {
                ObjectNode metadata = json.createObjectNode();
                metadata.put("description", description);
                metadata.put("tourStep", tourStep);
                documents.store(new NewDocument(entity, DocumentKind.SAMPLE, "seed_sample", null, key, name,
                        contentType, metadata), bytes);
            }
            return null;
        });
    }

    private UUID party(String code) {
        return inSeed(() -> parties.findByCode(code).map(Party::id)
                .orElseThrow(() -> new IllegalStateException("The seed has no party " + code)));
    }

    private void upload(Counters counters, String fileName, String contentType, StatementKind kind, UUID counterparty) {
        IntakeApi.UploadOutcome outcome = inSeed(() -> intake.upload(new IntakeApi.FileUpload(SeedIds.EG01, fileName,
                contentType, world.file(fileName), kind, counterparty)));
        counters.uploads++;
        log.info("Seed upload {}: {}{}", fileName, outcome.state(), outcome.duplicate() ? " (already imported)" : "");
        queue.drain();
    }

    /**
     * Delivers {@code webhooks.jsonl} through {@link WebhookIntake}, signed by {@link Connectors#sign} exactly like an
     * HTTP delivery. Each run of consecutive deliveries of one connector drains before the next run starts, so the two
     * connectors' events apply in the stream's order (a courier event never overtakes the store event it follows).
     */
    private int replayWebhooks() {
        Map<String, UUID> byKind = new LinkedHashMap<>();
        for (ConnectorView c : inSeed(connectors::list)) {
            if (c.code().equals(SeedIds.STORE_CONNECTOR) || c.code().equals(SeedIds.COURIER_CONNECTOR)) {
                byKind.put(c.kind().name(), c.id());
            }
        }
        if (!byKind.containsKey(ConnectorKind.SHOPIFY_MOCK.name())
                || !byKind.containsKey(ConnectorKind.COURIER_FEED_MOCK.name())) {
            throw new IllegalStateException("The seed connectors are missing: " + byKind);
        }
        List<GeneratedWorld.WebhookEvent> events = world.world().webhooks();
        int delivered = 0;
        int i = 0;
        while (i < events.size()) {
            String connector = events.get(i).connector();
            List<GeneratedWorld.WebhookEvent> run = new ArrayList<>();
            while (i < events.size() && events.get(i).connector().equals(connector)) {
                run.add(events.get(i++));
            }
            UUID connectorId = byKind.get(connector);
            EntityScope.runWithAll(SeedIds.TENANT, () -> {
                for (GeneratedWorld.WebhookEvent e : run) {
                    byte[] body = json.writeValueAsBytes(e.body());
                    Map<String, String> headers = connectors.sign(connectorId, e.providerEventId(), e.topic(), body);
                    webhooks.receive(connectorId, headers, body);
                }
            });
            delivered += run.size();
            queue.drain();
        }
        log.info("Seed webhooks: {} delivered", delivered);
        return delivered;
    }

    /** Posts every PENDING business event and drains the queue, until both are empty. */
    private int settle() {
        int total = 0;
        for (int round = 0; round < 50; round++) {
            queue.drain();
            int posted = inSeed(ledgerHooks::postPendingNow);
            total += posted;
            if (posted == 0 && queue.isDrained()) {
                return total;
            }
        }
        throw new IllegalStateException("The seed's queue and posting worker did not settle after 50 rounds");
    }

    private void storeSamples() {
        inSeed(() -> {
            for (String[] sample : SAMPLES) {
                String key = "seed-sample:" + sample[0];
                if (documents.findBySubjectKey(key).isPresent()) {
                    continue;
                }
                ObjectNode metadata = json.createObjectNode();
                metadata.put("description", sample[2]);
                metadata.put("tourStep", sample[1]);
                String type = sample[0].endsWith(".xlsx") ? XLSX : sample[0].endsWith(".csv") ? "text/csv"
                        : "text/plain";
                documents.store(new NewDocument(SeedIds.EG01, DocumentKind.SAMPLE, "seed_sample", null, key,
                        sample[0], type, metadata), world.file(sample[0]));
            }
            return null;
        });
    }

    // --- checks and the frozen fingerprint ---------------------------------------------------------------------------

    /** Every check of the build; returns the invariant report. Throws on the first failed check. */
    private List<Map<String, Object>> verify(Instant started) {
        queue.requireNoDeadJobs();
        List<String> problems = new ArrayList<>();
        long failedEvents = count("select count(*) from ledger.v_business_event where status <> 'POSTED'");
        if (failedEvents > 0) {
            problems.add(failedEvents + " business event(s) not POSTED: " + inSeed(() -> jdbc.sql("""
                            select string_agg(event_key || ' ' || status || coalesce(' ' || last_error, ''), '; ')
                            from (select * from ledger.v_business_event where status <> 'POSTED' limit 10) e
                            """).query(String.class).optional().orElse("")));
        }
        boolean goingLive = SeedIds.TENANT.equals(tenant);
        long failedWebhooks = count("select count(*) from webhook_inbox where status not in ('PROCESSED', 'DUPLICATE')");
        // month-end keeps one deferred delivery for the tour (r2b 9.2 step 7)
        if (failedWebhooks != (goingLive ? 0 : 1)) {
            problems.add(failedWebhooks + " webhook(s) not processed");
        }
        long rejected = count("select count(*) from intake.v_import_file where state = 'REJECTED'");
        if (rejected > 0) {
            problems.add(rejected + " import file(s) REJECTED");
        }
        String goLive = inSeed(() -> jdbc.sql("select go_live_state from legal_entity where code = 'EG01'")
                .query(String.class).single());
        String expectedGoLive = goingLive ? "IMPORTED" : "POSTED";
        if (!expectedGoLive.equals(goLive)) {
            problems.add("go-live is " + goLive + ", expected " + expectedGoLive);
        }
        List<Map<String, Object>> report = invariants();
        for (Map<String, Object> check : report) {
            Object violations = check.get("violations");
            if (!(violations instanceof Number n) || n.longValue() != 0) {
                problems.add("invariant " + check.get("checkId") + " = " + violations);
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException(String.join("; ", problems));
        }
        return report;
    }

    /** {@code ledger.fn_invariant_report()} for the SEED tenant. */
    public List<Map<String, Object>> invariants() {
        return inSeed(() -> jdbc.sql("""
                        select check_id, description, violations from ledger.fn_invariant_report() order by check_id
                        """).query((rs, n) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("checkId", rs.getString("check_id"));
                    row.put("description", rs.getString("description"));
                    long v = rs.getLong("violations");
                    row.put("violations", rs.wasNull() ? null : v);
                    return row;
                }).list());
    }

    private ObjectNode fingerprint() {
        ObjectNode fp = json.createObjectNode();
        fp.put("orders", count("select count(*) from commerce.v_order"));
        fp.put("shipments", count("select count(*) from commerce.v_shipment"));
        fp.put("statements", count("select count(*) from intake.v_statement"));
        fp.put("journals", count("select count(*) from ledger.v_journal"));
        fp.put("postings", count("select count(*) from ledger.v_posting"));
        fp.put("openItems", count("select count(*) from ledger.v_open_item"));
        fp.put("exceptions", count("select count(*) from disputes.v_exception"));
        fp.put("matchGroups", count("select count(*) from banking.v_match_group"));
        ArrayNode samples = fp.putArray("samples");
        SAMPLES.forEach(s -> samples.add(s[0]));
        return fp;
    }

    private long count(String sql) {
        return inSeed(() -> jdbc.sql(sql).query(Long.class).single());
    }

    /** Runs work in one transaction as the built tenant's SYSTEM principal with every entity in scope. */
    <T> T inSeed(Callable<T> work) {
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
