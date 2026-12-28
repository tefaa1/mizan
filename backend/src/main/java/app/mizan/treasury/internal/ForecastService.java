package app.mizan.treasury.internal;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.time.AppClock;
import app.mizan.treasury.EvaluateAccuracy;
import app.mizan.treasury.ForecastRuns;
import app.mizan.treasury.RunForecast;
import app.mizan.treasury.TreasuryJobs;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Stored forecast runs (r2c 5.5, 5.6, 7.1): queueing, the {@code treasury.run-forecast} job, the live computation of
 * E2 (nothing stored) and the accuracy scoring.
 */
@Service
public class ForecastService implements ForecastRuns {

    record RunRow(UUID id, UUID entityId, String kind, LocalDate asOf, long seed, String state, int version) {
    }

    /** A computed forecast: the engine result and the {@code inputs} document. */
    public record Computed(ForecastEngine.Result result, ObjectNode inputs, String entityCode, String currency) {
    }

    private final JdbcClient jdbc;
    private final ForecastInputsLoader loader;
    private final JsonMapper json;
    private final AppClock clock;
    private final JobQueue jobs;
    private final AuditLog audit;
    private final TransactionTemplate newTransaction;

    ForecastService(JdbcClient jdbc, ForecastInputsLoader loader, JsonMapper json, AppClock clock, JobQueue jobs,
            AuditLog audit, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.loader = loader;
        this.json = json;
        this.clock = clock;
        this.jobs = jobs;
        this.audit = audit;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // --- seed and canonical JSON ------------------------------------------------------------------------------------

    /** First 8 bytes of SHA-256 over {@code entityId|asOf|kind|scenario} as a signed long (r2c 3.6). */
    public static long seed(UUID entityId, LocalDate asOf, String kind, String scenarioJson) {
        byte[] hash = sha256(entityId + "|" + asOf + "|" + kind + "|" + (scenarioJson == null ? "null" : scenarioJson));
        long seed = 0;
        for (int i = 0; i < 8; i++) {
            seed = (seed << 8) | (hash[i] & 0xff);
        }
        return seed;
    }

    /** Canonical scenario JSON (keys sorted). */
    public static String scenarioJson(UUID provider, int delay) {
        return "{\"delayBusinessDays\":" + delay + ",\"providerPartyId\":\"" + provider
                + "\",\"type\":\"PROVIDER_DELAY\"}";
    }

    static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** JSON with object keys sorted at every level (the snapshot hash input). */
    static String canonical(JsonNode node) {
        StringBuilder out = new StringBuilder();
        canonical(node, out);
        return out.toString();
    }

    private static void canonical(JsonNode node, StringBuilder out) {
        if (node.isObject()) {
            List<Map.Entry<String, JsonNode>> entries = new ArrayList<>(node.properties());
            entries.sort(Map.Entry.comparingByKey());
            out.append('{');
            for (int i = 0; i < entries.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                out.append(quote(entries.get(i).getKey())).append(':');
                canonical(entries.get(i).getValue(), out);
            }
            out.append('}');
        } else if (node.isArray()) {
            out.append('[');
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                canonical(node.get(i), out);
            }
            out.append(']');
        } else if (node.isString()) {
            out.append(quote(node.asString()));
        } else {
            out.append(node.toString());
        }
    }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        b.append("\\u%04x".formatted((int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }

    // --- queueing ---------------------------------------------------------------------------------------------------

    @Override
    public UUID queueBacktest(UUID entityId, LocalDate sunday) {
        return queue(entityId, sunday, "BACKTEST");
    }

    @Override
    public UUID queueSnapshot(UUID entityId, LocalDate asOf) {
        return queue(entityId, asOf, "SNAPSHOT");
    }

    UUID queue(UUID entityId, LocalDate asOf, String kind) {
        Optional<UUID> existing = jdbc.sql("""
                        select id from treasury.forecast_run where entity_id = :e and as_of = :d and kind = :k
                        """).param("e", entityId).param("d", asOf).param("k", kind).query(UUID.class).optional();
        if (existing.isPresent()) {
            return existing.get();
        }
        String currency = jdbc.sql("select functional_currency from legal_entity where id = :e").param("e", entityId)
                .query(String.class).single();
        UUID tenant = jdbc.sql("select tenant_id from legal_entity where id = :e").param("e", entityId)
                .query(UUID.class).single();
        UUID id = Ids.newId();
        int inserted = jdbc.sql("""
                        insert into treasury.forecast_run (id, tenant_id, entity_id, kind, as_of, currency, seed,
                                                           simulations, requested_at)
                        values (:id, :t, :e, :k, :d, :c, :seed, :n, :at)
                        on conflict do nothing
                        """).param("id", id).param("t", tenant).param("e", entityId).param("k", kind).param("d", asOf)
                .param("c", currency).param("seed", seed(entityId, asOf, kind, null))
                .param("n", ForecastInputsLoader.SIMULATIONS).param("at", Timestamp.from(clock.instant())).update();
        if (inserted == 0) {
            return jdbc.sql("select id from treasury.forecast_run where entity_id = :e and as_of = :d and kind = :k")
                    .param("e", entityId).param("d", asOf).param("k", kind).query(UUID.class).single();
        }
        audit.recordForEntity(entityId, "forecast.queued", "forecast_run", id.toString(),
                kind + " forecast as of " + asOf, Map.of("kind", kind, "asOf", asOf.toString()));
        jobs.enqueue(TreasuryJobs.RUN_FORECAST, new RunForecast(id));
        return id;
    }

    // --- computing --------------------------------------------------------------------------------------------------

    public Computed compute(UUID entityId, LocalDate asOf, String kind, long seed, ForecastEngine.Scenario scenario) {
        ForecastInputsLoader.Loaded loaded = loader.load(entityId, asOf, kind, seed, scenario);
        ForecastEngine.Result result = ForecastEngine.run(loaded.inputs());
        ObjectNode doc = loaded.doc();
        ObjectNode overdue = doc.putObject("overdue");
        overdue.put("count", result.overdueCount());
        overdue.put("amountMinor", result.overdueMinor());
        doc.put("itemCount", result.itemCount());
        doc.put("itemsTruncated", result.itemCount() > result.items().size());
        doc.put("beyondHorizon", result.beyondHorizonCount());
        return new Computed(result, doc, loaded.entityCode(), loaded.currency());
    }

    /** Java twin of the MZ031 trigger rules; null when valid, else the rule. */
    static String invalidRule(LocalDate asOf, List<ForecastJson.Week> weeks) {
        if (weeks.size() != ForecastEngine.WEEKS) {
            return "week_count";
        }
        List<ForecastEngine.WeekSpan> spans = ForecastEngine.weeks(asOf);
        for (int i = 0; i < weeks.size(); i++) {
            ForecastJson.Week w = weeks.get(i);
            if (w.week() != i + 1 || !w.start().equals(spans.get(i).start()) || !w.end().equals(spans.get(i).end())) {
                return "week_contiguity";
            }
            for (ForecastJson.Band b : List.of(new ForecastJson.Band(w.inflows().p10Minor(), w.inflows().p50Minor(),
                    w.inflows().p90Minor()), w.net(), w.closing())) {
                if (b.p10Minor() > b.p50Minor() || b.p50Minor() > b.p90Minor()) {
                    return "band_order";
                }
            }
        }
        return null;
    }

    /** {@code treasury.run-forecast}: QUEUED -> RUNNING -> COMPLETED (or FAILED, never retried). */
    public void runJob(UUID runId) {
        Optional<RunRow> found = jdbc.sql("""
                        select id, entity_id, kind, as_of, seed, state, version from treasury.forecast_run where id = :id
                        """).param("id", runId)
                .query((rs, n) -> new RunRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getObject(4, LocalDate.class), rs.getLong(5), rs.getString(6),
                        rs.getInt(7)))
                .optional();
        if (found.isEmpty() || !found.get().state().equals("QUEUED")) {
            return;
        }
        RunRow run = found.get();
        Computed computed;
        String rule;
        try {
            computed = compute(run.entityId(), run.asOf(), run.kind(), run.seed(), null);
            rule = invalidRule(run.asOf(), computed.result().weeks());
        } catch (RuntimeException e) {
            fail(run, "forecast_failed");
            throw e;
        }
        if (rule != null) {
            jdbc.sql("update treasury.forecast_run set state = 'FAILED', failure = :f, version = version + 1 "
                    + "where id = :id and version = :v").param("f", "forecast_snapshot_invalid:" + rule)
                    .param("id", run.id()).param("v", run.version()).update();
            audit.recordForEntity(run.entityId(), "forecast.failed", "forecast_run", run.id().toString(),
                    "Forecast failed", Map.of("failure", "forecast_snapshot_invalid"));
            return;
        }
        int moved = jdbc.sql("""
                        update treasury.forecast_run set state = 'RUNNING', version = version + 1
                        where id = :id and version = :v and state = 'QUEUED'
                        """).param("id", run.id()).param("v", run.version()).update();
        if (moved == 0) {
            return;
        }
        JsonNode weeks = json.valueToTree(computed.result().weeks());
        JsonNode items = json.valueToTree(computed.result().items());
        ObjectNode hashed = json.createObjectNode();
        hashed.set("inputs", computed.inputs());
        hashed.set("items", items);
        hashed.set("weeks", weeks);
        String sha = HexFormat.of().formatHex(sha256(canonical(hashed)));
        jdbc.sql("""
                        update treasury.forecast_run
                        set state = 'COMPLETED', inputs = cast(:inputs as jsonb), weeks = cast(:weeks as jsonb),
                            items = cast(:items as jsonb), snapshot_sha256 = :sha, completed_at = :at,
                            version = version + 1
                        where id = :id
                        """).param("inputs", json.writeValueAsString(computed.inputs()))
                .param("weeks", json.writeValueAsString(weeks)).param("items", json.writeValueAsString(items))
                .param("sha", sha).param("at", Timestamp.from(clock.instant())).param("id", run.id()).update();
        long inflow = computed.result().weeks().stream().mapToLong(w -> w.inflows().p50Minor()).sum();
        audit.recordForEntity(run.entityId(), "forecast.completed", "forecast_run", run.id().toString(),
                run.kind() + " forecast as of " + run.asOf() + " completed",
                Map.of("kind", run.kind(), "asOf", run.asOf().toString(), "snapshotSha256", sha,
                        "inflowP50TotalMinor", inflow));
        jobs.enqueueOnce(TreasuryJobs.EVALUATE_ACCURACY, run.entityId().toString(), new EvaluateAccuracy(run.entityId()));
    }

    private void fail(RunRow run, String failure) {
        newTransaction.executeWithoutResult(status -> {
            int updated = jdbc.sql("""
                            update treasury.forecast_run set state = 'FAILED', failure = :f, version = version + 1
                            where id = :id and state = 'QUEUED'
                            """).param("f", failure).param("id", run.id()).update();
            if (updated > 0) {
                audit.recordForEntity(run.entityId(), "forecast.failed", "forecast_run", run.id().toString(),
                        "Forecast failed", Map.of("failure", failure));
            }
        });
    }

    // --- accuracy (r2c 5.6) -----------------------------------------------------------------------------------------

    /** Scores every week of the entity's COMPLETED runs that ended before the business date. */
    public void evaluateAccuracy(UUID entityId) {
        LocalDate today = clock.today();
        record Stored(UUID id, LocalDate asOf, String weeks, Integer scored) {
        }
        List<Stored> runs = jdbc.sql("""
                        select id, as_of, weeks::text, (accuracy ->> 'weeksScored')::int
                        from treasury.forecast_run
                        where entity_id = :e and state = 'COMPLETED' and kind in ('SNAPSHOT', 'BACKTEST')
                        order by as_of
                        """).param("e", entityId)
                .query((rs, n) -> new Stored(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class),
                        rs.getString(3), (Integer) rs.getObject(4)))
                .list();
        for (Stored run : runs) {
            ForecastJson.Week[] weeks = json.readValue(run.weeks(), ForecastJson.Week[].class);
            List<ForecastJson.AccuracyWeek> scored = new ArrayList<>();
            for (ForecastJson.Week w : weeks) {
                if (!w.end().isBefore(today)) {
                    break;
                }
                long actual = actualInflow(entityId, w.start(), w.end());
                ForecastJson.Inflows f = w.inflows();
                scored.add(new ForecastJson.AccuracyWeek(w.start().toString(), w.week(), actual, f.p10Minor(),
                        f.p50Minor(), f.p90Minor(), Math.abs(actual - f.p50Minor()),
                        f.p10Minor() <= actual && actual <= f.p90Minor()));
            }
            int previous = run.scored() == null ? -1 : run.scored();
            if (scored.isEmpty() || scored.size() == previous) {
                continue;
            }
            ForecastJson.Accuracy accuracy = accuracy(scored, weeks[scored.size() - 1].end());
            jdbc.sql("""
                            update treasury.forecast_run set accuracy = cast(:a as jsonb), version = version + 1
                            where id = :id
                            """).param("a", json.writeValueAsString(accuracy)).param("id", run.id()).update();
            audit.recordForEntity(entityId, "forecast.scored", "forecast_run", run.id().toString(),
                    "Forecast accuracy scored", accuracy.wapeBp() == null
                            ? Map.of("weeksScored", accuracy.weeksScored())
                            : Map.of("weeksScored", accuracy.weeksScored(), "wapeBp", accuracy.wapeBp()));
        }
    }

