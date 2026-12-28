package app.mizan;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.banking.BankingEvents;
import app.mizan.banking.BankingJobs;
import app.mizan.banking.BankingSeedApi;
import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementPublished;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.ledger.EgEventPayloads;
import app.mizan.ledger.LedgerJobs;
import app.mizan.ledger.TestBooks;
import app.mizan.payables.PayablesFixture;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.webhooks.ConnectorKind;
import app.mizan.platform.webhooks.Connectors;
import app.mizan.platform.webhooks.WebhookEnvelope;
import app.mizan.platform.webhooks.WebhookProcessor;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratedWorld.WebhookEvent;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.WorldGenerator;
import app.mizan.settlement.RemittanceVerified;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC 8 {@code ConcurrencyIT} (integration phase, lanes A, B and C in one class), on virtual threads released by one
 * start latch ({@link Races}):
 * <ul>
 *   <li>N parallel approvers on one match proposal: exactly one wins, the others get a clean 409/412 problem, one
 *       {@code BankLineMatched} event;</li>
 *   <li>duplicate webhook deliveries (and different events of one shipment) in parallel: one order, one shipment, one
 *       {@code OrderDelivered} business event;</li>
 *   <li>parallel allocations to one open item, through banking's manual proposals (the allocation lock) and through
 *       the posting worker (the open-item CHECK / MZ003): never over-cleared, the running total stays exact;</li>
 *   <li>parallel posting workers and numbering runs over a burst of events: every event posted once, then gapless
 *       numbers per entity and year;</li>
 *   <li>parallel review-queue claims: each proposal leased by exactly one claimer.</li>
 *   <li>R2 exit (PRODUCT 11): parallel decisions on one approval level (one decision row, one {@code BillApproved})
 *       and parallel release attempts on one payment run (released once, one {@code PaymentReleased}).</li>
 * </ul>
 */
@PlatformDataTest
class ConcurrencyIT {

    static final String[] CHECKER = {"banking:read", "matches:propose", "matches:approve"};
    static final String FIXTURES = "app.mizan.banking.BankingFixtures";
    static final String LEGIT_EDIT = "NE7204109229";

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JobQueue jobs;

    @Autowired
    JsonMapper json;

    TransactionTemplate transactions;

    @BeforeEach
    void setUp() {
        transactions = new TransactionTemplate(transactionManager);
    }

    // --- 1. N parallel approvers on one match ------------------------------------------------------------------------

    @Test
    void parallelApproversOnOneMatchExactlyOneWins() throws Exception {
        Bank bank = bank(1);
        UUID group = propose(bank, TestSandbox.ANALYST, bank.lines().getFirst(), bank.keys().getFirst(),
                bank.amounts().getFirst()).groupId();
        mvc.perform(post("/api/match-groups/" + group + "/claim")
                        .header(HttpHeaders.IF_MATCH, "\"" + groupVersion(group) + "\"")
                        .with(bank.sandbox().as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andReturn();
        UUID request = owner().sql("select approval_request_id from banking.match_group where id = :id")
                .param("id", group).query(UUID.class).single();
        int version = owner().sql("select version from approval_request where id = :id").param("id", request)
                .query(Integer.class).single();

        // six double-clicks by the lease holder and two checkers without the lease, all with the same If-Match
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            int user = i < 6 ? TestSandbox.FINANCE_MANAGER : (i == 6 ? TestSandbox.OWNER : TestSandbox.TREASURER);
            calls.add(() -> mvc.perform(post("/api/approval-requests/" + request + "/decisions")
                            .header(HttpHeaders.IF_MATCH, "\"" + version + "\"")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"decision\": \"APPROVE\"}")
                            .with(bank.sandbox().as(user, CHECKER)).with(xsrf()))
                    .andReturn());
        }
        List<MvcResult> results = mvcResults(Races.race(calls));

        assertThat(results).filteredOn(r -> r.getResponse().getStatus() == 200).hasSize(1);
        for (MvcResult loser : results) {
            if (loser.getResponse().getStatus() != 200) {
                assertClean409Or412(loser);
            }
        }
        assertThat(owner().sql("select state, approved_by, claimed_by from banking.match_group where id = :id")
                .param("id", group).query().singleRow())
                .containsEntry("state", "APPROVED")
                .containsEntry("approved_by", bank.sandbox().user(TestSandbox.FINANCE_MANAGER))
                .containsEntry("claimed_by", null);
        assertThat(count(bank.tenant(), "select count(*) from ledger.business_event where tenant_id = :t "
                + "and event_type = 'BankLineMatched'")).isEqualTo(1);
        assertThat(count(bank.tenant(), "select count(*) from ledger.business_event where tenant_id = :t "
                + "and event_key = '" + BankingEvents.bankLineMatchedKey(group) + "'")).isEqualTo(1);
        assertThat(count(bank.tenant(), "select count(*) from audit_event where tenant_id = :t "
                + "and action = 'match.approved'")).isEqualTo(1);
        assertThat(owner().sql("select state from banking.bank_line where id = :id")
                .param("id", bank.lines().getFirst()).query(String.class).single()).isEqualTo("MATCHED");
        // one journal: the banking world has no posting rules, so the event stays PENDING with no journal; the
        // posting race below proves one journal per event
        assertThat(count(bank.tenant(), "select count(*) from ledger.journal j join ledger.business_event e "
                + "on e.id = j.business_event_id where e.tenant_id = :t and e.event_type = 'BankLineMatched'"))
                .isLessThanOrEqualTo(1);
    }

