package app.mizan.intake.ai;

import app.mizan.ai.AiCallMeta;
import app.mizan.ai.AiEffort;
import app.mizan.ai.AiHashes;
import app.mizan.ai.AiMode;
import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiPrompt;
import app.mizan.ai.AiProvenance;
import app.mizan.ai.AiResult;
import app.mizan.ai.AiTraceKind;
import app.mizan.ai.AiUsage;
import app.mizan.seed.generator.LayoutPack;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Runs the engine in memory on given or replayed answers and records what it built and reported. */
final class TemplateDraftFixtures {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Path DIRECTORY = Path.of("src/main/resources/ai-fixtures/template-draft");
    static final String AUTHOR = "R3 intake lane (hand-written; no model produced this)";

    record Event(AiTraceKind kind, Map<String, Object> payload) {
    }

    record Run(TemplateDraftEngine.Outcome outcome, List<AiPrompt> prompts, List<Event> events) {
    }

    private TemplateDraftFixtures() {
    }

    /** The uploads of the demo carry no kind; the service passes null too. */
    static Run run(LayoutPack.Layout layout, List<TemplateDraft> answers) {
        List<AiPrompt> prompts = new ArrayList<>();
        List<Event> events = new ArrayList<>();
        TemplateDraftEngine.Outcome outcome = TemplateDraftEngine.run(DevDrafts.mask(layout), layout.bytes(), null,
                (prompt, turn) -> {
                    prompts.add(prompt);
                    return new AiResult<>(answers.get(turn - 1), meta(AiOutcome.OK));
                }, (kind, dsl) -> DevDrafts.oracle(layout, kind, dsl),
                new TemplateDraftEngine.Listener() {
                    @Override
                    public void trace(AiTraceKind kind, String actor, Map<String, Object> payload) {
                        events.add(new Event(kind, payload));
                    }

                    @Override
                    public void verdict(AiResult<TemplateDraft> call, AiOutcome verdict, String detail) {
                    }
                });
        return new Run(outcome, prompts, events);
    }

    static AiCallMeta meta(AiOutcome outcome) {
        return new AiCallMeta(UUID.randomUUID(), UUID.randomUUID(), AiMode.MOCK, AiProvenance.AUTHORED, "test", "test",
                false, AiEffort.HIGH, new AiUsage(null, null, null, null, null), 0, "end_turn", null, outcome, null,
                null, "Hand-authored fixture");
    }

    /** {@code eval/template-draft} at the repository root, also from a copy of the backend below it. */
    static Path eval() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            if (Files.isDirectory(p.resolve("eval/template-draft"))) {
                return p.resolve("eval/template-draft");
            }
        }
        throw new IllegalStateException("No eval/template-draft above " + Path.of("").toAbsolutePath());
    }

    static Path path(LayoutPack.Layout layout) {
        return DIRECTORY.resolve(TemplateDraftPrompts.scenarioKey(layout.bytes()) + ".json");
    }

    static JsonNode read(LayoutPack.Layout layout) throws IOException {
        return JSON.readTree(Files.readString(path(layout)));
    }

    static List<TemplateDraft> finals(JsonNode fixture) {
        List<TemplateDraft> drafts = new ArrayList<>();
        fixture.get("turns").forEach(turn -> drafts.add(JSON.treeToValue(turn.get("final"), TemplateDraft.class)));
        return drafts;
    }

    /** The fixture document of an authored run (r3.md 3.4). */
    static Map<String, Object> document(LayoutPack.Layout layout, List<TemplateDraft> answers, Run run) {
        List<Map<String, Object>> turns = new ArrayList<>();
        for (int i = 0; i < run.prompts().size(); i++) {
            Map<String, Object> turn = new LinkedHashMap<>();
            turn.put("turn", i + 1);
            turn.put("requestSha256", AiHashes.requestSha256(run.prompts().get(i)));
            turn.put("stopReason", "end_turn");
            turn.put("final", answers.get(i));
            turns.add(turn);
        }
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("useCase", "template-draft");
        document.put("scenarioKey", TemplateDraftPrompts.scenarioKey(layout.bytes()));
        document.put("promptVersion", TemplateDraftPrompts.PROMPT_VERSION);
        document.put("provenance", "authored");
        document.put("authoredBy", AUTHOR);
        document.put("recordedWith", null);
        document.put("evalItem", layout.id());
        document.put("turns", turns);
        document.put("usage", null);
        document.put("expected", Map.of("turnVerdicts", run.outcome().outcomes().stream().map(Enum::name).toList()));
        return document;
    }
}
