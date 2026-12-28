package app.mizan.intake.ai;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ai.AiCallContext;
import app.mizan.ai.AiCallMeta;
import app.mizan.ai.AiEffort;
import app.mizan.ai.AiGateway;
import app.mizan.ai.AiHashes;
import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiRequest;
import app.mizan.ai.AiResult;
import app.mizan.ai.AiTraceKind;
import app.mizan.ai.AiUseCase;
import app.mizan.ai.eval.Wilson;
import app.mizan.intake.IntakeTestKit;
import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.tenancy.TestTenants;
import app.mizan.seed.generator.LayoutPack;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;

/**
 * Feature A on the real model (r3.md 6.3); the owner runs it through {@code scripts/eval-live.sh} with
 * {@code -Deval.useCase=template-draft -Deval.split=heldout|dev}. It costs money, needs a credential and has never been
 * run by the build. Every run writes a result file, a bad one too.
 */
@Tag("eval-live")
@EnabledIfSystemProperty(named = "eval.useCase", matches = "template-draft")
@DisabledIfEnvironmentVariable(named = "CI", matches = ".+")
@PlatformServicesTest
@TestPropertySource(properties = {"app.ai.mode=live", "app.ai.model=${eval.model:claude-opus-5-5}"})
class TemplateDraftEvalLiveIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    AiGateway gateway;

    @Test
    void run() throws Exception {
        String split = System.getProperty("eval.split", LayoutPack.HELD_OUT);
        String model = System.getProperty("eval.model", "claude-opus-5-5");
        List<LayoutPack.Layout> layouts = DevDrafts.layouts().stream().filter(l -> l.split().equals(split)).toList();
        if (split.equals(LayoutPack.HELD_OUT)) {
            Map<String, String> lock = new TreeMap<>();
            for (JsonNode item : TemplateDraftFixtures.JSON.readTree(Files.readString(
                    TemplateDraftFixtures.eval().resolve("heldout.lock.json"))).get("items")) {
                lock.put(item.get("itemId").asString(), item.get("fileSha256").asString());
            }
            Map<String, String> current = new TreeMap<>();
            layouts.forEach(l -> current.put(l.id(), AiHashes.sha256(l.bytes())));
            assertThat(current).as("the held-out set is the frozen one").isEqualTo(lock);
        }
        IntakeTestKit kit = new IntakeTestKit(context, TestSandbox.create(mvc));
        TestTenants.owner().sql("update tenant set ai_enabled = true where id = :t").param("t", kit.tenant()).update();

        List<Map<String, Object>> items = new ArrayList<>();
        Map<String, Integer> answered = new TreeMap<>();
        int accepted = 0;
        int exact = 0;
        int solvable = 0;
        int falseAccepts = 0;
        long total = 0;
        boolean costKnown = true;
        for (LayoutPack.Layout layout : layouts) {
            List<AiCallMeta> metas = new ArrayList<>();
            var outcome = kit.system(() -> ask(kit, layout, metas));
            boolean ok = outcome.dsl() != null;
            boolean same = ok && layout.truth().unsolvable() == null && layout.truth().canonicalLinesSha256()
                    .equals(DevDrafts.canonicalSha(layout, outcome.kind(), outcome.dsl()));
            solvable += layout.truth().unsolvable() == null ? 1 : 0;
            accepted += ok && layout.truth().unsolvable() == null ? 1 : 0;
            falseAccepts += ok && layout.truth().unsolvable() != null ? 1 : 0;
            exact += same ? 1 : 0;
            costKnown &= metas.stream().allMatch(m -> m.costUsdMicros() != null);
            long cost = metas.stream().filter(m -> m.costUsdMicros() != null).mapToLong(AiCallMeta::costUsdMicros).sum();
            total += cost;
            metas.stream().filter(m -> m.answeredModel() != null)
                    .forEach(m -> answered.merge(m.answeredModel(), 1, Integer::sum));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("itemId", layout.id());
            item.put("verdict", ok ? "ACCEPTED" : "NOT_ACCEPTED");
            item.put("failure", outcome.failure());
            item.put("oracleMethod", ok ? outcome.method().name() : null);
            item.put("exact", same);
            item.put("turns", metas.size());
            item.put("costUsdMicros", costKnown ? cost : null);
            items.add(item);
        }
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("accepted", Wilson.of(accepted, solvable).toJson());
        metrics.put("exact", Wilson.of(exact, solvable).toJson());
        metrics.put("falseAcceptOnUnsolvable", Wilson.of(falseAccepts, layouts.size() - solvable).toJson());
        Map<String, Object> cost = new LinkedHashMap<>();
        cost.put("totalUsdMicros", costKnown ? total : null);
        cost.put("perAcceptedUsdMicros", costKnown && accepted > 0 ? total / accepted : null);
        Map<String, Object> result = new LinkedHashMap<>();
        String date = LocalDate.now(ZoneOffset.UTC).toString();
        result.put("useCase", "template-draft");
        result.put("split", split);
        result.put("model", model);
        result.put("answeredModels", answered);
        result.put("effort", "high");
        result.put("promptVersion", TemplateDraftPrompts.PROMPT_VERSION);
        result.put("date", date);
        result.put("commit", System.getProperty("eval.commit"));
        result.put("hardware", Map.of("os", System.getProperty("os.name"), "cpus",
                Runtime.getRuntime().availableProcessors()));
        result.put("items", items);
        result.put("metrics", metrics);
        result.put("cost", cost);
        result.put("baseline", null);
        Path file = TemplateDraftFixtures.eval().resolveSibling("results").resolve(date + "-" + model
                + "-high-template-draft" + (split.equals(LayoutPack.HELD_OUT) ? "" : "-" + split) + ".json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, TemplateDraftFixtures.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(result)
                .replace("\r\n", "\n") + "\n");
    }

    private TemplateDraftEngine.Outcome ask(IntakeTestKit kit, LayoutPack.Layout layout, List<AiCallMeta> metas) {
        UUID correlation = UUID.randomUUID();
        return TemplateDraftEngine.run(DevDrafts.mask(layout), layout.bytes(), null, (prompt, turn) -> {
            AiResult<TemplateDraft> answer = gateway.call(new AiRequest<>(new AiCallContext(kit.tenant(),
                    kit.sandbox.entityId(), AiUseCase.TEMPLATE_DRAFT, TemplateDraftPrompts.scenarioKey(layout.bytes()),
                    TemplateDraftPrompts.PROMPT_VERSION, correlation, turn, kit.sandbox.user(TestSandbox.ANALYST),
                    TemplateDraftService.SUBJECT_TYPE, null), prompt, TemplateDraft.class, AiEffort.HIGH, 16_000,
                    TemplateDraft::none));
            metas.add(answer.meta());
            return answer;
        }, (kind, dsl) -> DevDrafts.oracle(layout, kind, dsl), new TemplateDraftEngine.Listener() {
            @Override
            public void trace(AiTraceKind kind, String actor, Map<String, Object> payload) {
            }

            @Override
            public void verdict(AiResult<TemplateDraft> call, AiOutcome verdict, String detail) {
            }
        });
    }
}