    // --- 2. duplicate webhook deliveries in parallel -----------------------------------------------------------------

    @Test
    void duplicateWebhookDeliveriesInParallelGiveOneOrderAndOneBusinessEvent() throws Exception {
        TestSandbox sandbox = TestSandbox.create(mvc);
        UUID tenant = sandbox.tenantId();
        Connectors connectors = context.getBean(Connectors.class);
        UUID store = asSystem(transactions, tenant,
                s -> connectors.findByCode("SAHRA-STORE").orElseThrow().id());
        UUID courier = asSystem(transactions, tenant,
                s -> connectors.findByCode("COURIER-FEED").orElseThrow().id());
        List<WebhookEvent> events = eventsOf(LEGIT_EDIT);
        assertThat(events).extracting(WebhookEvent::topic).first().isEqualTo("orders/create");

        // the order arrives first
        WebhookEvent create = events.getFirst();
        assertThat(deliver(sandbox, connectorOf(create, store, courier), create).getResponse().getStatus())
                .isEqualTo(202);
        drainWebhooks(tenant);

        // every later event of the shipment three times, all at once: duplicates and different events race
        List<WebhookEvent> rest = events.subList(1, events.size());
        List<Callable<Object>> calls = new ArrayList<>();
        for (int copy = 0; copy < 3; copy++) {
            for (WebhookEvent e : rest) {
                calls.add(() -> deliver(sandbox, connectorOf(e, store, courier), e));
            }
        }
        List<MvcResult> results = mvcResults(Races.race(calls));
        assertThat(results).extracting(r -> r.getResponse().getStatus()).containsOnly(200, 202)
                .filteredOn(status -> status == 202).hasSize(rest.size());
        assertThat(results).filteredOn(r -> r.getResponse().getStatus() == 200)
                .allSatisfy(r -> assertThat((String) JsonPath.read(r.getResponse().getContentAsString(), "$.status"))
                        .isEqualTo("DUPLICATE"));

        // four job runners process the inbox at once (retry-later events come back after the rest)
        drainWebhooks(tenant);

        assertThat(owner().sql("select status, count(*) as n from webhook_inbox where tenant_id = :t group by status")
                .param("t", tenant)
                .query((rs, n) -> Map.entry(rs.getString("status"), rs.getLong("n"))).list())
                .containsExactlyInAnyOrder(Map.entry("PROCESSED", (long) events.size()),
                        Map.entry("DUPLICATE", 2L * rest.size()));
        assertOneDeliveredShipment(tenant);

        // the processor's own idempotency: the final courier event replayed in parallel past the inbox dedupe
        WebhookEvent fin = events.getLast();
        WebhookProcessor processor = context.getBeansOfType(WebhookProcessor.class).values().stream()
                .filter(p -> p.connectorKind() == ConnectorKind.valueOf(fin.connector())).findFirst().orElseThrow();
        UUID finConnector = connectorOf(fin, store, courier);
        List<Object> replays = Races.race(Races.times(6, () -> asSystem(transactions, tenant, s -> {
            processor.process(new WebhookEnvelope(Ids.newId(), finConnector, ConnectorKind.valueOf(fin.connector()),
                    fin.providerEventId(), fin.topic(), Instant.parse("2026-12-01T00:00:00Z"), fin.body(), 2));
            return "ok";
        })));
        assertThat(replays).as("a replay is a no-op, never an error").containsOnly("ok");
        assertOneDeliveredShipment(tenant);
    }

