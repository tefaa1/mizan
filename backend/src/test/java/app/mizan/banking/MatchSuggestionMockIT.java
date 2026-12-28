package app.mizan.banking;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementPublished;
import app.mizan.platform.TestSandbox;
import app.mizan.ai.AiTraceKind;
import app.mizan.ai.TraceSink;
import app.mizan.ai.config.AiModuleProperties;
import app.mizan.platform.ai.TenantAiSwitch;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.seed.generator.DecemberBank;
import app.mizan.banking.matching.TourWorld;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Feature B in mock mode on the tour's November and December statements (r3.md 5.8): the authored hero fixture answers,
 * Java decides, a checker approves.
 */
@PlatformDataTest
@TestPropertySource(properties = {"app.ai.mode=mock", "app.ai.mock.latency-ms.min=0", "app.ai.mock.latency-ms.max=0",
        "app.ai.features.match-suggest.enabled=true"})
class MatchSuggestionMockIT {

    private static final String[] CHECKER = {"banking:read", "matches:propose", "matches:approve"};

    @Autowired
    MockMvc mvc;
    @Autowired
    ApplicationContext context;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    BankingSeedApi seedApi;
    @Autowired
    JobQueue jobs;
    @Autowired
    TenantAiSwitch tenantSwitch;

    private TransactionTemplate transactions;
    private TestSandbox sandbox;
    private UUID november;
    private UUID december;

    @BeforeEach
    void theHeroLeftovers() {
        transactions = new TransactionTemplate(transactionManager);
        sandbox = TestSandbox.create(mvc);
        BankingFixtures.World world = BankingFixtures.install(sandbox.tenantId(), sandbox.entityId(),
                sandbox.user(TestSandbox.ANALYST));
        asSystem(transactions, sandbox.tenantId(), s -> seedApi.installSeed(sandbox.entityId(),
                LocalDate.of(2026, 11, 1)));
        nileContract(world.parties().get("NILE"));
        switchTo(true);
        november = BankingFixtures.bankStatement(world, "PCB-EGP", Long.MIN_VALUE, false);
        publish(november);
        december = BankingFixtures.bankStatement(world, DecemberBank.statement(TourWorld.world()), Long.MIN_VALUE,
                false);
        publish(december);
    }

