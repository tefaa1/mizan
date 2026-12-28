package app.mizan.banking.ai;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ai.AiHashes;
import app.mizan.ai.AiPrompt;
import app.mizan.banking.ai.MatchSuggestions.Decision;
import app.mizan.banking.ai.MatchSuggestions.Evidence;
import app.mizan.banking.ai.MatchSuggestions.EvidenceSource;
import app.mizan.banking.ai.MatchSuggestions.LineSuggestion;
import app.mizan.banking.ai.MatchSuggestions.MatchType;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The committed prompt examples and the hero fixture are exactly what the current code builds: a prompt, finder or masking
 * change that leaves them stale fails here. After such a change run it with {@code -Dmatch-suggest.write=true}, twice when
 * the examples changed (the prompt version is read at class load), and review the diff. The answers below are
 * hand-written; no model produced them.
 */
class MatchSuggestFixturesTest {

    private static final boolean WRITE = Boolean.getBoolean("match-suggest.write");
    private static final Path FEW_SHOTS = Path.of("src/main/resources/ai-prompts/match-suggest/v1/fewshots.json");

    /** The hero batch's hand-written answer (r3.md 5.8). */
    static MatchSuggestions heroAnswer() {
        return new MatchSuggestions(List.of(
                suggest("L1", List.of("C2"), MatchType.COUNTERPARTY_ALIAS, "نايل إكسبريس"),
                suggest("L2", List.of("C1"), MatchType.COUNTERPARTY_ALIAS, "نيل اكسبرس"),
                suggest("L3", List.of("C3", "C4"), MatchType.NARRATION_REFERENCES_BATCH, "18-19 نوفمبر",
                        "26-30 نوفمبر"),
                none("L4")));
    }

    /** Dev items only; a held-out item never appears in a prompt (r3.md 6.1). */
    private static Map<String, MatchSuggestions> examples() {
        Map<String, MatchSuggestions> examples = new LinkedHashMap<>();
        examples.put("B-D023", one(suggest("L1", List.of(), MatchType.COUNTERPARTY_ALIAS, "نايل اكسبريس")));
        examples.put("B-D028", one(suggest("L1", List.of(), MatchType.NARRATION_REFERENCES_BATCH, "4 إلى 6 سبتمبر",
                "7 إلى 10 سبتمبر")));
        examples.put("B-D033", one(none("L1")));
        return examples;
    }

    @Test
    void theFewShotsAreDevItemsWithTheirTruth() {
        Map<String, JsonNode> dev = EvalFiles.items("dev");
        List<Map<String, Object>> examples = new ArrayList<>();
        examples().forEach((itemId, answer) -> {
            Leftovers batch = Batches.evalItem(dev.get(itemId));
            MatchSuggestions truth = withTruth(answer, batch, dev.get(itemId));
            assertThat(SuggestionValidators.check(truth, batch).valid())
                    .as(itemId).isEqualTo((int) truth.lines().stream()
                            .filter(l -> l.decision() == Decision.SUGGEST).count());
            Map<String, Object> example = new LinkedHashMap<>();
            example.put("itemId", itemId);
            example.put("input", EvalFiles.JSON.readTree(MatchSuggestPrompt.userContent(batch)));
            example.put("output", truth);
            examples.add(example);
        });
        String expected = EvalFiles.JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(Map.of("examples", examples)).replace("\r\n", "\n") + "\n";
        if (WRITE) {
            EvalFiles.write(FEW_SHOTS, expected);
        }
        assertThat(EvalFiles.read(FEW_SHOTS)).isEqualTo(expected);
    }

    @Test
    void theHeroFixtureAnswersTheCurrentHeroRequest() {
        AiPrompt prompt = MatchSuggestPrompt.build(Batches.hero());
        Map<String, Object> turn = new LinkedHashMap<>();
        turn.put("turn", 1);
        turn.put("requestSha256", AiHashes.requestSha256(prompt));
        turn.put("stopReason", "end_turn");
        turn.put("final", heroAnswer());
        Map<String, Object> fixture = new LinkedHashMap<>();
        fixture.put("useCase", "match-suggest");
        fixture.put("scenarioKey", MatchSuggestPrompt.scenarioKey(prompt));
        fixture.put("promptVersion", MatchSuggestPrompt.VERSION);
        fixture.put("provenance", "authored");
        fixture.put("authoredBy", "R3 banking lane (hand-written; no model produced this)");
        fixture.put("recordedWith", null);
        fixture.put("turns", List.of(turn));
        fixture.put("usage", null);
        fixture.put("expected", Map.of("turnVerdicts", List.of("OK")));
        String expected = EvalFiles.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(fixture)
                .replace("\r\n", "\n") + "\n";
        Path file = Path.of("src/main/resources/ai-fixtures/match-suggest",
                MatchSuggestPrompt.scenarioKey(prompt) + ".json");
        if (WRITE) {
            EvalFiles.write(file, expected);
        }
        assertThat(file).exists();
        assertThat(EvalFiles.read(file)).isEqualTo(expected);
    }

    @Test
    void theAnswerSurvivesJson() {
        MatchSuggestions answer = heroAnswer();
        assertThat(EvalFiles.JSON.readValue(EvalFiles.JSON.writeValueAsString(answer), MatchSuggestions.class))
                .isEqualTo(answer);
    }

    private static MatchSuggestions withTruth(MatchSuggestions answer, Leftovers batch, JsonNode item) {
        List<String> handles = new ArrayList<>();
        batch.candidates().forEach((handle, candidate) -> {
            for (JsonNode key : item.get("truth").get("settlesStatementKeys")) {
                if (candidate.itemKey().equals("REMIT:" + key.asString())) {
                    handles.add(handle);
                }
            }
        });
        LineSuggestion l = answer.lines().getFirst();
        return one(new LineSuggestion(l.line(), l.decision(), handles, l.matchType(), l.evidence()));
    }

    private static MatchSuggestions one(LineSuggestion line) {
        return new MatchSuggestions(List.of(line));
    }

    static LineSuggestion suggest(String line, List<String> candidates, MatchType type, String... quotes) {
        return new LineSuggestion(line, Decision.SUGGEST, candidates, type, List.of(quotes).stream()
                .map(q -> new Evidence(EvidenceSource.NARRATION, "", q)).toList());
    }

    static LineSuggestion none(String line) {
        return new LineSuggestion(line, Decision.NO_SUGGESTION, List.of(), MatchType.NONE, List.of());
    }
}
