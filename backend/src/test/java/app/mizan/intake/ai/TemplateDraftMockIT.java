package app.mizan.intake.ai;

import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.IntakeTestKit;
import app.mizan.intake.StatementKind;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.web.IntakePermissions;
import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.security.DemoBrowser;
import app.mizan.platform.tenancy.TestTenants;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Feature A end to end on the authored fixture (r3.md 4.8, 7.2), and no AI after the activation (4.1 step 7). */
@PlatformServicesTest
@TestPropertySource(properties = {"app.ai.mode=mock", "app.ai.mock.latency-ms.min=0", "app.ai.mock.latency-ms.max=0",
        "app.ai.mock.prefer=authored"})
class TemplateDraftMockIT {

    static final String NILE_V2 = "nile-statement-2026-11-26.xlsx";

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JsonMapper json;

    IntakeTestKit kit;

    @BeforeEach
    void sandbox() {
        kit = new IntakeTestKit(context, TestSandbox.create(mvc));
        kit.installSeedTemplates();
        TestTenants.owner().sql("update tenant set ai_enabled = true where id = :t").param("t", kit.tenant()).update();
    }

    @Test
    void theHeroFileIsDraftedRepairedActivatedAndReadWithoutAiAfterwards() throws Exception {
        FileRow file = kit.process(NILE_V2);
        assertThat(file.state()).isEqualTo(ImportFileState.NEEDS_MAPPING);

        JsonNode accepted = draft(file.id(), 202);
        UUID correlation = UUID.fromString(accepted.at("/correlationId").asString());
        assertThat(accepted.at("/state").asString()).isEqualTo("QUEUED");
        assertThat(draft(file.id(), 409).at("/code").asString()).isEqualTo("draft_in_progress");
        kit.runJobs();

        JsonNode detail = detail(file.id());
        assertThat(detail.at("/aiDraft/state").asString()).as(detail.at("/aiDraft").toString()).isEqualTo("DRAFTED");
        assertThat(detail.at("/aiDraft/provenance").asString()).isEqualTo("AUTHORED");
        assertThat(detail.at("/drafts").size()).isEqualTo(1);
        UUID template = UUID.fromString(detail.at("/drafts/0/id").asString());
        JsonNode expected = json.readTree(java.nio.file.Files.readString(
                TemplateDraftFixtures.eval().resolve("hero.expected.json")));
        assertThat(detail.toString()).contains(expected.at("/canonicalLinesSha256").asString()).contains("AI_DRAFT");
        assertThat(kit.template(template).source().name()).isEqualTo("AI_DRAFT");
        assertThat(kit.template(template).aiCorrelationId()).isEqualTo(correlation);

        assertThat(strings("select outcome from ai.ai_call where correlation_id = :id order by turn", correlation))
                .containsExactly("REJECTED_BY_VALIDATOR", "OK");
        List<String> trace = strings("select kind || coalesce(' ' || (payload ->> 'name') || ' ' "
                + "|| (payload ->> 'passed'), '') || coalesce(' ' || (payload ->> 'to'), '') "
                + "from ai.ai_trace_event where correlation_id = :id order by seq", correlation);
        assertThat(trace).containsSubsequence("INPUT_RECEIVED", "PROMPT_BUILT", "MODEL_TURN_STARTED", "MODEL_OUTPUT",
                "VALIDATOR samples_parse false", "REJECTED", "PROMPT_BUILT", "MODEL_TURN_STARTED", "MODEL_OUTPUT",
                "VALIDATOR samples_parse true", "VALIDATOR oracle true", "STATE_TRANSITION DRAFTED");
        assertThat(strings("select payload::text from ai.ai_trace_event where correlation_id = :id "
                + "and kind = 'REJECTED'", correlation).toString()).contains("(٢٢٫٩٦)").contains("SIGNED");
        assertThat(strings("select actor_kind || ' ' || action from audit_event where tenant_id is not null and data ->> 'correlationId' = :id::text "
                + "order by id", correlation)).contains("AI template.ai_drafted");

        MvcResult activated = mvc.perform(post("/api/templates/{id}/activate", template)
                .header("If-Match", "\"" + kit.template(template).version() + "\"")
                .with(kit.sandbox.as(TestSandbox.ANALYST, IntakePermissions.TEMPLATES_ACTIVATE)).with(xsrf()))
                .andReturn();
        assertThat(activated.getResponse().getStatus()).as(DemoBrowser.body(activated)).isEqualTo(200);
        kit.runJobs();
        assertThat(kit.file(file.id()).state()).isEqualTo(ImportFileState.PUBLISHED);
        assertThat(kit.file(file.id()).templateId()).isEqualTo(template);
        assertThat(calls()).as("the activation and the publishing need no AI").isEqualTo(2);
        assertThat(draft(file.id(), 409).at("/code").asString()).isEqualTo("not_awaiting_mapping");
    }

    @Test
    void anUnknownLayoutFailsWithAReasonAndTheAttemptsAreLimited() throws Exception {
        FileRow file = kit.process("unknown.csv", "شيء,قيمة\nأ,1\nب,2\n".getBytes(StandardCharsets.UTF_8),
                StatementKind.REMITTANCE, null);
        assertThat(file.state()).isEqualTo(ImportFileState.NEEDS_MAPPING);
        for (int attempt = 1; attempt <= 3; attempt++) {
            assertThat(draft(file.id(), 202).at("/attempt").asInt()).isEqualTo(attempt);
            kit.runJobs();
            JsonNode state = detail(file.id()).at("/aiDraft");
            assertThat(state.at("/state").asString()).isEqualTo("FAILED");
            assertThat(state.at("/failure").asString()).isEqualTo("no_proposal");
            assertThat(state.at("/provenance").asString()).isEqualTo("BASELINE");
        }
        assertThat(draft(file.id(), 409).at("/code").asString()).isEqualTo("draft_limit_reached");
    }

    @Test
    void theTenantSwitchStopsIt() throws Exception {
        FileRow file = kit.process(NILE_V2);
        TestTenants.owner().sql("update tenant set ai_enabled = false where id = :t").param("t", kit.tenant()).update();
        assertThat(draft(file.id(), 409).at("/code").asString()).isEqualTo("ai-disabled");
        assertThat(calls()).isZero();
    }

    private long calls() {
        return TestTenants.owner().sql("select count(*) from ai.ai_call where tenant_id = :t")
                .param("t", kit.tenant()).query(Long.class).single();
    }

    private static List<String> strings(String sql, UUID id) {
        return TestTenants.owner().sql(sql).param("id", id).query(String.class).list();
    }

    private JsonNode detail(UUID file) throws Exception {
        return call(get("/api/import-files/{id}", file), 200, IntakePermissions.INTAKE_READ);
    }

    private JsonNode draft(UUID file, int status) throws Exception {
        return call(post("/api/import-files/{id}/template-draft", file)
                .header("Idempotency-Key", UUID.randomUUID().toString()), status, IntakePermissions.TEMPLATES_AUTHOR);
    }

    private JsonNode call(MockHttpServletRequestBuilder request, int status, String permission) throws Exception {
        MvcResult result = mvc.perform(request.with(kit.sandbox.as(TestSandbox.ANALYST, permission)).with(xsrf()))
                .andReturn();
        String body = DemoBrowser.body(result);
        assertThat(result.getResponse().getStatus()).as(body).isEqualTo(status);
        return json.readTree(body);
    }
}