    @Test
    void theHeroBatchIsProposedRejectedExplainedAndApprovedByAChecker() throws Exception {
        mvc.perform(get("/api/bank-lines").param("leftover", "true").with(sandbox.as(TestSandbox.ANALYST, CHECKER)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(4));
        List<UUID> batch = List.of(line(november, 7), line(november, 9), line(december, 1), line(december, 2));

        String run = JsonPath.read(suggest(batch).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.state").value("QUEUED")).andReturn().getResponse().getContentAsString(),
                "$.correlationId");
        suggest(batch).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("suggestion_in_progress"));
        runJobs();

        // the committed fixture was found: its key is the tour's real request
        assertThat(ai(batch.get(1), "provenance")).isEqualTo("authored");
        assertThat(ai(batch.get(0), "state")).isEqualTo("REJECTED");
        assertThat(ai(batch.get(0), "reason")).isEqualTo("ambiguous_by_amount");
        assertThat(ai(batch.get(1), "state")).isEqualTo("VALID");
        assertThat(ai(batch.get(2), "state")).isEqualTo("VALID");
        assertThat(ai(batch.get(3), "state")).isEqualTo("NONE");
        assertThat(owner().sql("select proposals || '/' || accepted from ai.ai_call where tenant_id = :t")
                .param("t", sandbox.tenantId()).query(String.class).list()).containsExactly("3/2");

        // PROPOSED, requested by the analyst: the asker cannot approve, the finance manager can
        UUID group = group(batch.get(2));
        mvc.perform(get("/api/match-groups/" + group).with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.actorKind").value("AI"))
                .andExpect(jsonPath("$.state").value("PROPOSED"))
                .andExpect(jsonPath("$.aiCorrelationId").value(run))
                .andExpect(jsonPath("$.aiEvidence.quotes.length()").value(2));
        mvc.perform(post("/api/match-groups/claim-next").param("actorKind", "AI")
                        .with(sandbox.as(TestSandbox.ANALYST, CHECKER)).with(xsrf()))
                .andExpect(status().isNoContent());
        decide(group, "{\"decision\": \"APPROVE\"}");
        runJobs();
        assertThat(state(batch.get(2))).isEqualTo("MATCHED");

        // NE-20261118 is gone, so November line 7 has one solution left and the engine matches it
        assertThat(state(batch.get(0))).isEqualTo("MATCHED");
        assertThat(owner().sql("select open_item_key from banking.match_item where match_group_id = :g and "
                + "side = 'OPEN_ITEM'").param("g", group(batch.get(0))).query(String.class).list())
                .containsExactly("REMIT:NILE:NE-20261115");

        // a rejected suggestion frees its line
        decide(group(batch.get(1)), "{\"decision\": \"REJECT\", \"reason\": \"wrong statement\"}");
        assertThat(state(batch.get(1))).isEqualTo("UNMATCHED");
        assertThat(owner().sql("select count(*) from ai.ai_trace_event where correlation_id = :c")
                .param("c", UUID.fromString(run)).query(Long.class).single()).isGreaterThan(8);
    }

    @Test
    void wrongSelectionsAndTheTenantSwitchAreRefused() throws Exception {
        suggest(Stream.generate(UUID::randomUUID).limit(26).toList()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("too_many_lines"));
        suggest(List.of(UUID.randomUUID())).andExpect(status().isNotFound());
        suggest(List.of(line(november, 1))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("not_a_leftover"));
        switchTo(false);
        suggest(List.of(line(november, 9))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ai-disabled"));
    }

    @Test
    void anUnseenBatchFallsBackToTheLabelledBaseline() throws Exception {
        UUID line9 = line(november, 9);
        suggest(List.of(line9)).andExpect(status().isAccepted());
        runJobs();
        assertThat(ai(line9, "state")).isEqualTo("VALID");
        assertThat(ai(line9, "provenance")).isEqualTo("baseline");
        assertThat(ai(line9, "badge")).isEqualTo("Offline baseline");
    }

    /** The first attempt asked the model and died before its commit: the second must not ask, and pay, again. */
    @Test
    void aRunThatIsDeliveredAgainDoesNotAskTheModelTwice() throws Exception {
        UUID line9 = line(november, 9);
        UUID run = UUID.fromString(JsonPath.read(suggest(List.of(line9)).andReturn().getResponse()
                .getContentAsString(), "$.correlationId"));
        asSystem(transactions, sandbox.tenantId(), s -> {
            context.getBean(TraceSink.class).emit(run, AiTraceKind.MODEL_TURN_STARTED, "SYSTEM", Map.of("turn", 1));
            return null;
        });
        runJobs();
        assertThat(ai(line9, "state")).isEqualTo("FALLBACK");
        assertThat(ai(line9, "reason")).isEqualTo("interrupted");
        assertThat(state(line9)).isEqualTo("UNMATCHED");
        assertThat(owner().sql("select count(*) from ai.ai_call where tenant_id = :t").param("t", sandbox.tenantId())
                .query(Long.class).single()).isZero();
    }

    /** The leases cover the longest calls the configuration allows: one for B, a draft and its repair for A. */
    @Test
    void theLeasesOutlastTheSlowestCalls() {
        Map<String, Duration> leases = context.getBeansOfType(JobHandler.class).values().stream()
                .filter(h -> h.lease().isPresent()).collect(Collectors.toMap(JobHandler::type, h -> h.lease().get()));
        AiModuleProperties ai = context.getBean(AiModuleProperties.class);
        Duration call = ai.requestTimeout().multipliedBy(ai.maxRetries() + 1L);
        assertThat(leases.get(BankingJobs.SUGGEST_MATCHES)).isGreaterThan(call);
        assertThat(leases.get("intake.draft-template")).isGreaterThan(call.multipliedBy(2));
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    private ResultActions suggest(List<UUID> lines) throws Exception {
        return mvc.perform(post("/api/bank-lines/suggest-matches").contentType(MediaType.APPLICATION_JSON)
                .content(lines.stream().map(l -> "\"" + l + "\"")
                        .collect(Collectors.joining(",", "{\"bankLineIds\": [", "]}")))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .with(sandbox.as(TestSandbox.ANALYST, CHECKER)).with(xsrf()));
    }

    private void decide(UUID group, String decision) throws Exception {
        int version = owner().sql("select version from banking.match_group where id = :g").param("g", group)
                .query(Integer.class).single();
        mvc.perform(post("/api/match-groups/" + group + "/claim").header(HttpHeaders.IF_MATCH, "\"" + version + "\"")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isOk());
        UUID request = owner().sql("select approval_request_id from banking.match_group where id = :g")
                .param("g", group).query(UUID.class).single();
        int approval = owner().sql("select version from approval_request where id = :r").param("r", request)
                .query(Integer.class).single();
        mvc.perform(post("/api/approval-requests/" + request + "/decisions")
                        .header(HttpHeaders.IF_MATCH, "\"" + approval + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content(decision)
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isOk());
    }

    /** The seed's contract of Nile Express: its 1.00 EGP tolerance is part of the prompt. */
    private void nileContract(UUID nile) {
        JsonMapper json = context.getBean(JsonMapper.class);
        try (InputStream in = getClass().getResourceAsStream("/seed/contracts/NILE.json")) {
            ObjectNode contract = (ObjectNode) json.readTree(in);
            ObjectNode terms = contract.has("terms") ? (ObjectNode) contract.get("terms") : contract;
            terms.remove("rateCard");
            owner().sql("""
                            insert into settlement.provider_contract (id, tenant_id, entity_id, provider_party_id, kind,
                                version, effective_from, currency, calendar_id, terms)
                            select :id, :t, e.id, :p, 'COURIER', 1, date '2026-01-01', 'EGP',
                                   (select c.id from business_calendar c where c.tenant_id = :t order by c.id limit 1),
                                   cast(:terms as jsonb)
                            from legal_entity e where e.id = :e
                            """)
                    .param("id", UUID.randomUUID()).param("t", sandbox.tenantId()).param("p", nile)
                    .param("terms", terms.toString()).param("e", sandbox.entityId()).update();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void switchTo(boolean enabled) {
        asSystem(transactions, sandbox.tenantId(), s -> {
            tenantSwitch.set(sandbox.tenantId(), enabled);
            return null;
        });
    }

    private void publish(UUID statement) {
        asSystem(transactions, sandbox.tenantId(), s -> jobs.enqueue(BankingJobs.PROCESS_STATEMENT,
                new StatementPublished(statement, sandbox.entityId(), StatementKind.BANK,
                        owner().sql("select counterparty_party_id from intake.statement where id = :id")
                                .param("id", statement).query(UUID.class).single(), 1, null)));
        runJobs();
    }

    private void runJobs() {
        JobHandler[] handlers = context.getBeansOfType(JobHandler.class).values().stream()
                .filter(h -> List.of(BankingJobs.PROCESS_STATEMENT, BankingJobs.AUTO_MATCH, BankingJobs.SUGGEST_MATCHES)
                        .contains(h.type())).toArray(JobHandler[]::new);
        assertThat(handlers).hasSize(3);
        for (int i = 0; i < 20 && TestJobRunners.runDue(context, handlers) > 0; i++) {
            // drain
        }
    }

    private static UUID line(UUID statement, int lineNo) {
        return owner().sql("select id from banking.bank_line where statement_id = :s and line_no = :n")
                .param("s", statement).param("n", lineNo).query(UUID.class).single();
    }

    private static String state(UUID line) {
        return owner().sql("select state from banking.bank_line where id = :l").param("l", line).query(String.class)
                .single();
    }

    private static UUID group(UUID line) {
        return owner().sql("select match_group_id from banking.bank_line where id = :l").param("l", line)
                .query(UUID.class).single();
    }

    private static String ai(UUID line, String field) {
        return owner().sql("select ai_suggestion ->> :f from banking.bank_line where id = :l").param("f", field)
                .param("l", line).query(String.class).optional().orElse(null);
    }
}
