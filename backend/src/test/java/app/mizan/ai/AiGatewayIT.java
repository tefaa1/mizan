package app.mizan.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.ai.guard.BudgetLedger;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.ai.TenantAiSwitch;
import app.mizan.platform.security.DemoBrowser;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.TestTenants;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.events.Subscription;
import app.mizan.platform.events.RecordingSink;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** The module in mock mode: the switch, the guard, the budgets, one metered row per call and its trace. */
@PlatformDataTest
@TestPropertySource(properties = {"app.ai.mode=mock", "app.ai.mock.latency-ms.max=0",
        "app.ai.features.match-suggest.enabled=false"})
class AiGatewayIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    AiGateway gateway;

    @Autowired
    AiCalls calls;

    @Autowired
    AiGuard guard;

    @Autowired
    TraceSink trace;

    @Autowired
    EventHub hub;

    @Autowired
    BudgetLedger budgets;

    @Autowired
    TenantAiSwitch tenantSwitch;

    private TestSandbox sandbox;
    private RequestPostProcessor admin;

    @BeforeEach
    void sandbox() throws Exception {
        sandbox = TestSandbox.create(mvc);
        admin = sandbox.as(TestSandbox.ADMIN, "admin:settings", "ai:read");
        switchTo(true);
    }

    @Test
    void oneCallIsMeteredTracedAndListed() throws Exception {
        UUID correlation = UUID.randomUUID();
        AiResult<AiTestRequests.Output> result = inTenant(() -> {
            trace.emit(correlation, AiTraceKind.INPUT_RECEIVED, "HUMAN",
                    Map.of("subjectType", "IMPORT_FILE", "entityId", sandbox.entityId()));
            var answer = gateway.call(request(correlation, "unseen layout"));
            calls.recordVerdict(answer.meta().callId(), AiOutcome.REJECTED_BY_VALIDATOR, 1, 0, "samples_parse");
            return answer;
        });

        assertThat(result.meta().badge()).isEqualTo("Offline baseline");
        mvc.perform(get("/api/ai/calls").param("correlationId", correlation.toString()).with(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].outcome").value("REJECTED_BY_VALIDATOR"))
                .andExpect(jsonPath("$.items[0].badge").value("Offline baseline"))
                .andExpect(jsonPath("$.items[0].billed").value(false))
                .andExpect(jsonPath("$.items[0].costUsdMicros").value(nullValue()))
                .andExpect(jsonPath("$.trace.requestedBy.id").value(sandbox.user(TestSandbox.ANALYST).toString()))
                .andExpect(jsonPath("$.trace.events[*].kind", contains("INPUT_RECEIVED", "PROMPT_BUILT",
                        "MODEL_TURN_STARTED", "MODEL_OUTPUT")))
                .andExpect(jsonPath("$.trace.events[*].seq", contains(1, 2, 3, 4)))
                .andExpect(jsonPath("$.trace.events[3].actor").value("RULE"));
        mvc.perform(get("/api/ai/calls").with(admin))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.trace").value(nullValue()))
                .andExpect(jsonPath("$.summary.replayCalls").value(1))
                .andExpect(jsonPath("$.summary.billedUsdMicros").value(0));
        mvc.perform(get("/api/ai/calls").param("correlationId", UUID.randomUUID().toString()).with(admin))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("trace_not_found"));
        mvc.perform(get("/api/ai/calls").with(sandbox.as(TestSandbox.ANALYST)))
                .andExpect(status().isForbidden());

        assertThat(TestTenants.owner().sql("select count(*) from ai.ai_trace_event where correlation_id = :c "
                + "and entity_id = :e").param("c", correlation).param("e", sandbox.entityId())
                .query(Long.class).single()).isEqualTo(4);
    }

    /** The topic reaches users of every entity, so it says that a run has news and never what the news is. */
    @Test
    void theEventStreamCarriesNoTraceText() throws Exception {
        RecordingSink sink = new RecordingSink();
        Subscription subscription = hub.subscribe(sandbox.tenantId(), List.of("ai-trace"), sink);
        try {
            UUID run = UUID.randomUUID();
            inTenant(() -> {
                trace.emit(run, AiTraceKind.REJECTED, "RULE", Map.of("offendingValue", "TRF SECRET NARRATION"));
                return null;
            });
            assertThat(sink.awaitEvent("ai.trace").data()).contains(run.toString(), "\"seq\":1", "REJECTED")
                    .doesNotContain("SECRET", "payload", "offendingValue");
        } finally {
            subscription.close();
        }
    }

    @Test
    void anUnpricedLiveCallChargesTheBudgetAndMakesTheBilledTotalUnknown() throws Exception {
        insert("LIVE", "live", 100_000);
        TestTenants.owner().sql("""
                        update ai.ai_call set cost_usd_micros = null, budget_usd_micros = 3000000 where tenant_id = :t
                        """).param("t", sandbox.tenantId()).update();
        assertThat(budgets.snapshot(sandbox.tenantId()).exhausted(AiUseCase.TEMPLATE_DRAFT).name())
                .isEqualTo("use-case");
        assertThat(budgets.snapshot(sandbox.tenantId()).global().spentUsdMicros()).isGreaterThanOrEqualTo(3_000_000);
        insert("LIVE", "live", 100_000);
        mvc.perform(get("/api/ai/calls").with(admin))
                .andExpect(jsonPath("$.summary.billedUsdMicros").value(nullValue()))
                .andExpect(jsonPath("$.summary.unpricedCalls").value(1))
                .andExpect(jsonPath("$.summary.rows[0].costUsdMicros").value(nullValue()));
        TestTenants.owner().sql("delete from ai.ai_call where tenant_id = :t").param("t", sandbox.tenantId()).update();
    }

    @Test
    void personalDataStopsTheCall() throws Exception {
        AiResult<AiTestRequests.Output> result =
                inTenant(() -> gateway.call(request(UUID.randomUUID(), "from 01012345678")));

        assertThat(result.value()).isNull();
        assertThat(result.meta().outcome()).isEqualTo(AiOutcome.FALLBACK_PATH);
        assertThat(result.meta().detail()).isEqualTo("pii_detected");
    }

    @Test
    void theSwitchesAnswer409AndTheAdminReadsKeepWorking() throws Exception {
        assertCode(AiUseCase.MATCH_SUGGEST, "feature");
        inTenant(() -> {
            guard.requireAvailable(AiUseCase.TEMPLATE_DRAFT);
            return null;
        });

        switchTo(false);

        assertCode(AiUseCase.TEMPLATE_DRAFT, "tenant");
        mvc.perform(get("/api/ai/calls").with(admin)).andExpect(status().isOk());
        mvc.perform(get("/api/meta/ai").with(admin)).andExpect(jsonPath("$.tenantEnabled").value(false));
        assertThat(TestTenants.owner().sql("select count(*) from audit_event where tenant_id = :t "
                + "and action = 'ai.tenant_switch_changed'").param("t", sandbox.tenantId()).query(Long.class).single())
                .isEqualTo(2);
        mvc.perform(put("/api/ai/settings").with(sandbox.as(TestSandbox.OWNER, "ai:read")).with(TestTenants.xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"tenantEnabled\":true}"))
                .andExpect(status().isForbidden());
    }

    /** With the browser's cookie, as the SPA reads it: the endpoint is public, so a session that is over is a visitor. */
    @Test
    void theStatusReadsTheSessionCookie() throws Exception {
        DemoBrowser browser = new DemoBrowser(mvc);
        browser.signedInAs("analyst");
        String session = browser.session();
        assertThat(DemoBrowser.<Object>json(browser.get("/api/meta/ai"), "$.tenantEnabled")).isNotNull();

        assertThat(browser.post("/api/auth/logout", null).getResponse().getStatus()).isEqualTo(204);
        for (String over : new String[] {session, "garbage"}) {
            browser.setCookie("MIZAN_SESSION", over);
            MvcResult answer = browser.get("/api/meta/ai");
            assertThat(answer.getResponse().getStatus()).isEqualTo(200);
            assertThat(answer.getResponse().getContentAsString()).contains("\"mock\"").doesNotContain("tenantEnabled");
        }
        browser.signedInAs("supplier");
        MvcResult portal = browser.get("/api/meta/ai");
        assertThat(portal.getResponse().getStatus()).isEqualTo(200);
        assertThat(portal.getResponse().getContentAsString()).doesNotContain("tenantEnabled");
    }

    @Test
    void theStatusAddsTheTenantOnlyForASession() throws Exception {
        mvc.perform(get("/api/meta/ai"))
                .andExpect(jsonPath("$.mode").value("mock"))
                .andExpect(jsonPath("$.effortDefaults.templateDraft").value("high"))
                .andExpect(jsonPath("$.tenantEnabled").doesNotExist())
                .andExpect(jsonPath("$.budget").doesNotExist());
        mvc.perform(get("/api/meta/ai").with(admin))
                .andExpect(jsonPath("$.tenantEnabled").value(true))
                .andExpect(jsonPath("$.features.matchSuggest.enabled").value(false))
                .andExpect(jsonPath("$.features.matchSuggest.batchMax").value(25))
                .andExpect(jsonPath("$.budget.state").value("OK"))
                .andExpect(jsonPath("$.budget.tenant.limitUsdMicros").value(5_000_000));
    }

    @Test
    void budgetsCountLiveSpendOnly() throws Exception {
        insert("MOCK", "recorded", 9_000_000);
        assertThat(budgets.snapshot(sandbox.tenantId()).tenant().state()).isEqualTo(BudgetLedger.State.OK);
        insert("LIVE", "live", 2_500_000);
        BudgetLedger.Snapshot warn = budgets.snapshot(sandbox.tenantId());
        assertThat(warn.tenant().spentUsdMicros()).isEqualTo(2_500_000);
        assertThat(warn.global().spentUsdMicros()).isGreaterThanOrEqualTo(2_500_000);
        assertThat(warn.useCases().get(AiUseCase.TEMPLATE_DRAFT).state()).isEqualTo(BudgetLedger.State.WARN);
        assertThat(warn.exhausted(AiUseCase.TEMPLATE_DRAFT)).isNull();
        insert("LIVE", "live", 500_000);
        BudgetLedger.Snapshot out = budgets.snapshot(sandbox.tenantId());
        assertThat(out.exhausted(AiUseCase.TEMPLATE_DRAFT).name()).isEqualTo("use-case");
        assertThat(out.useCases().get(AiUseCase.MATCH_SUGGEST).state()).isEqualTo(BudgetLedger.State.OK);
        TestTenants.owner().sql("delete from ai.ai_call where tenant_id = :t").param("t", sandbox.tenantId()).update();
    }

    @Test
    void theDatabaseRefusesAnotherTenantsSwitch() {
        assertThatThrownBy(() -> inTenant(() -> {
            tenantSwitch.set(TestTenants.SEED_TENANT, true);
            return null;
        })).satisfies(failure -> assertThat(TestTenants.sqlState(failure)).isEqualTo("42501"));
    }

    private void assertCode(AiUseCase useCase, String switchName) {
        assertThatThrownBy(() -> inTenant(() -> {
            guard.requireAvailable(useCase);
            return null;
        })).isInstanceOfSatisfying(DomainException.class, refused -> {
            assertThat(refused.code()).isEqualTo("ai-disabled");
            assertThat(refused.status().value()).isEqualTo(409);
            assertThat(refused.properties()).containsEntry("switch", switchName);
        });
    }

    private void switchTo(boolean enabled) throws Exception {
        mvc.perform(put("/api/ai/settings").with(admin).with(TestTenants.xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"tenantEnabled\":" + enabled + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tenantEnabled").value(enabled));
    }

    private void insert(String mode, String provenance, long cost) {
        TestTenants.owner().sql("""
                        insert into ai.ai_call (id, tenant_id, entity_id, use_case, turn, prompt_version, correlation_id,
                            subject_type, requested_by, mode, provenance, scenario_key, requested_model, effort,
                            latency_ms, outcome, cost_usd_micros, created_at)
                        values (gen_random_uuid(), :t, :e, 'template-draft', 1, 'v', gen_random_uuid(), 'IMPORT_FILE',
                            :u, :mode, :provenance, 'k', 'm', 'high', 1, 'OK', :cost, now())
                        """)
                .param("t", sandbox.tenantId()).param("e", sandbox.entityId())
                .param("u", sandbox.user(TestSandbox.ANALYST)).param("mode", mode).param("provenance", provenance)
                .param("cost", cost).update();
    }

    private AiRequest<AiTestRequests.Output> request(UUID correlation, String content) {
        return AiTestRequests.request(sandbox.tenantId(), sandbox.entityId(), sandbox.user(TestSandbox.ANALYST),
                correlation, content);
    }

    private <T> T inTenant(java.util.concurrent.Callable<T> work) throws Exception {
        return EntityScope.callWithAll(sandbox.tenantId(), work);
    }
}