    /** WAPE and P10-P90 coverage in basis points (HALF_UP); WAPE null when no actual inflow. */
    public static ForecastJson.Accuracy accuracy(List<ForecastJson.AccuracyWeek> weeks, LocalDate through) {
        long absError = 0;
        long absActual = 0;
        int within = 0;
        for (ForecastJson.AccuracyWeek w : weeks) {
            absError += w.absErrorMinor();
            absActual += Math.abs(w.actualMinor());
            within += w.withinBand() ? 1 : 0;
        }
        Integer wape = absActual == 0 ? null
                : java.math.BigDecimal.valueOf(absError).multiply(java.math.BigDecimal.valueOf(10_000))
                        .divide(java.math.BigDecimal.valueOf(absActual), 0, java.math.RoundingMode.HALF_UP).intValue();
        int coverage = weeks.isEmpty() ? 0
                : java.math.BigDecimal.valueOf(within * 10_000L)
                        .divide(java.math.BigDecimal.valueOf(weeks.size()), 0, java.math.RoundingMode.HALF_UP).intValue();
        return new ForecastJson.Accuracy(through, weeks, wape, coverage, weeks.size(), "SIMULATED_HISTORY");
    }

    long actualInflow(UUID entityId, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        select coalesce(sum(i.amount_minor), 0)
                        from banking.v_match_group g
                        join banking.v_match_item i on i.match_group_id = g.id and i.side = 'OPEN_ITEM'
                             and split_part(i.open_item_key, ':', 1) in ('REMIT', 'PAYOUT', 'PROVIDER_AP')
                        where g.entity_id = :e and g.state = 'APPROVED'
                          and exists (select 1 from banking.v_match_item b
                                      join banking.v_bank_line l on l.id = b.bank_line_id
                                      where b.match_group_id = g.id and b.side = 'BANK_LINE' and l.amount_minor > 0
                                        and l.value_date between :from and :to)
                        """).param("e", entityId).param("from", from).param("to", to).query(Long.class).single();
    }
}
