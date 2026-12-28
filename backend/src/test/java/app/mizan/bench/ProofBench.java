package app.mizan.bench;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.seed.SeedHttp;
import app.mizan.seed.SeedIds;
import app.mizan.seed.SeedTest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.IntConsumer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The bench harness of the Proof page (r3.md 8.3, 8.5): times what the demo seed can answer and writes the raw numbers to
 * {@code target/bench/raw.json}; {@code scripts/bench.sh} stamps them into {@code proof/bench/}. The class name keeps it
 * out of the default build (neither {@code *Test} nor {@code *IT}); only {@code -Dtest=ProofBench} runs it. A target is
 * reported as missed, never asserted. Items whose target is defined on the scale pack are marked
 * {@code atTargetScale: false}, because this harness runs on the demo seed; the page shows them without a verdict.
 */
@Tag("bench")
@SeedTest
class ProofBench {

    private static final String EG01 = "Egyptian entity of the demo seed";
    private static final List<String> LISTS = List.of("/api/orders?limit=50", "/api/bank-lines?limit=50",
            "/api/journals?limit=50", "/api/statements?limit=50", "/api/exceptions?limit=50", "/api/import-files?size=50");

    @Autowired
    SeedHttp http;

    @Autowired
    JsonMapper json;

    @Autowired
    Environment env;

    @Test
    void measures() throws Exception {
        ObjectNode out = json.createObjectNode();
        JdbcClient owner = jdbc("spring.datasource.url", "spring.flyway.user", "spring.flyway.password");
        JdbcClient cloner = jdbc("app.demo.cloner.url", "app.demo.cloner.username", "app.demo.cloner.password");
        out.put("dataset", "demo seed: %d orders, %d postings".formatted(
                count(owner, "commerce.sales_order"), count(owner, "ledger.posting")));
        out.put("postgres", owner.sql("show server_version").query(String.class).single());
        ArrayNode items = out.putArray("items");

        UUID sandbox = UUID.randomUUID();
        double[] clones = time(0, 10, i -> cloner.sql("select platform_clone_tenant(:seed, :target, :name)")
                .param("seed", SeedIds.TENANT).param("target", i == 0 ? sandbox : UUID.randomUUID())
                .param("name", "Bench clone " + i).query().singleValue());
        item(items, "clone", BenchMath.max(clones) / 1000, "max of 10", 10, true);

        // Requests go through SeedHttp, so every latency includes signing one session token.
        SeedHttp.As reader = http.as(SeedIds.TENANT, "finance_manager").entity(SeedIds.EG01);
        double worst = 0;
        for (String path : LISTS) {
            worst = Math.max(worst, BenchMath.percentile(time(50, 200, i -> get(reader, path)), 95));
        }
        item(items, "list-p95", worst, "p95 of the slowest of 6 endpoints", 6 * 200, false);
        item(items, "cockpit", BenchMath.percentile(time(20, 100, i -> get(reader, "/api/cockpit")), 95) / 1000, "p95",
                100, false);
        Random random = new Random(20261201);
        int days = (int) ChronoUnit.DAYS.between(SeedIds.CUT_OVER, SeedIds.BUSINESS_DATE);
        item(items, "tb-asof", BenchMath.percentile(time(10, 50, i -> {
            LocalDate asOf = SeedIds.CUT_OVER.plusDays(random.nextInt(days + 1));
            get(reader, "/api/ledger/trial-balance?asOf=" + asOf);
        }), 95) / 1000, "p95 over random dates", 50, false);

        out.set("forecast", forecast(owner));
        out.set("rush", rush(sandbox));

        Path file = Path.of("target", "bench", "raw.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, json.writerWithDefaultPrettyPrinter().writeValueAsString(out));
        assertThat(items).hasSize(4);
    }

    /** The seeded BACKTEST runs of every entity, scored by treasury against the inflows of approved bank matches. */
    private ObjectNode forecast(JdbcClient owner) {
        List<String> runs = owner.sql("""
                        select accuracy::text from treasury.forecast_run
                        where tenant_id = :t and kind = 'BACKTEST' and accuracy is not null
                        """).param("t", SeedIds.TENANT).query(String.class).list();
        TreeMap<Integer, List<BenchMath.Week>> forecastWeeks = new TreeMap<>();
        for (String run : runs) {
            for (JsonNode w : json.readTree(run).path("weeks")) {
                int week = w.path("week").asInt();
                forecastWeeks.computeIfAbsent(week == 1 ? 1 : week <= 4 ? 2 : 5, k -> new ArrayList<>())
                        .add(new BenchMath.Week(w.path("actualMinor").asLong(), w.path("p50Minor").asLong(),
                                w.path("withinBand").asBoolean()));
            }
        }
        ObjectNode out = json.createObjectNode();
        out.put("backtests", runs.size());
        ArrayNode horizons = out.putArray("horizons");
        forecastWeeks.forEach((from, weeks) -> {
            BenchMath.Accuracy a = BenchMath.accuracy(weeks);
            ObjectNode h = horizons.addObject();
            h.put("weeks", from == 1 ? "1" : from == 2 ? "2-4" : "5-13");
            h.put("wapeBp", a.wapeBp());
            h.put("biasBp", a.biasBp());
            h.put("coverageBp", a.coverageBp());
            h.put("n", a.n());
        });
        return out;
    }

    /** Runs the month-end rush on one sandbox through its public endpoint; the summary comes from the audit trail. */
    private ObjectNode rush(UUID sandbox) throws InterruptedException {
        ObjectNode out = json.createObjectNode();
        SeedHttp.As owner = http.as(sandbox, "owner");
        SeedHttp.Answer started = owner.raw("POST", "/api/demo/month-end-rush", null, null);
        if (started.status() != 202) {
            return out.put("missing", "POST /api/demo/month-end-rush answered " + started.status());
        }
        long deadline = System.nanoTime() + 600_000_000_000L;
        while (System.nanoTime() < deadline) {
            JsonNode page = owner.get("/api/audit-events?action=demo.rush_completed&size=1");
            if (!page.path("items").isEmpty()) {
                out.set("started", started.body());
                out.set("summary", page.path("items").get(0).path("data"));
                return out;
            }
            Thread.sleep(1000);
        }
        return out.put("missing", "the rush did not complete within 10 minutes");
    }

    private void item(ArrayNode items, String id, double measured, String statistic, int samples,
            boolean atTargetScale) {
        ObjectNode item = items.addObject();
        item.put("id", id);
        item.put("measured", Math.round(measured * 1000) / 1000.0);
        item.put("statistic", statistic);
        item.put("samples", samples);
        item.put("dataset", id.equals("clone") ? "demo seed" : EG01);
        item.put("atTargetScale", atTargetScale);
    }

    private static void get(SeedHttp.As as, String path) {
        as.get(path);
    }

    private static double[] time(int warmUp, int samples, IntConsumer call) {
        for (int i = 0; i < warmUp; i++) {
            call.accept(i);
        }
        double[] ms = new double[samples];
        for (int i = 0; i < samples; i++) {
            long t = System.nanoTime();
            call.accept(i);
            ms[i] = (System.nanoTime() - t) / 1e6;
        }
        return ms;
    }

    private long count(JdbcClient owner, String table) {
        return owner.sql("select count(*) from " + table + " where tenant_id = :t").param("t", SeedIds.TENANT)
                .query(Long.class).single();
    }

    private JdbcClient jdbc(String url, String user, String password) {
        return JdbcClient.create(new DriverManagerDataSource(env.getRequiredProperty(url),
                env.getRequiredProperty(user), env.getRequiredProperty(password)));
    }
}
