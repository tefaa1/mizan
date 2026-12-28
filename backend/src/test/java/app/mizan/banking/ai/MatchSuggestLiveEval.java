package app.mizan.banking.ai;

import static app.mizan.platform.tenancy.TestTenants.asSystem;

import app.mizan.ai.AiCallContext;
import app.mizan.ai.AiEffort;
import app.mizan.ai.AiGateway;
import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiRequest;
import app.mizan.ai.AiResult;
import app.mizan.ai.AiUseCase;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.ai.TenantAiSwitch;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The owner's live run of feature B and its pre-registered gate (r3.md 6.2). It bills a real model, so it exists only
 * with {@code -Deval.useCase=match-suggest} and {@code -Deval.confirm=yes} (scripts/eval-live.sh); it has never been run
 * by a build.
 */
@Tag("eval-live")
@EnabledIfSystemProperty(named = "eval.confirm", matches = "yes")
@EnabledIfSystemProperty(named = "eval.useCase", matches = "match-suggest")
@PlatformDataTest
@TestPropertySource(properties = {"app.ai.mode=live", "app.ai.model=${eval.model:claude-opus-5-5}",
        "app.ai.features.match-suggest.enabled=true", "app.ai.budget.use-case-monthly-usd.match-suggest=25",
        "app.ai.budget.tenant-monthly-usd=25"})
class MatchSuggestLiveEval {

    @Autowired
    MockMvc mvc;
    @Autowired
    AiGateway gateway;
    @Autowired
    TenantAiSwitch tenantSwitch;
    @Autowired
    PlatformTransactionManager transactionManager;

    @Test
    void scoreTheSplit() {
        String split = System.getProperty("eval.split", "heldout");
        String model = System.getProperty("eval.model", "claude-opus-5-5");
        AiEffort effort = AiEffort.MEDIUM;
        HeldOutLock.verify(split);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        TestSandbox sandbox = TestSandbox.create(mvc);
        asSystem(tx, sandbox.tenantId(), s -> {
            tenantSwitch.set(sandbox.tenantId(), true);
            return null;
        });
        MatchEval live = new MatchEval();
        MatchEval pipeline = new MatchEval();
        MatchEval rule = new MatchEval();
        List<Map<String, Object>> items = new ArrayList<>();
        Map<String, Integer> answered = new TreeMap<>();
        long cost = 0;
        boolean costKnown = true;
        for (Map.Entry<String, JsonNode> e : EvalFiles.items(split).entrySet()) {
            Leftovers batch = Batches.evalItem(e.getValue());
            var prompt = MatchSuggestPrompt.build(batch);
            AiResult<MatchSuggestions> answer = asSystem(tx, sandbox.tenantId(), s -> gateway.call(new AiRequest<>(
                    new AiCallContext(sandbox.tenantId(), sandbox.entityId(), AiUseCase.MATCH_SUGGEST,
                            MatchSuggestPrompt.scenarioKey(prompt), MatchSuggestPrompt.VERSION, UUID.randomUUID(), 1,
                            sandbox.user(TestSandbox.ANALYST), "BANK_LINE", null), prompt, MatchSuggestions.class,
                    effort, 16000, () -> OfflineBaseline.answer(batch))));
            // no answer (refusal, max tokens, error) counts as no suggestion, never as the baseline's
            boolean ok = answer.meta().outcome() == AiOutcome.OK && answer.value() != null;
            var verdict = ok ? SuggestionValidators.check(answer.value(), batch).verdicts().getFirst() : null;
            Set<String> chosen = verdict == null ? Set.of() : MatchEval.valid(verdict);
            boolean correct = live.add(e.getValue(), chosen);
            pipeline.add(e.getValue(), MatchEval.pipeline(batch, Batches.evalUniverse(e.getValue())));
            rule.add(e.getValue(), MatchEval.valid(SuggestionValidators.check(OfflineBaseline.answer(batch), batch)
                    .verdicts().getFirst()));
            answered.merge(String.valueOf(answer.meta().answeredModel()), 1, Integer::sum);
            Long micros = answer.meta().costUsdMicros();
            costKnown &= micros != null;
            cost += micros == null ? 0 : micros;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("itemId", e.getKey());
            item.put("verdict", verdict == null ? answer.meta().outcome().name() : verdict.state().name());
            item.put("reason", verdict == null ? answer.meta().detail() : verdict.reason());
            item.put("correct", correct);
            item.put("costUsdMicros", micros);
            items.add(item);
        }

        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("useCase", "match-suggest");
        result.put("split", split);
        result.put("model", model);
        result.put("answeredModels", answered);
        result.put("effort", "medium");
        result.put("promptVersion", MatchSuggestPrompt.VERSION);
        result.put("date", today.toString());
        result.put("commit", System.getProperty("eval.commit", "unknown"));
        result.put("hardware", Map.of("os", System.getProperty("os.name"), "cpus",
                Runtime.getRuntime().availableProcessors()));
        result.put("items", items);
        result.put("metrics", live.metrics());
        Map<String, Object> costs = new LinkedHashMap<>();
        costs.put("totalUsdMicros", costKnown ? cost : null);
        costs.put("perCorrectUsdMicros", costKnown && live.correct() > 0 ? cost / live.correct() : null);
        result.put("cost", costs);
        result.put("baseline", Map.of("deterministicPipeline", pipeline.metrics(), "narrationRule", rule.metrics()));
        result.put("gate", split.equals("heldout") ? gate(live, pipeline, rule) : null);
        EvalFiles.write(resultFile(today + "-" + model + "-medium-match-suggest" + (split.equals("heldout") ? ""
                : "-" + split)), EvalFiles.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(result));
    }

    static Map<String, Object> gate(MatchEval live, MatchEval pipeline, MatchEval rule) {
        boolean lift = live.coverageRate() - pipeline.coverageRate() >= 0.10;
        boolean precision = live.precisionRate() >= pipeline.precisionRate() && live.precisionLower() >= 0.90;
        boolean unsolvable = live.falseOnUnsolvable() == 0;
        boolean ruleWins = live.coverageRate() - rule.coverageRate() <= 0.05
                && rule.precisionRate() >= live.precisionRate();
        Map<String, Object> gate = new LinkedHashMap<>();
        gate.put("coverageLift", lift);
        gate.put("precisionOk", precision);
        gate.put("unsolvableOk", unsolvable);
        gate.put("decision", ruleWins ? "SHIP_THE_RULE" : lift && precision && unsolvable ? "ON" : "OFF");
        return gate;
    }

    /** Append-only: a second run of the day gets its own file. */
    private static Path resultFile(String name) {
        Path dir = EvalFiles.root().resolveSibling("results");
        Path file = dir.resolve(name + ".json");
        for (int n = 2; java.nio.file.Files.exists(file); n++) {
            file = dir.resolve(name + "-" + n + ".json");
        }
        return file;
    }
}