    void assertOneDeliveredShipment(UUID tenant) {
        assertThat(count(tenant, "select count(*) from commerce.sales_order where tenant_id = :t")).isEqualTo(1);
        assertThat(count(tenant, "select count(*) from commerce.shipment where tenant_id = :t")).isEqualTo(1);
        assertThat(owner().sql("""
                        select v.status, v.expected_cod_minor, v.cod_due_minor from commerce.v_shipment v
                        join commerce.shipment s on s.id = v.id where s.tenant_id = :t
                        """).param("t", tenant).query().singleRow())
                .containsEntry("status", "DELIVERED")
                .containsEntry("expected_cod_minor", 73_700L)
                .containsEntry("cod_due_minor", 73_700L);
        assertThat(owner().sql("select event_type from ledger.business_event where tenant_id = :t")
                .param("t", tenant).query(String.class).list()).containsExactly("OrderDelivered");
    }

    // --- 3. parallel allocations to one open item --------------------------------------------------------------------

    @Test
    void parallelProposalsNeverOverAllocateOneOpenItem() throws Exception {
        Bank bank = bank(1);
        String key = bank.keys().getFirst();
        long open = bank.amounts().getFirst();
        // six more bank lines of the same amount, all aimed at the same open item at once
        List<UUID> lines = new ArrayList<>(bank.lines());
        lines.addAll(statement(bank, "CONC-2", List.of(open, open, open, open, open)));
        List<Callable<Object>> calls = new ArrayList<>();
        int[] makers = {TestSandbox.ANALYST, TestSandbox.ACCOUNTANT, TestSandbox.ANALYST, TestSandbox.TREASURER,
                TestSandbox.ANALYST, TestSandbox.ACCOUNTANT};
        for (int i = 0; i < lines.size(); i++) {
            UUID line = lines.get(i);
            int maker = makers[i];
            calls.add(() -> mvc.perform(post("/api/match-groups").contentType(MediaType.APPLICATION_JSON)
                            .content(proposal(line, key, open))
                            .with(bank.sandbox().as(maker, CHECKER)).with(xsrf()))
                    .andReturn());
        }
        List<MvcResult> results = mvcResults(Races.race(calls));

        assertThat(results).filteredOn(r -> r.getResponse().getStatus() == 201).hasSize(1);
        for (MvcResult loser : results) {
            if (loser.getResponse().getStatus() != 201) {
                assertThat(loser.getResponse().getStatus()).as(loser.getResponse().getContentAsString())
                        .isEqualTo(409);
                assertThat((String) JsonPath.read(loser.getResponse().getContentAsString(), "$.code"))
                        .isEqualTo("allocation_exceeds_open_amount");
            }
        }
        // the running total: what the live groups reserve on the item equals its balance, never more
        assertThat(count(bank.tenant(), """
                        select coalesce(sum(i.amount_minor), 0) from banking.match_item i
                        join banking.match_group g on g.id = i.match_group_id
                        where g.tenant_id = :t and g.state in ('PROPOSED', 'APPROVED') and i.side = 'OPEN_ITEM'
                          and i.open_item_key = '%s'
                        """.formatted(key))).isEqualTo(open);
        assertThat(count(bank.tenant(), "select count(*) from banking.bank_line where tenant_id = :t "
                + "and state = 'PROPOSED'")).isEqualTo(1);
        assertThat(count(bank.tenant(), "select count(*) from banking.bank_line where tenant_id = :t "
                + "and state = 'UNMATCHED'")).isEqualTo(lines.size() - 1);
    }

    @Test
    void parallelPostingWorkersNeverOverClearOneOpenItem() throws Exception {
        TestBooks books = TestBooks.install(context);
        EgEventPayloads p = books.payloads();
        UUID bankAccount = books.account("1110");
        RemittanceVerified remit = p.remittance("SWIFT:SWF-CONC", List.of("SWFCONC1"), List.of(119_000L), List.of());
        String remitKey = "REMIT:SWIFT:SWF-CONC";
        submit(books, "RemittanceVerified", Ids.newId(), remit);
        postAndNumberInParallel(books, 4);
        assertThat(books.item(remitKey)).isEqualTo(remit.netMinor());

        // six bank matches, each for the whole remittance, posted by six workers at once
        List<UUID> matches = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            UUID group = Ids.newId();
            matches.add(submit(books, "BankLineMatched", group,
                    p.bankMatched(group, bankAccount, remitKey, remit.netMinor(), 0)));
        }
        postAndNumberInParallel(books, 6);

