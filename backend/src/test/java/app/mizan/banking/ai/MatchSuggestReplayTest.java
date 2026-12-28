package app.mizan.banking.ai;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ai.AiHashes;
import app.mizan.ai.AiPrompt;
import app.mizan.banking.ai.MatchSuggestions.Decision;
import app.mizan.banking.ai.MatchSuggestions.Evidence;
import app.mizan.banking.ai.MatchSuggestions.EvidenceSource;
import app.mizan.banking.ai.MatchSuggestions.LineSuggestion;
import app.mizan.banking.ai.MatchSuggestions.MatchType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Replay evals of feature B (r3.md 6.3): stored answers go through the real finder and validators again. Authored
 * answers exist for dev items only and test the validators, not a model; live recordings are replayed when present.
 */
@Tag("eval")
class MatchSuggestReplayTest {

    @Test
    void storedAnswersKeepTheirVerdicts() throws IOException {
        Map<String, JsonNode> dev = EvalFiles.items("dev");
        Map<String, Integer> byProvenance = new LinkedHashMap<>();
        List<String> regressions = new ArrayList<>();

        JsonNode authored = EvalFiles.JSON.readTree(EvalFiles.read(EvalFiles.root().resolve("authored/dev.json")));
        assertThat(authored.get("provenance").asString()).isEqualTo("authored");
        for (JsonNode c : authored.get("cases")) {
            String id = c.get("itemId").asString();
            assertThat(dev).as("authored answers exist for dev items only").containsKey(id);
            Leftovers batch = Batches.evalItem(dev.get(id));
            compare(id, SuggestionValidators.check(answer(c, batch), batch), c.get("expected"), regressions);
            byProvenance.merge("authored", 1, Integer::sum);
        }
        Map<String, Leftovers> batches = new LinkedHashMap<>();
        for (String split : List.of("dev", "heldout")) {
            EvalFiles.items(split).values().forEach(i -> {
                Leftovers batch = Batches.evalItem(i);
                batches.put(MatchSuggestPrompt.scenarioKey(MatchSuggestPrompt.build(batch)), batch);
            });
        }
        for (Path file : recordings()) {
            JsonNode recording = EvalFiles.JSON.readTree(EvalFiles.read(file));
            String key = recording.get("scenarioKey").asString();
            Leftovers batch = batches.get(key);
            if (batch == null) {
                regressions.add(file.getFileName() + ": no eval item builds this request any more");
                continue;
            }
            AiPrompt prompt = MatchSuggestPrompt.build(batch);
            JsonNode turn = recording.get("turns").get(0);
            if (!AiHashes.requestSha256(prompt).equals(turn.get("requestSha256").asString())) {
                regressions.add(file.getFileName() + ": stale request hash");
            } else if (turn.hasNonNull("final")) {
                compare(key, SuggestionValidators.check(EvalFiles.JSON.treeToValue(turn.get("final"),
                        MatchSuggestions.class), batch), recording.path("expected"), regressions);
            }
            byProvenance.merge(recording.get("provenance").asString(), 1, Integer::sum);
        }

        Map<String, Object> artifact = new LinkedHashMap<>();
        artifact.put("useCase", "match-suggest");
        artifact.put("label", byProvenance.keySet().equals(java.util.Set.of("authored"))
                ? "replay of authored dev fixtures: tests the validators, not the model" : "replay of stored answers");
        artifact.put("cases", byProvenance.values().stream().mapToInt(Integer::intValue).sum());
        artifact.put("byProvenance", byProvenance);
        artifact.put("verdictRegressions", regressions.size());
        EvalFiles.write(Path.of("target/artifacts/eval-replay-match-suggest.json"),
                EvalFiles.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(artifact));
        assertThat(regressions).isEmpty();
    }

    /** The bar a model has to beat; computed, never typed (r3.md 6.2). No model is involved. */
    @Test
    void theDeterministicBaselinesAreScoredOnBothSplits() {
        Map<String, Object> artifact = new LinkedHashMap<>();
        for (String split : List.of("dev", "heldout")) {
            HeldOutLock.verify(split);
            MatchEval pipeline = new MatchEval();
            MatchEval rule = new MatchEval();
            EvalFiles.items(split).values().forEach(item -> {
                Leftovers batch = Batches.evalItem(item);
                pipeline.add(item, MatchEval.pipeline(batch, Batches.evalUniverse(item)));
                rule.add(item, MatchEval.valid(SuggestionValidators.check(OfflineBaseline.answer(batch), batch)
                        .verdicts().getFirst()));
            });
            artifact.put(split, Map.of("deterministicPipeline", pipeline.metrics(), "narrationRule", rule.metrics()));
            assertThat(rule.falseOnUnsolvable()).isZero();
        }
        EvalFiles.write(Path.of("target/artifacts/eval-baseline-match-suggest.json"),
                EvalFiles.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(artifact));
    }

    private static List<Path> recordings() throws IOException {
        Path dir = EvalFiles.root().resolve("recordings");
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(f -> f.toString().endsWith(".json")).sorted().toList();
        }
    }

    private static void compare(String id, SuggestionValidators.Result result, JsonNode expected,
            List<String> regressions) {
        if (!expected.has("state")) {
            return; // a raw recording: its verdict is not stated, only its request and shape are checked
        }
        SuggestionValidators.Verdict v = result.verdicts().getFirst();
        String was = expected.get("state").asString() + "/"
                + (expected.hasNonNull("reason") ? expected.get("reason").asString() : null);
        if (!was.equals(v.state() + "/" + v.reason())) {
            regressions.add(id + ": expected " + was + ", was " + v.state() + "/" + v.reason());
        }
    }

    private static MatchSuggestions answer(JsonNode c, Leftovers batch) {
        List<String> handles = new ArrayList<>();
        c.get("candidates").forEach(ref -> batch.candidates().forEach((handle, item) -> {
            if (item.statementRef().equals(ref.asString())) {
                handles.add(handle);
            }
        }));
        List<Evidence> evidence = new ArrayList<>();
        c.get("quotes").forEach(q -> evidence.add(new Evidence(EvidenceSource.NARRATION, "", q.asString())));
        return new MatchSuggestions(List.of(new LineSuggestion("L1", Decision.valueOf(c.get("decision").asString()),
                handles, MatchType.valueOf(c.get("matchType").asString()), evidence)));
    }
}
