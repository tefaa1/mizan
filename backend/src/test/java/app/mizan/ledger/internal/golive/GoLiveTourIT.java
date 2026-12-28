package app.mizan.ledger.internal.golive;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.ledger.TestBooks;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.WorldGenerator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The R1 tour's go-live (PRODUCT 4.5, tour step 2, planted case GO_LIVE_TIE_OUT) through the real services, with the
 * generator's go-live files (default seed) published as intake statements: NOT_STARTED -> IMPORTED -> (failing
 * tie-outs) IMPORTED -> TIED_OUT -> submit -> replaced file -> IMPORTED (request cancelled) -> TIED_OUT -> submit ->
 * the maker cannot decide -> the finance manager approves -> APPROVED -> the worker posts -> POSTED with the OPENING
 * period CLOSED and the story's open items; a later file is ignored.
 */
@PlatformDataTest
class GoLiveTourIT {

    static GeneratedWorld.GoLive story;

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JsonMapper json;

    TestBooks books;
    UUID accountant;
    UUID financeManager;
    GoLiveIntakeFiles files;

    @BeforeAll
    static void generate() {
        story = WorldGenerator.generate(GeneratorConfig.defaults()).goLive();
    }

    @BeforeEach
    void setUp() {
        books = TestBooks.install(context);
        accountant = createUser(books.tenant(), "accountant", "Amira Accountant");
        financeManager = createUser(books.tenant(), "finance_manager", "Farid Finance");
        owner().sql("""
                        insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from,
                                                     state, rules)
                        values (:id, :t, :e, 'GO_LIVE', 1, date '2016-01-01', 'ACTIVE',
                                cast('{"levels": [{"level": 1, "permission": "golive:approve"}]}' as jsonb))
                        """).param("id", Ids.newId()).param("t", books.tenant()).param("e", books.entity()).update();
        files = new GoLiveIntakeFiles(books, accountant);
        // real grants: approvals check the decider's role grants, not the session's claims
        grant(financeManager, accountant);
        grant(accountant, financeManager);
    }

    void grant(UUID user, UUID by) {
        owner().sql("""
                        insert into role_grant (id, tenant_id, user_id, role, entity_ids, valid_from, granted_by, state)
                        values (:id, :t, :u, 'finance_manager', null, date '2016-01-01', :by, 'ACTIVE')
                        """).param("id", Ids.newId()).param("t", books.tenant()).param("u", user)
                .param("by", by).update();
    }

    String state() {
        return owner().sql("select go_live_state from legal_entity where id = :id").param("id", books.entity())
                .query(String.class).single();
    }