        assertThat(books.item(remitKey)).as("never over-cleared").isZero();
        List<Map<String, Object>> outcomes = new ArrayList<>();
        for (UUID id : matches) {
            outcomes.add(owner().sql("""
                            select e.status, e.last_error,
                                   (select count(*) from ledger.journal j where j.business_event_id = e.id) as journals
                            from ledger.business_event e where e.id = :id
                            """).param("id", id).query().singleRow());
        }
        for (Map<String, Object> o : outcomes) {
            assertThat(o.get("status")).as(o.toString()).isIn("POSTED", "FAILED");
            assertThat((Long) o.get("journals")).as(o.toString()).isLessThanOrEqualTo(1L);
        }
        // the bank account carries exactly the posted matches, the item's movements sum to zero
        long postedJournals = outcomes.stream().mapToLong(o -> (Long) o.get("journals")).sum();
        assertThat(postedJournals).isGreaterThanOrEqualTo(1);
        assertThat(owner().sql("""
                        select coalesce(sum(l.txn_amount_minor), 0) from ledger.posting l
                        where l.entity_id = :e and l.account_id = :a
                        """).param("e", books.entity()).param("a", bankAccount).query(Long.class).single())
                .isEqualTo(postedJournals * remit.netMinor());
        assertLedgerInvariants(books);
        assertGaplessNumbers(books);
    }

    // --- 4. parallel posting workers over a burst -------------------------------------------------------------------

    @Test
    void parallelPostingWorkersPostEveryEventOnceAndNumbersAreGapless() throws Exception {
        TestBooks books = TestBooks.install(context);
        EgEventPayloads p = books.payloads();
        int burst = 650;
        for (int i = 0; i < burst; i++) {
            submit(books, "CashCollected", Ids.newId(), p.cashCollected(Ids.newId(), "SWFB" + i));
        }
        postAndNumberInParallel(books, 8);

        assertThat(count(books.tenant(), "select count(*) from ledger.business_event where tenant_id = :t "
                + "and status = 'POSTED'")).isEqualTo(burst);
        assertThat(count(books.tenant(), "select count(*) from ledger.business_event where tenant_id = :t "
                + "and attempts <> 1")).as("each event claimed by exactly one worker").isZero();
        assertThat(count(books.tenant(), """
                        select count(*) from ledger.business_event e where e.tenant_id = :t
                        and (select count(*) from ledger.journal j where j.business_event_id = e.id) <> 1
                        """)).as("one journal per event").isZero();
        assertGaplessNumbers(books);
        assertLedgerInvariants(books);
    }

    // --- 5. parallel review-queue claims -----------------------------------------------------------------------------

    @Test
    void parallelClaimsLeaseEachProposalToExactlyOneChecker() throws Exception {
        Bank bank = bank(3);
        Set<UUID> proposals = new HashSet<>();
        for (int i = 0; i < 3; i++) {
            proposals.add(propose(bank, TestSandbox.ANALYST, bank.lines().get(i), bank.keys().get(i),
                    bank.amounts().get(i)).groupId());
        }
        int[] checkers = {TestSandbox.OWNER, TestSandbox.FINANCE_MANAGER, TestSandbox.ACCOUNTANT,
                TestSandbox.TREASURER};
        List<Callable<Object>> calls = new ArrayList<>();
        List<Integer> callers = new ArrayList<>();
        for (int round = 0; round < 2; round++) {
            for (int checker : checkers) {
                callers.add(checker);
                calls.add(() -> mvc.perform(post("/api/match-groups/claim-next")
                        .with(bank.sandbox().as(checker, CHECKER)).with(xsrf())).andReturn());
            }
        }
        List<MvcResult> results = mvcResults(Races.race(calls));

        Map<UUID, Set<Integer>> claimers = new HashMap<>();
        Map<Integer, Set<UUID>> held = new HashMap<>();
        for (int i = 0; i < results.size(); i++) {
            MvcResult r = results.get(i);
            int status = r.getResponse().getStatus();
            assertThat(status).as(r.getResponse().getContentAsString()).isIn(200, 204);
            if (status == 200) {
                UUID id = UUID.fromString(JsonPath.read(r.getResponse().getContentAsString(), "$.id"));
                assertThat(proposals).contains(id);
                claimers.computeIfAbsent(id, k -> new HashSet<>()).add(callers.get(i));
                held.computeIfAbsent(callers.get(i), k -> new HashSet<>()).add(id);
            }
        }
        assertThat(claimers).isNotEmpty();
        assertThat(claimers.values()).as("each proposal leased by exactly one claimer").allMatch(s -> s.size() == 1);
        assertThat(held.values()).as("a checker holds one lease at a time").allMatch(s -> s.size() == 1);
        for (Map.Entry<UUID, Set<Integer>> e : claimers.entrySet()) {
            assertThat(owner().sql("select claimed_by from banking.match_group where id = :id").param("id", e.getKey())
                    .query(UUID.class).single()).isEqualTo(bank.sandbox().user(e.getValue().iterator().next()));
        }
        assertThat(count(bank.tenant(), "select count(*) from banking.match_group where tenant_id = :t "
                + "and claimed_by is not null")).isEqualTo(claimers.size());
    }

    // --- banking world -----------------------------------------------------------------------------------------------

    /** A sandbox with banking's November fixtures, the seed accounts and one statement of {@code n} bank lines. */
    record Bank(TestSandbox sandbox, Object world, UUID pcbParty, List<UUID> lines, List<String> keys,
            List<Long> amounts) {

        UUID tenant() {
            return sandbox.tenantId();
        }
    }

    record Proposed(UUID groupId) {
    }

    Bank bank(int n) {
        TestSandbox sandbox = TestSandbox.create(mvc);
        Object world = Races.callStatic(FIXTURES, "install", sandbox.tenantId(), sandbox.entityId(),
                sandbox.user(TestSandbox.ANALYST));
        asSystem(transactions, sandbox.tenantId(), s -> context.getBean(BankingSeedApi.class)
                .installSeed(sandbox.entityId(), LocalDate.of(2026, 11, 1)));
        UUID pcb = owner().sql("select id from party where tenant_id = :t and code = 'PCB'")
                .param("t", sandbox.tenantId()).query(UUID.class).single();
        // open REMITTANCE_IN_TRANSIT items with a positive balance, one per line
        List<Map<String, Object>> items = owner().sql("""
                        select i.item_key, i.balance_minor from ledger.open_item i
                        join ledger.account a on a.id = i.account_id
                        where i.tenant_id = :t and a.system_key = 'REMITTANCE_IN_TRANSIT' and i.balance_minor > 0
                        order by i.item_key
                        limit :n
                        """).param("t", sandbox.tenantId()).param("n", n).query().listOfRows();
        assertThat(items).hasSize(n);
        List<String> keys = items.stream().map(r -> (String) r.get("item_key")).toList();
        List<Long> amounts = items.stream().map(r -> ((Number) r.get("balance_minor")).longValue()).toList();
        Bank bank = new Bank(sandbox, world, pcb, new ArrayList<>(), keys, amounts);
        bank.lines().addAll(statement(bank, "CONC-1", amounts));
        return bank;
    }

    /** A published PCB statement with one CREDIT line per amount, processed (no auto-match); returns its line ids. */
    List<UUID> statement(Bank bank, String ref, List<Long> amounts) {
        UUID tenant = bank.tenant();
        Map<String, Object> account = owner().sql("""
                        select account_ref, coalesce(last_closing_balance_minor, opening_balance_minor) as opening,
                               last_statement_end_date
                        from banking.money_account
                        where tenant_id = :t and code = 'PCB-EGP'
                        """).param("t", tenant).query().singleRow();
        long opening = ((Number) account.get("opening")).longValue();
        long net = amounts.stream().mapToLong(Long::longValue).sum();
        // each statement ends after the last processed one (an earlier or equal end date is skipped as out of order)
        LocalDate day = account.get("last_statement_end_date") == null ? LocalDate.of(2026, 11, 24)
                : LocalDate.parse(account.get("last_statement_end_date").toString()).plusDays(1);
        UUID statement = (UUID) Races.callStatic(FIXTURES, "statement", tenant, bank.sandbox().entityId(),
                bank.sandbox().user(TestSandbox.ANALYST), "BANK", bank.pcbParty(), ref, "PCB:" + ref, day, day,
                account.get("account_ref"), opening, opening + net, "PUBLISHED", amounts.size(), net);
        long balance = opening;
        for (int i = 0; i < amounts.size(); i++) {
            balance += amounts.get(i);
            String payload = "{\"bookingDate\": \"" + day + "\", \"valueDate\": \"" + day + "\", \"transactionCode\": "
                    + "null, \"bankReference\": null, \"balanceAfterMinor\": " + balance + "}";
            Races.callStatic(FIXTURES, "line", tenant, bank.sandbox().entityId(), statement, i + 1, "CREDIT", day,
                    day, null, amounts.get(i), "INCOMING TRANSFER " + ref + "/" + (i + 1), payload);
        }
        asSystem(transactions, tenant, s -> jobs.enqueue(BankingJobs.PROCESS_STATEMENT,
                new StatementPublished(statement, bank.sandbox().entityId(), StatementKind.BANK, bank.pcbParty(), 1,
                        null)));
        JobHandler process = handler(BankingJobs.PROCESS_STATEMENT);
        for (int i = 0; i < 10 && TestJobRunners.runDue(context, process) > 0; i++) {
            // drain; the auto-match job it enqueues is left alone so the lines stay UNMATCHED
        }
        List<UUID> lines = owner().sql("select id from banking.bank_line where statement_id = :s order by line_no")
                .param("s", statement).query(UUID.class).list();
        assertThat(lines).hasSize(amounts.size());
        assertThat(owner().sql("select distinct state from banking.bank_line where statement_id = :s")
                .param("s", statement).query(String.class).list()).containsExactly("UNMATCHED");
        return lines;
    }

    Proposed propose(Bank bank, int maker, UUID line, String key, long amount) throws Exception {
        MvcResult result = mvc.perform(post("/api/match-groups").contentType(MediaType.APPLICATION_JSON)
                        .content(proposal(line, key, amount))
                        .with(bank.sandbox().as(maker, CHECKER)).with(xsrf()))
                .andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
        return new Proposed(UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.id")));
    }

    static String proposal(UUID line, String key, long amount) {
        return "{\"bankLineIds\": [\"" + line + "\"], \"allocations\": [{\"accountKey\": \"REMITTANCE_IN_TRANSIT\", "
                + "\"openItemKey\": \"" + key + "\", \"amountMinor\": " + amount + "}]}";
    }

    int groupVersion(UUID id) {
        return owner().sql("select version from banking.match_group where id = :id").param("id", id)
                .query(Integer.class).single();
    }

    // --- ledger ------------------------------------------------------------------------------------------------------

    UUID submit(TestBooks books, String type, UUID source, Object payload) {
        return asSystem(books.transactions(), books.tenant(), s -> context.getBean(BusinessEvents.class)
                .submit(new BusinessEventDraft(books.entity(), type, type + ":" + source, EgEventPayloads.DAY, "test",
                        "test", source, payload)));
    }

    /**
     * Wakes {@code workers} posting drains and as many numbering runs for the tenant, then runs that many job runners
     * at once until the queue is empty, and a last numbering pass.
     */
    void postAndNumberInParallel(TestBooks books, int workers) throws Exception {
        JobHandler post = handler(LedgerJobs.POST_EVENTS);
        JobHandler number = handler(LedgerJobs.NUMBER_JOURNALS);
        asSystem(books.transactions(), books.tenant(), s -> {
            for (int i = 0; i < workers; i++) {
                jobs.enqueue(LedgerJobs.POST_EVENTS, Map.of());
                jobs.enqueue(LedgerJobs.NUMBER_JOURNALS, new LedgerJobs.NumberJournals(books.entity()));
            }
            return null;
        });
        List<Object> runs = Races.race(Races.times(workers, () -> {
            int total = 0;
            for (int idle = 0; idle < 3; ) {
                int n = TestJobRunners.runDue(context, post, number);
                total += n;
                idle = n == 0 ? idle + 1 : 0;
                if (n == 0) {
                    Thread.sleep(20);
                }
            }
            return total;
        }));
        assertThat(runs).allMatch(r -> r instanceof Integer);
        while (TestJobRunners.runDue(context, post, number) > 0) {
            // the last wake-ups
        }
        assertThat(count(books.tenant(), "select count(*) from ledger.business_event where tenant_id = :t "
                + "and status = 'PENDING'")).isZero();
        assertThat(count(books.tenant(), "select count(*) from work_item where tenant_id = :t and status = 'DEAD'"))
                .isZero();
    }

    void assertGaplessNumbers(TestBooks books) {
        assertThat(count(books.tenant(), "select count(*) from ledger.journal j join legal_entity le "
                + "on le.id = j.entity_id where le.tenant_id = :t and j.number is null")).isZero();
        List<Map<String, Object>> years = owner().sql("""
                        select j.entity_id, j.number_year, count(*) as n, min(j.number_seq) as lo,
                               max(j.number_seq) as hi, count(distinct j.number_seq) as distinct_seq,
                               count(distinct j.number) as distinct_number
                        from ledger.journal j where j.entity_id = :e group by j.entity_id, j.number_year
                        """).param("e", books.entity()).query().listOfRows();
        assertThat(years).isNotEmpty();
        for (Map<String, Object> y : years) {
            long n = ((Number) y.get("n")).longValue();
            assertThat(((Number) y.get("lo")).longValue()).as(y.toString()).isEqualTo(1L);
            assertThat(((Number) y.get("hi")).longValue()).as(y.toString()).isEqualTo(n);
            assertThat(((Number) y.get("distinct_seq")).longValue()).as(y.toString()).isEqualTo(n);
            assertThat(((Number) y.get("distinct_number")).longValue()).as(y.toString()).isEqualTo(n);
        }
    }

    void assertLedgerInvariants(TestBooks books) {
        Map<String, Long> violations = new HashMap<>(books.ledgerInvariants());
        violations.values().removeIf(v -> v == null || v == 0L);
        violations.keySet().removeIf(k -> k.contains("fail"));
        assertThat(violations).as("ledger invariants with violations").isEmpty();
    }

    // --- webhooks ----------------------------------------------------------------------------------------------------

    static GeneratedWorld world;

    static synchronized GeneratedWorld world() {
        if (world == null) {
            world = WorldGenerator.generate(GeneratorConfig.defaults());
        }
        return world;
    }

    /** The webhook events of one AWB and its order (as {@code CommerceTestWorld.eventsOf}), in replay order. */
    static List<WebhookEvent> eventsOf(String awb) {
        GeneratedWorld w = world();
        List<String> orderIds = w.shipments().stream().filter(s -> s.awb().equals(awb))
                .map(s -> String.valueOf(s.orderId())).distinct().toList();
        return w.webhooks().stream().filter(e -> {
            JsonNode b = e.body();
            if (e.topic().startsWith("orders/")) {
                return orderIds.contains(b.path("id").asString());
            }
            if (e.topic().equals("fulfillments/create")) {
                return awb.equals(b.path("tracking_number").asString());
            }
            return awb.equals(b.path("awb").asString());
        }).toList();
    }

    static UUID connectorOf(WebhookEvent e, UUID store, UUID courier) {
        return ConnectorKind.valueOf(e.connector()) == ConnectorKind.SHOPIFY_MOCK ? store : courier;
    }

    MvcResult deliver(TestSandbox sandbox, UUID connector, WebhookEvent e) throws Exception {
        byte[] body = json.writeValueAsBytes(e.body());
        Map<String, String> headers = asSystem(transactions, sandbox.tenantId(), s -> context
                .getBean(Connectors.class).sign(connector, e.providerEventId(), e.topic(), body));
        MockHttpServletRequestBuilder request = post("/api/webhooks/{id}", connector)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        headers.forEach((name, value) -> {
            if (!name.equalsIgnoreCase("content-type")) {
                request.header(name, value);
            }
        });
        return mvc.perform(request).andReturn();
    }

    /** Four job runners at once, round after round, until the tenant has no READY or RUNNING webhook job. */
    void drainWebhooks(UUID tenant) throws Exception {
        JobHandler process = handler("platform.process-webhook");
        for (int round = 0; round < 300; round++) {
            Races.race(Races.times(4, () -> TestJobRunners.runDue(context, process)));
            if (count(tenant, "select count(*) from work_item where tenant_id = :t "
                    + "and type = 'platform.process-webhook' and status in ('READY', 'RUNNING')") == 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("webhook jobs never drained");
    }

    // --- 6. R2 exit: parallel decisions on one approval level ---------------------------------------------------------

    @Test
    void parallelDecisionsOnOneApprovalLevelRecordExactlyOne() throws Exception {
        PayablesFixture f = new PayablesFixture(mvc, context);
        UUID bill = Ids.newId();
        String request = f.submitBill(bill);

        // the finance manager (the one holder of bills:approve) fires six APPROVE and two REJECT decisions at once
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String decision = i < 6 ? "{\"decision\": \"APPROVE\"}"
                    : "{\"decision\": \"REJECT\", \"reason\": \"duplicate invoice\"}";
            calls.add(() -> mvc.perform(post("/api/approval-requests/" + request + "/decisions")
                            .header(HttpHeaders.IF_MATCH, "\"0\"")
                            .contentType(MediaType.APPLICATION_JSON).content(decision)
                            .with(f.sandbox.as(TestSandbox.FINANCE_MANAGER, PayablesFixture.APPROVER)).with(xsrf()))
                    .andReturn());
        }
        List<MvcResult> results = mvcResults(Races.race(calls));

        assertThat(results).filteredOn(r -> r.getResponse().getStatus() == 200).hasSize(1);
        for (MvcResult loser : results) {
            if (loser.getResponse().getStatus() != 200) {
                assertClean409Or412(loser);
            }
        }
        UUID requestId = UUID.fromString(request);
        assertThat(owner().sql("select count(*) from approval_decision where request_id = :r").param("r", requestId)
                .query(Long.class).single()).isEqualTo(1);
        String state = owner().sql("select state from approval_request where id = :r").param("r", requestId)
                .query(String.class).single();
        assertThat(state).isIn("APPROVED", "REJECTED");
        assertThat(PayablesFixture.state("bill", bill)).isEqualTo("APPROVED".equals(state) ? "APPROVED" : "REJECTED");
        assertThat(count(f.sandbox.tenantId(), "select count(*) from ledger.business_event where tenant_id = :t "
                + "and event_type = 'BillApproved'")).isEqualTo("APPROVED".equals(state) ? 1 : 0);
    }

    // --- 7. R2 exit: parallel release attempts on one payment run ------------------------------------------------------

    @Test
    void parallelReleaseAttemptsOnOneRunReleaseOnce() throws Exception {
        PayablesFixture f = new PayablesFixture(mvc, context);
        UUID bill = Ids.newId();
        f.approve(f.submitBill(bill));
        UUID run = Ids.newId();
        MvcResult proposed = f.proposeRun(run);
        String[] generated = f.generate(run, proposed.getResponse().getHeader("ETag"));
        String body = "{\"to\": \"RELEASED\", \"fileSha256\": \"%s\"}".formatted(generated[1]);

        // the stepped-up treasurer double-clicks eight times with the same If-Match
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            calls.add(() -> mvc.perform(post("/api/payment-runs/" + run + "/transitions")
                            .header(HttpHeaders.IF_MATCH, generated[0])
                            .contentType(MediaType.APPLICATION_JSON).content(body)
                            .with(f.sandbox.asSteppedUp(TestSandbox.TREASURER, PayablesFixture.TREASURY))
                            .with(xsrf()))
                    .andReturn());
        }
        List<MvcResult> results = mvcResults(Races.race(calls));

        assertThat(results).filteredOn(r -> r.getResponse().getStatus() == 200).hasSize(1);
        for (MvcResult loser : results) {
            if (loser.getResponse().getStatus() != 200) {
                assertClean409Or412(loser);
            }
        }
        assertThat(PayablesFixture.state("payment_run", run)).isEqualTo("RELEASED");
        assertThat(owner().sql("select string_agg(state, ',') from payables.payment where run_id = :r")
                .param("r", run).query(String.class).single()).isEqualTo("SENT");
        assertThat(count(f.sandbox.tenantId(), "select count(*) from ledger.business_event where tenant_id = :t "
                + "and event_type = 'PaymentReleased'")).isEqualTo(1);
    }

    // --- shared ------------------------------------------------------------------------------------------------------

    JobHandler handler(String type) {
        return context.getBeansOfType(JobHandler.class).values().stream().filter(h -> h.type().equals(type))
                .findFirst().orElseThrow();
    }

    static long count(UUID tenant, String sql) {
        return owner().sql(sql).param("t", tenant).query(Long.class).single();
    }

    static List<MvcResult> mvcResults(List<Object> results) {
        List<MvcResult> out = new ArrayList<>();
        for (Object r : results) {
            if (r instanceof Throwable t) {
                throw new AssertionError("a racer threw instead of answering", t);
            }
            out.add((MvcResult) r);
        }
        return out;
    }

    static void assertClean409Or412(MvcResult r) throws Exception {
        String body = r.getResponse().getContentAsString();
        assertThat(r.getResponse().getStatus()).as(body).isIn(409, 412);
        assertThat(r.getResponse().getContentType()).as(body).contains("application/problem+json");
        assertThat((String) JsonPath.read(body, "$.code")).as(body).isNotBlank();
    }
}
