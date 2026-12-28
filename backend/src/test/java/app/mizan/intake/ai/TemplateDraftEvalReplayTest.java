package app.mizan.intake.ai;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ai.AiHashes;
import app.mizan.seed.generator.LayoutPack;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Feature A's part of the eval replay (r3.md 6.3): every fixture and recording goes through the real validators and the
 * oracle on the generated file. With authored fixtures it tests the validators, not the model.
 */
@Tag("eval")
class TemplateDraftEvalReplayTest {

    @Test
    void theGoldenSetIsTheFrozenOne() throws Exception {
        JsonNode lock = json(TemplateDraftFixtures.eval().resolve("heldout.lock.json")).get("items");
        assertThat(lock).hasSize(6);
        for (JsonNode item : lock) {
            LayoutPack.Layout layout = layout(item.get("itemId").asString());
            assertThat(layout.split()).isEqualTo(LayoutPack.HELD_OUT);
            assertThat(AiHashes.sha256(layout.bytes())).as(layout.id()).isEqualTo(item.get("fileSha256").asString());
        }
    }

    @Test
    void replayedAnswersGetTheExpectedVerdicts() throws Exception {
        Map<String, Integer> byProvenance = new TreeMap<>();
        List<String> regressions = new ArrayList<>();
        int cases = 0;
        for (Path file : files()) {
            JsonNode fixture = json(file);
            LayoutPack.Layout layout = DevDrafts.layouts().stream().filter(l -> TemplateDraftPrompts
                    .scenarioKey(l.bytes()).equals(fixture.get("scenarioKey").asString())).findFirst().orElse(null);
            assertThat(layout).as(file + " belongs to a layout").isNotNull();
            String provenance = fixture.get("provenance").asString();
            if (layout.split().equals(LayoutPack.HELD_OUT)) {
                assertThat(provenance).as(file + ": no authored answer for a held-out layout").isEqualTo("recorded");
            }
            cases++;
            byProvenance.merge(provenance, 1, Integer::sum);
            List<TemplateDraft> answers = TemplateDraftFixtures.finals(fixture);
            TemplateDraftFixtures.Run run = TemplateDraftFixtures.run(layout, answers);
            assertThat(fixture.get("promptVersion").asString()).as(file + " is stale")
                    .isEqualTo(TemplateDraftPrompts.PROMPT_VERSION);
            assertThat(run.prompts()).hasSize(answers.size());
            for (int i = 0; i < answers.size(); i++) {
                assertThat(AiHashes.requestSha256(run.prompts().get(i))).as(file + " turn " + (i + 1))
                        .isEqualTo(fixture.get("turns").get(i).get("requestSha256").asString());
            }
            List<String> verdicts = run.outcome().outcomes().stream().map(Enum::name).toList();
            if (fixture.path("expected").has("turnVerdicts")) {
                List<String> expected = new ArrayList<>();
                fixture.at("/expected/turnVerdicts").forEach(v -> expected.add(v.asString()));
                if (!expected.equals(verdicts)) {
                    regressions.add(layout.id() + " expected " + expected + " got " + verdicts);
                }
            }
            if (run.outcome().dsl() != null) {
                assertThat(layout.truth().unsolvable()).as(layout.id() + " has no verifiable template").isNull();
                assertThat(run.outcome().method().name()).isEqualTo(layout.truth().oracleMethod());
                if (!layout.truth().canonicalLinesSha256().equals(DevDrafts.canonicalSha(layout, run.outcome().kind(),
                        run.outcome().dsl()))) {
                    regressions.add(layout.id() + " accepted, but its lines differ from the truth");
                }
            }
        }
        Map<String, Object> artifact = new LinkedHashMap<>();
        artifact.put("useCase", "template-draft");
        artifact.put("cases", cases);
        artifact.put("byProvenance", byProvenance);
        artifact.put("verdictRegressions", regressions.size());
        artifact.put("label", byProvenance.containsKey("recorded") ? "replay of dev fixtures and recordings"
                : "replay of authored dev fixtures: tests the validators, not the model");
        Path target = Path.of("target/artifacts/eval-replay-template-draft.json");
        Files.createDirectories(target.getParent());
        Files.writeString(target, TemplateDraftFixtures.JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(artifact));
        assertThat(regressions).isEmpty();
        assertThat(cases).isGreaterThanOrEqualTo(4);
    }

    @Test
    void theHerosAiTemplateReadsTheSameLinesAsTheManualOne() throws Exception {
        LayoutPack.Layout hero = DevDrafts.dev(DevDrafts.HERO).layout();
        JsonNode expected = json(TemplateDraftFixtures.eval().resolve("hero.expected.json"));
        var outcome = TemplateDraftFixtures.run(hero, TemplateDraftFixtures.finals(
                TemplateDraftFixtures.read(hero))).outcome();
        var manual = app.mizan.intake.internal.template.TemplateDslCodec.read(
                json(TemplateDraftFixtures.eval().resolve("hero.manual-dsl.json")));
        assertThat(AiHashes.sha256(hero.bytes())).isEqualTo(expected.get("sha256").asString());
        assertThat(List.of(DevDrafts.canonicalSha(hero, outcome.kind(), outcome.dsl()),
                DevDrafts.canonicalSha(hero, outcome.kind(), manual)))
                .containsOnly(expected.get("canonicalLinesSha256").asString());
        assertThat(outcome.method().name()).isEqualTo(expected.get("oracleMethod").asString());
    }

    @Test
    void theHerosFirstTurnIsRefusedOnItsNegativeNets() throws Exception {
        LayoutPack.Layout hero = DevDrafts.dev(DevDrafts.HERO).layout();
        var events = TemplateDraftFixtures.run(hero, TemplateDraftFixtures.finals(
                TemplateDraftFixtures.read(hero))).events();
        assertThat(events.stream().filter(e -> e.kind() == app.mizan.ai.AiTraceKind.REJECTED)
                .map(e -> String.valueOf(e.payload().get("offendingValue")))).contains("(٢٢٫٩٦)");
    }

    private static List<Path> files() throws Exception {
        List<Path> files = new ArrayList<>();
        for (Path directory : List.of(TemplateDraftFixtures.DIRECTORY,
                TemplateDraftFixtures.eval().resolve("recordings"))) {
            if (Files.isDirectory(directory)) {
                try (Stream<Path> walk = Files.walk(directory)) {
                    walk.filter(p -> p.toString().endsWith(".json")).sorted().forEach(files::add);
                }
            }
        }
        return files;
    }

    private static LayoutPack.Layout layout(String id) {
        return DevDrafts.layouts().stream().filter(l -> l.id().equals(id)).findFirst().orElseThrow();
    }

    private static JsonNode json(Path path) throws Exception {
        return TemplateDraftFixtures.JSON.readTree(Files.readString(path));
    }
}
