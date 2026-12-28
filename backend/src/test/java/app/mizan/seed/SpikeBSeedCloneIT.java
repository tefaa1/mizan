package app.mizan.seed;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * R1 day-1 spike (b): how long the seed takes to build through the real services, and how long one sandbox clone of it
 * takes (target: at most 10 s per clone). Writes {@code target/artifacts/spike-b-seed-clone.json} with the measured
 * numbers, whatever they are; the assertion is only that the clone is complete.
 */
@Tag("spike")
@SeedTest
class SpikeBSeedCloneIT {

    static final long CLONE_TARGET_MS = 10_000;

    @Autowired
    SeedBuilder builder;

    @Autowired
    JsonMapper json;

    @Test
    void timesTheSeedBuildAndOneClone() throws IOException {
        JdbcClient owner = SeedTestcontainers.owner();
        JdbcClient cloner = SeedTestcontainers.cloner();
        long buildMs = builder.lastBuild().map(SeedBuilder.BuildStats::buildMs)
                .orElseGet(() -> owner.sql("select build_ms from seed.template_build where tenant_id = :t")
                        .param("t", SeedIds.TENANT).query(Long.class).single());
        UUID target = UUID.randomUUID();
        long t0 = System.nanoTime();
        cloner.sql("select platform_clone_tenant(:seed, :target, :name)").param("seed", SeedIds.TENANT)
                .param("target", target).param("name", "Spike b clone").query().singleValue();
        long cloneMs = (System.nanoTime() - t0) / 1_000_000;

        String counts = """
                select (select count(*) from ledger.posting where tenant_id = :t)
                     + (select count(*) from commerce.sales_order where tenant_id = :t)
                     + (select count(*) from intake.statement_line where tenant_id = :t)
                """;
        long seedRows = owner.sql(counts).param("t", SeedIds.TENANT).query(Long.class).single();
        long cloneRows = owner.sql(counts).param("t", target).query(Long.class).single();
        long postings = owner.sql("select count(*) from ledger.posting where tenant_id = :t")
                .param("t", SeedIds.TENANT).query(Long.class).single();
        long t1 = System.nanoTime();
        cloner.sql("select platform_delete_tenant(:t)").param("t", target).query().singleValue();
        long deleteMs = (System.nanoTime() - t1) / 1_000_000;

        ObjectNode out = json.createObjectNode();
        out.put("spike", "b");
        out.put("description", "Seed build through the real services, then one sandbox clone (platform_clone_tenant)");
        out.put("generated", OffsetDateTime.now(ZoneOffset.UTC).toString());
        out.put("javaVersion", System.getProperty("java.version"));
        out.put("osName", System.getProperty("os.name"));
        out.put("availableProcessors", Runtime.getRuntime().availableProcessors());
        out.put("seedBuildMs", buildMs);
        out.put("cloneMs", cloneMs);
        out.put("deleteMs", deleteMs);
        out.put("cloneTargetMs", CLONE_TARGET_MS);
        out.put("cloneWithinTarget", cloneMs <= CLONE_TARGET_MS);
        // The fields scripts/lib/proof-artifacts.mjs reads for the Proof page's spike tile (clone time in seconds).
        out.put("measured", Math.round(cloneMs / 10.0) / 100.0);
        out.put("unit", "s");
        out.put("target", "clone <= 10 s");
        out.put("pass", cloneMs <= CLONE_TARGET_MS);
        out.put("seedPostings", postings);
        out.put("rowsCheckedSeed", seedRows);
        out.put("rowsCheckedClone", cloneRows);
        builder.lastBuild().ifPresent(b -> {
            out.put("webhooksDelivered", b.webhooks());
            out.put("filesUploaded", b.uploads());
            out.put("queueDrains", b.drains());
        });
        Path file = Path.of("target", "artifacts", "spike-b-seed-clone.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, json.writerWithDefaultPrettyPrinter().writeValueAsString(out));

        assertThat(cloneRows).isEqualTo(seedRows);
    }
}
