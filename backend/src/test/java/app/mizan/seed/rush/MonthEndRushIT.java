package app.mizan.seed.rush;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.seed.SeedDatabase;
import app.mizan.seed.SeedHttp;
import app.mizan.seed.SeedIds;
import app.mizan.seed.SeedTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The month-end rush in a sandbox cloned from the seed (r3.md 9): accepted once, runs to completion through the public
 * paths, breaks no invariant. The lags are written to {@code target/artifacts/month-end-rush.json} as measured; their
 * targets are the bench suite's business, not asserted here.
 */
@SeedTest
class MonthEndRushIT {

    private static final String PATH = "/api/demo/month-end-rush";

    @Autowired
    SeedHttp http;

    @Autowired
    JsonMapper json;

    @Autowired
    MonthEndRush rush;

    @Autowired
    AuditLog audit;

    @Autowired
    TransactionTemplate transactions;

    private final JdbcClient owner = SeedDatabase.owner();

    @Test
    void runsOnceInASandboxAndKeepsTheInvariants() throws Exception {
        assertThat(http.as(SeedIds.TENANT, "accountant").raw("POST", PATH, null, null).body().toString())
                .contains("not_a_sandbox");

        UUID sandbox = UUID.randomUUID();
        SeedDatabase.cloner().sql("select platform_clone_tenant(:seed, :target, :name)").param("seed", SeedIds.TENANT)
                .param("target", sandbox).param("name", "Rush sandbox").query().singleValue();
        SeedHttp.As persona = http.as(sandbox, "accountant");
        assertThat(owner.sql("select ai_enabled from tenant where id = :t").param("t", sandbox).query(Boolean.class)
                .single()).isTrue();

        aRunThatWasInterruptedIsNotMeasuredAgain(sandbox);
        JsonNode accepted = persona.post(PATH, null);
        assertThat(accepted.get("orders").asInt()).isEqualTo(600);
        assertThat(accepted.get("profile").asString()).isEqualTo("tour");
        assertThat(persona.raw("POST", PATH, null, null).body().toString()).contains("rush_running");

        JsonNode summary = awaitCompletion(sandbox, accepted.get("runId").asString());
        Files.createDirectories(Path.of("target", "artifacts"));
        Files.writeString(Path.of("target", "artifacts", "month-end-rush.json"),
                json.writerWithDefaultPrettyPrinter().writeValueAsString(summary));
        assertThat(summary.get("runId").asString()).isEqualTo(accepted.get("runId").asString());
        assertThat(summary.get("invariantViolationsMax").asLong()).isZero();
        assertThat(summary.get("failedWebhooks").asLong()).isZero();
        assertThat(summary.get("deadJobs").asLong()).isZero();
        assertThat(summary.get("failedEvents").asLong()).isZero();
        assertThat(summary.get("bankFilePublished").asBoolean()).isTrue();
        assertThat(summary.get("processed").asInt()).isEqualTo(summary.get("events").asInt());
        assertThat(summary.get("postings").asLong()).isPositive();
        assertThat(summary.get("samples").asInt()).isGreaterThanOrEqualTo(10);

        assertThat(owner.sql("select count(*) from commerce.sales_order where tenant_id = :t").param("t", sandbox)
                .query(Long.class).single()).isEqualTo(600 + owner.sql(
                "select count(*) from commerce.sales_order where tenant_id = :t").param("t", SeedIds.TENANT)
                .query(Long.class).single());
        assertThat(owner.sql("select published_at is not null from intake.statement where tenant_id = :t and statement_ref = :r")
                .params(Map.of("t", sandbox, "r", "DTBRUSH20261202"))
                .query(Boolean.class).single()).isTrue();

        String again = persona.raw("POST", PATH, null, null).body().toString();
        assertThat(again).contains("rush_already_run").contains("numberingLagMaxSeconds");
    }

    /** A job delivered again finds its start event: it records a failure instead of measuring an idle system. */
    private void aRunThatWasInterruptedIsNotMeasuredAgain(UUID sandbox) {
        String lost = UUID.randomUUID().toString();
        EntityScope.runWithAll(sandbox, () -> {
            transactions.executeWithoutResult(s -> audit.record(RushStore.STARTED, "month_end_rush", lost, "started",
                    Map.of()));
            rush.handle(json.valueToTree(Map.of("runId", lost)));
        });
        assertThat(owner.sql("select action from audit_event where tenant_id = :t and subject_id = :r order by at, id")
                .param("t", sandbox).param("r", lost).query(String.class).list())
                .containsExactlyInAnyOrder(RushStore.STARTED, RushStore.FAILED);
    }

    private JsonNode awaitCompletion(UUID sandbox, String runId) throws InterruptedException, IOException {
        long deadline = System.nanoTime() + Duration.ofMinutes(8).toNanos();
        while (System.nanoTime() < deadline) {
            for (Map<String, Object> row : owner.sql("""
                            select action, data::text as data from audit_event
                            where tenant_id = :t and subject_id = :run
                              and action in ('demo.rush_completed', 'demo.rush_failed')
                            """).param("t", sandbox).param("run", runId).query().listOfRows()) {
                assertThat(row.get("action")).as("%s", row).isEqualTo("demo.rush_completed");
                return json.readTree((String) row.get("data"));
            }
            Thread.sleep(500);
        }
        throw new AssertionError("the rush did not end");
    }
}
