package app.mizan.seed.eval;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.seed.SeedDatabase;
import app.mizan.seed.SeedIds;
import app.mizan.seed.SeedTestcontainers;
import app.mizan.seed.generator.DetectorPack;
import app.mizan.seed.generator.EvalExport;
import app.mizan.seed.generator.GeneratedWorld.PlantedCase;
import app.mizan.seed.generator.GeneratorConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Recall and precision of the exception detectors on the frozen held-out world (r3.md 8.4). The seed builder's R1 stage
 * fills the SEED tenant from {@link DetectorPack}; the exceptions found are matched to the labels by evidence key.
 * Writes {@code target/artifacts/detector-eval.json} with whatever was measured. Asserted: the world is the frozen one
 * and everything was processed; the rates themselves are results, not requirements.
 *
 * <p>Runs against a Postgres container of its own: the seed tests' container holds the demo world.
 */
@Tag("eval-detectors")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"app.jobs.enabled=true",
        "app.seed.build-on-startup=true", "app.seed.world=detector-held-out", "app.seed.stages=r1",
        "app.demo.pool.enabled=false", "app.demo.purge.enabled=false", "app.jobs.backoff-base=200ms",
        "app.jobs.backoff-max=5s"})
@ContextConfiguration(initializers = SeedTestcontainers.DetectorProperties.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DetectorEvalIT {

    @Autowired
    JsonMapper json;

    @Test
    void measuresTheDetectorsOnTheHeldOutWorld() throws Exception {
        JsonNode lock = json.readTree(Files.readAllBytes(lock()));
        assertThat(EvalExport.locks().get("detectors").get("items").toString()).isEqualTo(lock.get("items").toString());

        List<PlantedCase> labels = DetectorPack.world().planted().stream()
                .filter(p -> p.category().equals("EXCEPTION")).toList();
        Map<String, String> found = new TreeMap<>();
        SeedDatabase.detectorOwner().sql("select evidence_key, type from disputes.v_exception where tenant_id = :t")
                .param("t", SeedIds.TENANT).query().listOfRows()
                .forEach(r -> found.put((String) r.get("evidence_key"), (String) r.get("type")));
        assertThat(found).isNotEmpty();

        Set<String> labelled = new TreeSet<>();
        Map<String, int[]> recall = new TreeMap<>();
        Map<String, int[]> hard = new TreeMap<>();
        List<String> missed = new ArrayList<>();
        for (PlantedCase p : labels) {
            String key = (String) p.facts().get("evidenceKey");
            labelled.add(key);
            boolean isHard = Boolean.TRUE.equals(p.facts().get("hardClass"));
            // a hard case is scored on its own exception type: the keys it also breaks are not what makes it hard
            String group = !isHard ? p.exceptionType() : p.exceptionType().equals("FEE_OVERCHARGE")
                    ? "overcharge-just-above-tolerance" : "status-conflict-in-partial:" + p.exceptionType();
            int[] kn = (isHard ? hard : recall).computeIfAbsent(group, k -> new int[2]);
            kn[1]++;
            if (found.containsKey(key)) {
                kn[0]++;
            } else {
                missed.add(key);
            }
        }
        Map<String, int[]> precision = new TreeMap<>();
        List<String> unexpected = new ArrayList<>();
        found.forEach((key, type) -> {
            int[] kn = precision.computeIfAbsent(type, k -> new int[2]);
            kn[1]++;
            if (labelled.contains(key)) {
                kn[0]++;
            } else {
                unexpected.add(key);
            }
        });
        Set<String> legitimate = new TreeSet<>();
        DetectorPack.world().planted().stream().filter(p -> p.category().equals("NO_EXCEPTION"))
                .forEach(p -> legitimate.add(p.awb()));
        long legitimateRaised = SeedDatabase.detectorOwner().sql("""
                        select count(distinct awb) from disputes.v_exception where tenant_id = :t and awb in (:awbs)
                        """).param("t", SeedIds.TENANT).param("awbs", legitimate).query(Long.class).single();

        ObjectNode out = json.createObjectNode();
        out.putObject("stamp").put("date", OffsetDateTime.now(ZoneOffset.UTC).toString())
                .put("javaVersion", System.getProperty("java.version")).put("osName", System.getProperty("os.name"))
                .put("cpus", Runtime.getRuntime().availableProcessors())
                .put("memoryGb", Math.round(((com.sun.management.OperatingSystemMXBean) java.lang.management
                        .ManagementFactory.getOperatingSystemMXBean()).getTotalMemorySize() / 107_374_182.4) / 10.0);
        out.putObject("generator").put("config", lock.get("generatorConfig").asString())
                .put("effectiveSeed", GeneratorConfig.detectorHeldOut().effectiveSeed())
                .put("frozenAt", lock.get("frozenAt").asString()).put("labels", labels.size())
                .put("exceptionsFound", found.size());
        ArrayNode types = out.putArray("types");
        Set<String> all = new TreeSet<>(recall.keySet());
        all.addAll(precision.keySet());
        for (String type : all) {
            ObjectNode t = types.addObject().put("type", type);
            t.set("recall", rate(recall.get(type)));
            t.set("precision", rate(precision.get(type)));
        }
        ArrayNode hardClass = out.putArray("hardClass");
        hard.forEach((id, kn) -> hardClass.addObject().put("id", id).set("recall", rate(kn)));
        out.putObject("legitimate").put("cases", legitimate.size()).put("raised", legitimateRaised);
        ArrayNode m = out.putArray("missed");
        missed.forEach(m::add);
        ArrayNode u = out.putArray("unexpected");
        unexpected.forEach(u::add);
        // context for the precision, never a correction of it: how many of these are on a parcel with another label
        List<String> labelledAwbs = labels.stream().map(PlantedCase::awb).toList();
        out.put("unexpectedOnLabelledParcels", unexpected.stream()
                .filter(key -> labelledAwbs.stream().anyMatch(List.of(key.split(":"))::contains)).count());
        Path file = Path.of("target", "artifacts", "detector-eval.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, json.writerWithDefaultPrettyPrinter().writeValueAsString(out));

        assertThat(SeedDatabase.detectorOwner().sql("""
                        select count(*) from intake.statement s
                        where s.tenant_id = :t and s.kind = 'REMITTANCE' and s.published_at is not null
                          and s.state <> 'DOES_NOT_FOOT'
                        """).param("t", SeedIds.TENANT).query(Long.class).single()).isEqualTo(DetectorPack.world()
                .statements().stream().filter(s -> s.role().equals("SEED_UPLOAD")).count());
    }

    /** k/n with 95% Wilson bounds, or the rule of three when k is 0; null when nothing was counted. */
    private JsonNode rate(int[] kn) {
        if (kn == null || kn[1] == 0) {
            return json.nullNode();
        }
        double n = kn[1];
        ObjectNode r = json.createObjectNode().put("k", kn[0]).put("n", kn[1]);
        if (kn[0] == 0) {
            return r.put("upper", Math.min(1, 3 / n));
        }
        double z2 = 1.96 * 1.96;
        double p = kn[0] / n;
        double centre = (p + z2 / (2 * n)) / (1 + z2 / n);
        double half = 1.96 / (1 + z2 / n) * Math.sqrt(p * (1 - p) / n + z2 / (4 * n * n));
        r.putArray("wilson95").add(Math.max(0, centre - half)).add(Math.min(1, centre + half));
        return r;
    }

    private static Path lock() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            Path lock = p.resolve("eval").resolve("detectors").resolve(EvalExport.LOCK);
            if (Files.exists(lock)) {
                return lock;
            }
        }
        throw new IllegalStateException("eval/detectors/" + EvalExport.LOCK + " is missing");
    }
}