    void fileJob(Map<String, Object> payload) {
        JobHandler handler = context.getBean(GoLiveFilePublishedHandler.class);
        asSystem(books.transactions(), books.tenant(), status -> {
            try {
                handler.handle(json.valueToTree(payload));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
    }

    UUID publish(String kind, int revision, UUID previous, List<GoLiveIntakeFiles.Line> lines) {
        UUID id = files.publish(kind, revision, previous, lines);
        fileJob(files.published(id, kind, revision, previous));
        return id;
    }

    JsonNode call(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, int status,
            UUID user, String... permissions) throws Exception {
        MvcResult result = mvc.perform(request.with(session(books.tenant(), user, List.of(books.entity()),
                        permissions)))
                .andExpect(status().is(status)).andReturn();
        String body = result.getResponse().getContentAsString();
        return body.isEmpty() ? null : json.readTree(body);
    }

    JsonNode tieOuts(int status) throws Exception {
        return call(post("/api/go-live/tie-outs").with(xsrf()), status, accountant, "golive:prepare");
    }

    JsonNode submit(int status) throws Exception {
        return call(post("/api/go-live/submit").contentType(MediaType.APPLICATION_JSON)
                .content("{\"note\": \"Opening balances from the old system\"}").with(xsrf()), status, accountant,
                "golive:prepare");
    }

    JsonNode decide(UUID request, UUID decider, int status) throws Exception {
        MvcResult current = mvc.perform(get("/api/approval-requests/" + request)
                        .with(session(books.tenant(), decider, List.of(books.entity()), "golive:approve", "approvals:read")))
                .andReturn();
        String etag = current.getResponse().getHeader("ETag");
        return call(post("/api/approval-requests/" + request + "/decisions").header("If-Match", etag)
                .contentType(MediaType.APPLICATION_JSON).content("{\"decision\": \"APPROVE\"}").with(xsrf()), status,
                decider, "golive:approve");
    }

    String requestState(UUID request) {
        return owner().sql("select state from approval_request where id = :id").param("id", request)
                .query(String.class).single();
    }

    @Test
    void theGoLiveTourPostsTheOpeningBalancesAndClosesTheOpeningPeriod() throws Exception {
        assertThat(state()).isEqualTo("NOT_STARTED");

        // an unbalanced trial balance (3900 is missing) and the items: IMPORTED once both files are in
        List<GoLiveIntakeFiles.Line> tb = GoLiveIntakeFiles.trialBalance(story);
        List<GoLiveIntakeFiles.Line> broken = new ArrayList<>(tb.stream().filter(l -> !l.key().equals("TB:3900"))
                .toList());
        UUID tb1 = publish("OPENING_TB", 1, null, broken);
        assertThat(state()).isEqualTo("NOT_STARTED");
        UUID items1 = publish("OPENING_ITEMS", 1, null, GoLiveIntakeFiles.items(story));
        assertThat(state()).isEqualTo("IMPORTED");

        JsonNode failed = tieOuts(200);
        assertThat(failed.path("state").asString()).isEqualTo("IMPORTED");
        assertThat(failed.path("report").path("passed").asBoolean()).isFalse();
        assertThat(submit(409).path("code").asString()).isEqualTo("golive_state");

        // the fixed trial balance: every blocking check passes
        UUID tb2 = publish("OPENING_TB", 2, tb1, tb);
        JsonNode run = tieOuts(200);
        assertThat(run.path("state").asString()).isEqualTo("TIED_OUT");
        assertThat(run.path("report").path("passed").asBoolean()).isTrue();
        for (JsonNode check : run.path("report").path("checks")) {
            if (check.path("blocking").asBoolean()) {
                assertThat(check.path("passed").asBoolean()).as(check.toString()).isTrue();
                assertThat(check.path("differenceMinor").asLong()).as(check.toString()).isZero();
            }
        }

        // submitted, then a file is replaced: back to IMPORTED and the request is cancelled
        UUID firstRequest = UUID.fromString(submit(200).path("approvalRequestId").asString());
        assertThat(requestState(firstRequest)).isEqualTo("PENDING");
        assertThat(submit(409).path("code").asString()).isIn("approval_pending", "golive_state");
        UUID items2 = publish("OPENING_ITEMS", 2, items1, GoLiveIntakeFiles.items(story));
        assertThat(state()).isEqualTo("IMPORTED");
        assertThat(requestState(firstRequest)).isEqualTo("CANCELLED");

        assertThat(tieOuts(200).path("state").asString()).isEqualTo("TIED_OUT");
        JsonNode submission = submit(200);
        UUID request = UUID.fromString(submission.path("approvalRequestId").asString());
        assertThat(submission.path("approvalState").asString()).isEqualTo("PENDING");
        JsonNode payload = json.readTree(owner().sql("select payload::text from approval_request where id = :id")
                .param("id", request).query(String.class).single());
        assertThat(payload.path("files")).hasSize(2);
        assertThat(payload.path("lines").size()).isEqualTo(151 + 1 + 2 + 1);

        // the maker never decides; the finance manager approves
        decide(request, accountant, 409);
        decide(request, financeManager, 200);
        assertThat(state()).isEqualTo("APPROVED");

        while (TestJobRunners.runDue(context, workers()) > 0) {
            // drain
        }
        assertThat(state()).isEqualTo("POSTED");

        JsonNode goLive = call(get("/api/go-live"), 200, accountant, "ledger:read");
        assertThat(goLive.path("state").asString()).isEqualTo("POSTED");
        assertThat(goLive.path("openingPeriod").path("status").asString()).isEqualTo("CLOSED");
        UUID journal = UUID.fromString(goLive.path("openingJournalId").asString());
        JsonNode opening = call(get("/api/journals/" + journal), 200, accountant, "ledger:read");
        assertThat(opening.path("periodCode").asString()).isEqualTo("OPENING");
        assertThat(opening.path("periodId").asString()).isEqualTo(goLive.path("openingPeriod").path("id").asString());

        JsonNode event = call(get("/api/business-events").param("q", "GoLiveApproved:" + books.entity()), 200,
                accountant, "ledger:read").path("items").get(0);
        assertThat(event.path("status").asString()).isEqualTo("POSTED");
        assertThat(event.path("journalId").asString()).isEqualTo(journal.toString());

        // the story's open items, dated on delivery
        assertThat(owner().sql("""
                        select count(*) from ledger.open_item
                        where entity_id = :e and item_key like 'SHIPMENT:%' and balance_minor > 0
                          and opened_on < date '2026-11-01'
                        """).param("e", books.entity()).query(Long.class).single()).isEqualTo(151L);
        assertThat(books.item("REMIT:SWIFT:SWF-2026-09")).isEqualTo(8_117_143L);
        JsonNode trialBalance = call(get("/api/ledger/trial-balance").param("asOf", "2026-10-31"), 200, accountant,
                "ledger:read");
        assertThat(trialBalance.path("balanced").asBoolean()).isTrue();
        Map<String, Long> balances = new java.util.HashMap<>();
        trialBalance.path("lines").forEach(l -> balances.put(l.path("accountCode").asString(),
                l.path("balanceMinor").asLong()));
        assertThat(balances).containsEntry("1200", 9_253_990L).containsEntry("1210", 8_117_143L)
                .containsEntry("1110", 38_002_509L).containsEntry("1120", 13_440_235L)
                .containsEntry("3900", -68_813_877L);
        assertThat(owner().sql("select count(*) from ledger.period_balance pb join ledger.fiscal_period fp "
                        + "on fp.id = pb.period_id where fp.entity_id = :e and fp.code = 'OPENING'")
                .param("e", books.entity()).query(Long.class).single()).isGreaterThan(0L);
        assertThat(books.ledgerInvariants()).allSatisfy((check, violations) ->
                assertThat(violations).as(check).isIn(0L, null));

        // a later file is ignored and audited
        publish("OPENING_TB", 3, tb2, tb);
        assertThat(state()).isEqualTo("POSTED");
        assertThat(owner().sql("""
                        select count(*) from audit_event where tenant_id = :t and action = 'ledger.golive_file_ignored'
                        """).param("t", books.tenant()).query(Long.class).single()).isEqualTo(1L);
        assertThat(items2).isNotNull();
    }

    JobHandler[] workers() {
        return context.getBeansOfType(JobHandler.class).values().stream()
                .filter(h -> h.type().equals("ledger.post-events") || h.type().equals("ledger.number-journals"))
                .toArray(JobHandler[]::new);
    }
}
