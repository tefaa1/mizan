package app.mizan.banking;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementPublished;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.web.DomainException;
import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The banking module end to end on the generator's November world (docs/spec/banking.md 18): the seed hook, the
 * PCB statement processed, categorized and auto-matched as planned, the review queue with leases and segregation of
 * duties, approval through the platform's decisions endpoint, manual proposals and the resolution of the ambiguous
 * group, reversal, the candidate finder, continuity gaps, the MT940 DTB statement, rules and the reconciliation
 * statement, and isolation between tenants.
 */
@PlatformDataTest
class BankingFlowIT {

    static final String[] READ = {"banking:read"};
    static final String[] CHECKER = {"banking:read", "matches:propose", "matches:approve"};
    static final String[] MANAGER = {"banking:read", "matches:propose", "matches:approve", "bankrules:manage"};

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
    JdbcClient jdbc;

    TransactionTemplate transactions;
    TestSandbox sandbox;
    BankingFixtures.World world;
    BankingSeedApi.SeedResult seed;

    @BeforeEach
    void sandboxWithTheNovemberWorld() {
        transactions = new TransactionTemplate(transactionManager);
        sandbox = TestSandbox.create(mvc);
        world = BankingFixtures.install(sandbox.tenantId(), sandbox.entityId(), sandbox.user(TestSandbox.ANALYST));
        seed = asSystem(transactions, sandbox.tenantId(),
                status -> seedApi.installSeed(sandbox.entityId(), LocalDate.of(2026, 11, 1)));
    }

    // --- seed hook -------------------------------------------------------------------------------------------------

    @Test
    void theSeedHookInstallsTheAccountsAndActiveRulesOnceAndOnlyOnce() {
        assertThat(seed.accounts()).extracting(MoneyAccountView::code).containsExactly("PCB-EGP", "DTB-EGP");
        MoneyAccountView pcb = seed.accounts().getFirst();
        assertThat(pcb.ledgerAccountId()).isEqualTo(world.ledgerAccounts().get("1110"));
        assertThat(pcb.openingBalanceMinor()).isEqualTo(38_002_509L); // go-live balance from OPENING_ITEMS
        assertThat(seed.rules()).extracting(BankRuleView::code)
                .containsExactly("BANK-CHARGES", "WAREHOUSE-RENT", "OWN-TRANSFER");
        assertThat(seed.rules()).allMatch(r -> r.state() == BankRuleState.ACTIVE);

        BankingSeedApi.SeedResult again = asSystem(transactions, sandbox.tenantId(),
                status -> seedApi.installSeed(sandbox.entityId(), LocalDate.of(2026, 11, 1)));
        assertThat(again.accounts()).extracting(MoneyAccountView::id)
                .containsExactlyElementsOf(seed.accounts().stream().map(MoneyAccountView::id).toList());
        assertThat(count("select count(*) from banking.bank_rule where tenant_id = :t")).isEqualTo(3);
        assertThat(count("select count(*) from audit_event where tenant_id = :t and action = 'bankrule.activated'"))
                .isEqualTo(3);
    }

    // --- the R1 tour ------------------------------------------------------------------------------------------------

    @Test
    void thePcbStatementIsCategorizedAndMatchedAsTheGeneratorPlanned() throws Exception {
        UUID statement = processPcb();
        Map<Integer, Row> lines = lines(statement);
        assertThat(lines).hasSize(10);
        for (int n : List.of(2, 3, 4, 10)) {
            assertThat(lines.get(n).state()).as("line %d", n).isEqualTo("CATEGORIZED");
        }
        assertThat(lines.get(2).category()).isEqualTo("SYSTEM_OF_RECORD");
        assertThat(lines.get(3).category()).isEqualTo("OWN_TRANSFER");
        for (int n : List.of(1, 5, 6, 8)) {
            assertThat(lines.get(n).state()).as("line %d", n).isEqualTo("MATCHED");
        }
        assertThat(lines.get(7).state()).isEqualTo("PROPOSED");
        assertThat(lines.get(9).state()).isEqualTo("UNMATCHED");

        assertThat(group(lines.get(1).group())).containsEntry("strategy", "EXACT_REFERENCE")
                .containsEntry("state", "APPROVED").containsEntry("approved_by", null);
        assertThat(group(lines.get(5).group())).containsEntry("strategy", "SUBSET_SUM");
        assertThat(group(lines.get(8).group())).containsEntry("strategy", "AMOUNT_DATE");
        assertThat(group(lines.get(7).group())).containsEntry("ambiguous", true)
                .containsEntry("approval_request_id", null);
        assertThat(openItemKeys(lines.get(5).group())).containsExactlyInAnyOrder("REMIT:NILE:NE-20261104",
                "REMIT:NILE:NE-20261108", "REMIT:NILE:NE-20261111");

        assertThat(count("select count(*) from ledger.business_event where tenant_id = :t "
                + "and event_type = 'BankLineMatched'")).isEqualTo(4);
        assertThat(count("select count(*) from ledger.business_event where tenant_id = :t "
                + "and event_type = 'BankLineCategorized'")).isEqualTo(4);
        assertThat(BankingFixtures.jobs(sandbox.tenantId(), "intake.transition-statement"))
                .anyMatch(p -> p.contains(statement.toString()) && p.contains("MATCHED"))
                .anyMatch(p -> p.contains("BANKED"));
        assertThat(count("select count(*) from audit_event where tenant_id = :t and action = 'match.auto_approved'"))
                .isEqualTo(4);

        // the workbench sees one SUBSET_SUM group with one bank line and three open items, one waiting line
        String body = mvc.perform(get("/api/match-groups/" + lines.get(5).group())
                        .with(sandbox.as(TestSandbox.ANALYST, READ)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"" + groupVersion(lines.get(5).group()) + "\""))
                .andReturn().getResponse().getContentAsString();
        assertThat((List<?>) JsonPath.read(body, "$.items[?(@.side == 'BANK_LINE')]")).hasSize(1);
        assertThat((List<?>) JsonPath.read(body, "$.items[?(@.side == 'OPEN_ITEM')]")).hasSize(3);
        mvc.perform(get("/api/bank-lines").param("statementId", statement.toString()).param("state", "UNMATCHED")
                        .with(sandbox.as(TestSandbox.ANALYST, READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].lineNo").value(9));
        mvc.perform(get("/api/money-accounts").with(sandbox.as(TestSandbox.ANALYST, READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.code == 'PCB-EGP')].unmatchedCount").value(1))
                .andExpect(jsonPath("$.items[?(@.code == 'PCB-EGP')].proposedCount").value(1));
    }

    @Test
    void theAnalystsLeftoverIsApprovedByTheFinanceManagerAfterClaimingNeverByItsProposer() throws Exception {
        UUID statement = processPcb();
        Map<Integer, Row> lines = lines(statement);
        UUID line9 = lines.get(9).id();

        // the candidate finder ranks NE-20261101 first (exact amount, outside the date window)
        mvc.perform(get("/api/bank-lines/" + line9 + "/candidates").with(sandbox.as(TestSandbox.ANALYST, READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.candidates[0].openItemKey").value("REMIT:NILE:NE-20261101"))
                .andExpect(jsonPath("$.candidates[0].amountDeltaMinor").value(0))
                .andExpect(jsonPath("$.candidates[0].reasons[1]").value("outside_window"));

        UUID group = propose(TestSandbox.ANALYST, line9, "REMIT:NILE:NE-20261101", 532_524, null);
        Map<String, Object> proposed = group(group);
        assertThat(proposed).containsEntry("state", "PROPOSED").containsEntry("actor_kind", "HUMAN");
        UUID request = (UUID) proposed.get("approval_request_id");
        assertThat(request).isNotNull();

        // the proposer can neither claim nor approve it
        mvc.perform(post("/api/match-groups/" + group + "/claim")
                        .header(HttpHeaders.IF_MATCH, "\"" + groupVersion(group) + "\"")
                        .with(sandbox.as(TestSandbox.ANALYST, CHECKER)).with(xsrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("segregation_of_duties"));
        mvc.perform(post("/api/match-groups/claim-next").with(sandbox.as(TestSandbox.ANALYST, CHECKER)).with(xsrf()))
                .andExpect(status().isNoContent());
        int requestVersion = approvalVersion(request);
        int selfStatus = mvc.perform(post("/api/approval-requests/" + request + "/decisions")
                        .header(HttpHeaders.IF_MATCH, "\"" + requestVersion + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\": \"APPROVE\"}")
                        .with(sandbox.as(TestSandbox.ANALYST, CHECKER)).with(xsrf()))
                .andReturn().getResponse().getStatus();
        assertThat(selfStatus).isIn(403, 409, 422);

        // deciding without the lease is refused
        mvc.perform(post("/api/approval-requests/" + request + "/decisions")
                        .header(HttpHeaders.IF_MATCH, "\"" + approvalVersion(request) + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\": \"APPROVE\"}")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("lease_not_held"));

        // the finance manager claims the queue's next proposal: the analyst's group
        String claimed = mvc.perform(post("/api/match-groups/claim-next")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(group.toString()))
                .andExpect(jsonPath("$.claimedBy").value(sandbox.user(TestSandbox.FINANCE_MANAGER).toString()))
                .andExpect(jsonPath("$.actions.canApprove").value(true))
                .andReturn().getResponse().getContentAsString();
        int version = JsonPath.read(claimed, "$.approvalVersion");
        mvc.perform(post("/api/approval-requests/" + request + "/decisions")
                        .header(HttpHeaders.IF_MATCH, "\"" + version + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\": \"APPROVE\"}")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isOk());

        assertThat(group(group)).containsEntry("state", "APPROVED")
                .containsEntry("approved_by", sandbox.user(TestSandbox.FINANCE_MANAGER))
                .containsEntry("claimed_by", null);
        assertThat(lines(statement).get(9).state()).isEqualTo("MATCHED");
        assertThat(count("select count(*) from ledger.business_event where tenant_id = :t and event_key = '"
                + BankingEvents.bankLineMatchedKey(group) + "'")).isEqualTo(1);
        assertThat(count("select count(*) from audit_event where tenant_id = :t and action = 'match.approved'"))
                .isEqualTo(1);
        // NE-20261101 fully cleared: its remittance statement is asked to move POSTED -> BANKED
        assertThat(BankingFixtures.jobs(sandbox.tenantId(), "intake.transition-statement"))
                .anyMatch(p -> p.contains("BANKED") && p.contains(remittanceStatement("NILE:NE-20261101")));
    }

    @Test
    void theAmbiguousGroupIsResolvedByAMakerAndARejectionFreesTheLine() throws Exception {
        UUID statement = processPcb();
        Map<Integer, Row> lines = lines(statement);
        Row line7 = lines.get(7);
        UUID ambiguous = line7.group();

        mvc.perform(post("/api/match-groups/" + ambiguous + "/claim").header(HttpHeaders.IF_MATCH,
                                "\"" + groupVersion(ambiguous) + "\"")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("match_group_not_proposed"));

        // a resolution must propose exactly the ambiguous group's lines
        mvc.perform(post("/api/match-groups").contentType(MediaType.APPLICATION_JSON)
                        .content(proposal(lines.get(9).id(), "REMIT:NILE:NE-20261101", 532_524, ambiguous))
                        .with(sandbox.as(TestSandbox.ANALYST, CHECKER)).with(xsrf()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("resolve_lines_mismatch"));

        UUID resolution = propose(TestSandbox.ANALYST, line7.id(), "REMIT:NILE:NE-20261115", 2_830_938, ambiguous);
        assertThat(group(ambiguous)).containsEntry("state", "REJECTED")
                .containsEntry("rejection_reason", "resolved by " + resolution);
        assertThat(group(resolution)).containsEntry("state", "PROPOSED").containsEntry("strategy", "MANUAL");
        assertThat(lines(statement).get(7).group()).isEqualTo(resolution);

        // the checker rejects it: the line is UNMATCHED again and the engine leaves it alone
        UUID request = (UUID) group(resolution).get("approval_request_id");
        claim(TestSandbox.FINANCE_MANAGER, resolution);
        mvc.perform(post("/api/approval-requests/" + request + "/decisions")
                        .header(HttpHeaders.IF_MATCH, "\"" + approvalVersion(request) + "\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\": \"REJECT\", \"reason\": \"wrong statement\"}")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isOk());
        assertThat(group(resolution)).containsEntry("state", "REJECTED")
                .containsEntry("rejection_reason", "wrong statement");
        Row after = lines(statement).get(7);
        assertThat(after.state()).isEqualTo("UNMATCHED");
        assertThat(after.group()).isNull();
    }

    @Test
    void twoCheckersNeverGetTheSameProposalAndLeasesExpireAndRelease() throws Exception {
        UUID statement = processPcb();
        Map<Integer, Row> lines = lines(statement);
        UUID first = propose(TestSandbox.ANALYST, lines.get(9).id(), "REMIT:NILE:NE-20261101", 532_524, null);
        UUID second = propose(TestSandbox.ANALYST, lines.get(7).id(), "REMIT:NILE:NE-20261118", 2_830_938,
                lines.get(7).group());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<String>> claims = List.of(
                    () -> claimNextId(TestSandbox.FINANCE_MANAGER), () -> claimNextId(TestSandbox.OWNER));
            List<String> ids = new ArrayList<>();
            for (Future<String> f : pool.invokeAll(claims)) {
                ids.add(f.get());
            }
            assertThat(ids).containsExactlyInAnyOrder(first.toString(), second.toString());
        } finally {
            pool.shutdown();
        }
        // the queue is empty for a third checker; a holder gets its own lease back
        mvc.perform(post("/api/match-groups/claim-next").with(sandbox.as(TestSandbox.ACCOUNTANT, CHECKER))
                        .with(xsrf()))
                .andExpect(status().isNoContent());
        String held = claimNextId(TestSandbox.FINANCE_MANAGER);
        UUID heldId = UUID.fromString(held);

        // releasing needs the lease and the version
        mvc.perform(post("/api/match-groups/" + heldId + "/release").with(sandbox.as(TestSandbox.FINANCE_MANAGER,
                        CHECKER)).with(xsrf()))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.code").value("if_match_required"));
        mvc.perform(post("/api/match-groups/" + heldId + "/release").header(HttpHeaders.IF_MATCH, "\"999\"")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(post("/api/match-groups/" + heldId + "/release")
                        .header(HttpHeaders.IF_MATCH, "\"" + groupVersion(heldId) + "\"")
                        .with(sandbox.as(TestSandbox.ACCOUNTANT, CHECKER)).with(xsrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("lease_not_held"));
        mvc.perform(post("/api/match-groups/" + heldId + "/release")
                        .header(HttpHeaders.IF_MATCH, "\"" + groupVersion(heldId) + "\"")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.claimedBy").doesNotExist());
        assertThat(claimNextId(TestSandbox.ACCOUNTANT)).isEqualTo(held);

        // an expired lease returns the proposal to the queue
        UUID other = heldId.equals(first) ? second : first;
        owner().sql("update banking.match_group set claim_expires_at = claim_expires_at - interval '1 hour' "
                        + "where id = :id")
                .param("id", other).update();
        mvc.perform(post("/api/match-groups/" + other + "/claim")
                        .header(HttpHeaders.IF_MATCH, "\"" + groupVersion(other) + "\"")
                        .with(sandbox.as(TestSandbox.TREASURER, CHECKER)).with(xsrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.claimedBy").value(sandbox.user(TestSandbox.TREASURER).toString()));
    }

    @Test
    void anApprovedMatchIsReversedOnlyOnceItsJournalIsPosted() throws Exception {
        UUID statement = processPcb();
        Row line8 = lines(statement).get(8);
        UUID group = line8.group();

        mvc.perform(post("/api/match-groups/" + group + "/reverse")
                        .header(HttpHeaders.IF_MATCH, "\"" + groupVersion(group) + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"wrong remittance\"}")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("match_not_posted_yet"));

        BankingFixtures.markPosted(sandbox.tenantId(), BankingEvents.bankLineMatchedKey(group));
        mvc.perform(post("/api/match-groups/" + group + "/reverse")
                        .header(HttpHeaders.IF_MATCH, "\"" + groupVersion(group) + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"wrong remittance\"}")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("REVERSED"))
                .andExpect(jsonPath("$.reversalReason").value("wrong remittance"));
        Row after = lines(statement).get(8);
        assertThat(after.state()).isEqualTo("UNMATCHED");
        assertThat(count("select count(*) from ledger.business_event where tenant_id = :t and event_key = '"
                + BankingEvents.bankMatchReversedKey(group) + "'")).isEqualTo(1);

        // the engine never proposes the reversed solution again, even after the clock moves
        owner().sql("update banking.bank_line set auto_match_at = null where id = :id").param("id", after.id())
                .update();
        asSystem(transactions, sandbox.tenantId(), status -> jobs.enqueue(BankingJobs.AUTO_MATCH,
                new AutoMatchJob(sandbox.entityId(), seed.accounts().getFirst().id())));
        runBankingJobs();
        assertThat(lines(statement).get(8).state()).isEqualTo("UNMATCHED");

        mvc.perform(post("/api/match-groups/" + group + "/reverse")
                        .header(HttpHeaders.IF_MATCH, "\"" + groupVersion(group) + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"again\"}")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("match_not_approved"));
    }

    @Test
    void manualProposalsAreCheckedAgainstWhatIsStillOpen() throws Exception {
        UUID statement = processPcb();
        Map<Integer, Row> lines = lines(statement);
        UUID line9 = lines.get(9).id();
        // NE-20261104 is reserved by line 5's approved (unposted) match
        mvc.perform(post("/api/match-groups").contentType(MediaType.APPLICATION_JSON)
                        .content(proposal(line9, "REMIT:NILE:NE-20261104", 532_524, null))
                        .with(sandbox.as(TestSandbox.ANALYST, CHECKER)).with(xsrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("allocation_exceeds_open_amount"));
        mvc.perform(post("/api/match-groups").contentType(MediaType.APPLICATION_JSON)
                        .content(proposal(line9, "REMIT:NILE:NE-99999999", 532_524, null))
                        .with(sandbox.as(TestSandbox.ANALYST, CHECKER)).with(xsrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("open_item_not_found"));
        mvc.perform(post("/api/match-groups").contentType(MediaType.APPLICATION_JSON)
                        .content(proposal(lines.get(1).id(), "REMIT:NILE:NE-20261101", 532_524, null))
                        .with(sandbox.as(TestSandbox.ANALYST, CHECKER)).with(xsrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("bank_line_not_unmatched"));
        // paying more than the item leaves the surplus to SUSPENSE: allowed, then a short allocation is flagged
        UUID partial = propose(TestSandbox.ANALYST, line9, "REMIT:NILE:NE-20261101", 500_000, null);
        Map<String, Object> g = group(partial);
        assertThat(g).containsEntry("difference_minor", 32_524L).containsEntry("difference_account_key", "SUSPENSE");
        assertThat(String.valueOf(g.get("evidence"))).contains("SHORT");
    }

    /** M7 of the R2 review: no posting rule takes VAT of a line without VAT treatment. */
    @Test
    void codingWithoutVatTreatmentRefusesVat() throws Exception {
        UUID statement = processPcb();
        owner().sql("update legal_entity set mode = 'BOOKS' where id = :e").param("e", sandbox.entityId()).update();
        UUID line = lines(statement).get(9).id();
        for (String tax : List.of("\"vatTreatment\": \"NONE\"", "\"taxCode\": \"EG-EXEMPT\"")) {
            mvc.perform(post("/api/bank-lines/" + line + "/coding").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"category\": \"CODED\", \"lines\": [{\"accountId\": \"" + UUID.randomUUID()
                                    + "\", \"netMinor\": 100000, \"vatMinor\": 14000, " + tax + "}]}")
                            .header(HttpHeaders.IF_MATCH, "\"" + owner().sql(
                                    "select version from banking.bank_line where id = :id").param("id", line)
                                    .query(Integer.class).single() + "\"")
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .with(sandbox.as(TestSandbox.ACCOUNTANT, "banking:read", "banklines:code")).with(xsrf()))
                    .andExpect(status().isUnprocessableContent())
                    .andExpect(jsonPath("$.code").value("vat_not_allowed"));
        }
    }

    // --- process-statement ------------------------------------------------------------------------------------------

    @Test
    void aStatementThatDoesNotContinueRaisesAStatementGapAndIsProcessedOnce() {
        UUID statement = BankingFixtures.bankStatement(world, "PCB-EGP", 38_000_000L, false);
        publish(statement);
        runBankingJobs();
        assertThat(lines(statement)).hasSize(10);
        List<String> drafts = BankingFixtures.jobs(sandbox.tenantId(), "disputes.raise-exceptions");
        assertThat(drafts).anyMatch(p -> p.contains("STATEMENT_GAP:" + statement) && p.contains("\"exposureMinor\":2509")
                || p.contains("STATEMENT_GAP:" + statement) && p.contains("\"exposureMinor\": 2509"));
        assertThat(owner().sql("select statement_gap_minor from banking.money_account where id = :id")
                .param("id", seed.accounts().getFirst().id()).query(Long.class).single()).isEqualTo(-2_509L);

        // a re-delivered job changes nothing
        publish(statement);
        runBankingJobs();
        assertThat(count("select count(*) from banking.bank_line where tenant_id = :t")).isEqualTo(10);
        assertThat(count("select count(*) from audit_event where tenant_id = :t "
                + "and action = 'bankstatement.processed'")).isEqualTo(1);
    }

    @Test
    void aStatementOfABankWithoutAnAccountFailsTheJob() {
        UUID statement = BankingFixtures.bankStatement(world, "PCB-EGP", Long.MIN_VALUE, false);
        owner().sql("update intake.statement set counterparty_party_id = :p where id = :id")
                .param("p", world.parties().get("NILE")).param("id", statement).update();
        JobHandler handler = handler(BankingJobs.PROCESS_STATEMENT);
        Throwable failure = catchThrowable(() -> asSystem(transactions, sandbox.tenantId(), status -> {
            try {
                handler.handle(context.getBean(tools.jackson.databind.json.JsonMapper.class).valueToTree(
                        new StatementPublished(statement, sandbox.entityId(), StatementKind.BANK,
                                world.parties().get("NILE"), 1, null)));
            } catch (Exception e) {
                throw e instanceof RuntimeException r ? r : new IllegalStateException(e);
            }
            return null;
        }));
        assertThat(failure).isInstanceOf(DomainException.class).hasMessageContaining("create it and retry");
    }

    @Test
    void theMt940DtbStatementCategorizesTheTransferAndFeeAndMatchesShipHubByReference() {
        UUID statement = BankingFixtures.bankStatement(world, "DTB-EGP", Long.MIN_VALUE, true);
        publish(statement);
        runBankingJobs();
        Map<Integer, Row> lines = lines(statement);
        List<String> categories = lines.values().stream().filter(r -> r.category() != null)
                .map(Row::category).sorted().toList();
        assertThat(categories).containsExactly("BANK_CHARGES", "OWN_TRANSFER");
        assertThat(owner().sql("select category_reference from banking.bank_line where statement_id = :s "
                        + "and category = 'OWN_TRANSFER'")
                .param("s", statement).query(String.class).single()).isEqualTo("XFER-20261112");
        assertThat(owner().sql("select count(*) from banking.bank_line where statement_id = :s and bank_reference "
                        + "is not null and transaction_code is not null")
                .param("s", statement).query(Long.class).single()).isEqualTo(lines.size());
        List<String> matched = owner().sql("""
                        select g.strategy from banking.match_group g
                        where g.tenant_id = :t and g.state = 'APPROVED' order by g.strategy
                        """)
                .param("t", sandbox.tenantId()).query(String.class).list();
        assertThat(matched).hasSize(3).allMatch(s -> s.equals("EXACT_REFERENCE") || s.equals("NORMALIZED_REFERENCE"));
    }

    // --- rules ------------------------------------------------------------------------------------------------------

    @Test
    void ruleVersionsAreDraftedActivatedAndSuperseded() throws Exception {
        String body = """
                {"code": "BANK-CHARGES", "name": "Charges v2", "priority": 5, "direction": "OUT",
                 "narrationAny": ["عمولة تحويل", "عمولة تحويل", "SWIFT FEE"], "category": "BANK_CHARGES"}
                """;
        String created = mvc.perform(post("/api/bank-rules").contentType(MediaType.APPLICATION_JSON).content(body)
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, MANAGER)).with(xsrf()))
                .andExpect(status().isCreated())
                .andExpect(header().exists(HttpHeaders.ETAG))
                .andExpect(jsonPath("$.ruleVersion").value(2))
                .andExpect(jsonPath("$.state").value("DRAFT"))
                .andExpect(jsonPath("$.narrationAny.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(created, "$.id");
        mvc.perform(post("/api/bank-rules").contentType(MediaType.APPLICATION_JSON).content(body)
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, MANAGER)).with(xsrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("bank_rule_draft_exists"));
        mvc.perform(post("/api/bank-rules").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\": \"EMPTY\", \"name\": \"n\", \"direction\": \"ANY\", "
                                + "\"category\": \"BANK_CHARGES\"}")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, MANAGER)).with(xsrf()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("invalid_bank_rule"));
        mvc.perform(post("/api/bank-rules/" + id + "/activate").with(sandbox.as(TestSandbox.FINANCE_MANAGER, MANAGER))
                        .with(xsrf()))
                .andExpect(status().isPreconditionRequired());
        mvc.perform(post("/api/bank-rules/" + id + "/activate").header(HttpHeaders.IF_MATCH, "\"7\"")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, MANAGER)).with(xsrf()))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("stale_version"));
        mvc.perform(post("/api/bank-rules/" + id + "/activate").header(HttpHeaders.IF_MATCH, "\"0\"")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, MANAGER)).with(xsrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("ACTIVE"));
        mvc.perform(post("/api/bank-rules/" + id + "/activate").header(HttpHeaders.IF_MATCH, "\"1\"")
                        .with(sandbox.as(TestSandbox.FINANCE_MANAGER, MANAGER)).with(xsrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("bank_rule_not_draft"));
        mvc.perform(get("/api/bank-rules").param("code", "BANK-CHARGES")
                        .with(sandbox.as(TestSandbox.ANALYST, READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].state").value("ACTIVE"))
                .andExpect(jsonPath("$.items[1].state").value("SUPERSEDED"));
    }

    // --- reconciliation ---------------------------------------------------------------------------------------------

    @Test
    void theReconciliationStatementExplainsTheBankBalanceByItsOutstandingLines() throws Exception {
        UUID statement = processPcb();
        for (Row row : lines(statement).values()) {
            if (row.group() != null && row.state().equals("MATCHED")) {
                BankingFixtures.markPosted(sandbox.tenantId(), BankingEvents.bankLineMatchedKey(row.group()));
            }
        }
        String body = mvc.perform(get("/api/reconciliation-statement")
                        .param("moneyAccountId", seed.accounts().getFirst().id().toString())
                        .with(sandbox.as(TestSandbox.ANALYST, READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asOf").value("2026-11-30"))
                .andExpect(jsonPath("$.complete").value(true))
                .andExpect(jsonPath("$.bankBalanceMinor").value(45_142_245L))
                .andReturn().getResponse().getContentAsString();
        long bank = ((Number) JsonPath.read(body, "$.bankBalanceMinor")).longValue();
        long book = ((Number) JsonPath.read(body, "$.bookBalanceMinor")).longValue();
        long bankNotInBook = ((Number) JsonPath.read(body, "$.bankNotInBookMinor")).longValue();
        long bookNotInBank = ((Number) JsonPath.read(body, "$.bookNotInBankMinor")).longValue();
        long unexplained = ((Number) JsonPath.read(body, "$.unexplainedDifferenceMinor")).longValue();
        assertThat(unexplained).isEqualTo(bank - bankNotInBook + bookNotInBank - book);
        // without the posting engine no journal exists here: every line is "bank not in book"
        List<String> reasons = JsonPath.read(body, "$.bankNotInBook[*].reason");
        assertThat(reasons).hasSize(10).contains("Not matched yet", "Match proposed, waiting for approval");
        mvc.perform(get("/api/reconciliation-statement")
                        .param("moneyAccountId", seed.accounts().getFirst().id().toString())
                        .param("asOf", "2026-10-01")
                        .with(sandbox.as(TestSandbox.ANALYST, READ)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("as_of_before_opening"));
    }

    // --- isolation --------------------------------------------------------------------------------------------------

    @Test
    void anotherTenantSeesNoneOfIt() throws Exception {
        UUID statement = processPcb();
        UUID group = lines(statement).get(5).group();
        TestSandbox other = TestSandbox.create(mvc);
        mvc.perform(get("/api/match-groups/" + group).with(other.as(TestSandbox.ANALYST, READ)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/bank-lines").with(other.as(TestSandbox.ANALYST, READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get("/api/bank-lines/" + lines(statement).get(9).id() + "/candidates")
                        .with(other.as(TestSandbox.ANALYST, READ)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/match-groups/" + group + "/reverse").header(HttpHeaders.IF_MATCH, "\"1\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"x\"}")
                        .with(other.as(TestSandbox.FINANCE_MANAGER, CHECKER)).with(xsrf()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/money-accounts").with(other.as(TestSandbox.ANALYST, READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    record Row(UUID id, int lineNo, String state, String category, UUID group) {
    }

    UUID processPcb() {
        UUID statement = BankingFixtures.bankStatement(world, "PCB-EGP", Long.MIN_VALUE, false);
        publish(statement);
        runBankingJobs();
        return statement;
    }

    void publish(UUID statement) {
        asSystem(transactions, sandbox.tenantId(), status -> jobs.enqueue(BankingJobs.PROCESS_STATEMENT,
                new StatementPublished(statement, sandbox.entityId(), StatementKind.BANK,
                        owner().sql("select counterparty_party_id from intake.statement where id = :id")
                                .param("id", statement).query(UUID.class).single(), 1, null)));
    }

    void runBankingJobs() {
        JobHandler[] handlers = {handler(BankingJobs.PROCESS_STATEMENT), handler(BankingJobs.AUTO_MATCH)};
        for (int i = 0; i < 20 && TestJobRunners.runDue(context, handlers) > 0; i++) {
            // drain
        }
    }

    JobHandler handler(String type) {
        return context.getBeansOfType(JobHandler.class).values().stream().filter(h -> h.type().equals(type))
                .findFirst().orElseThrow();
    }

    Map<Integer, Row> lines(UUID statement) {
        Map<Integer, Row> rows = new HashMap<>();
        owner().sql("""
                        select id, line_no, state, category, match_group_id from banking.bank_line
                        where statement_id = :s order by line_no
                        """)
                .param("s", statement)
                .query((rs, n) -> rows.put(rs.getInt("line_no"), new Row(rs.getObject("id", UUID.class),
                        rs.getInt("line_no"), rs.getString("state"), rs.getString("category"),
                        rs.getObject("match_group_id", UUID.class))))
                .list();
        return rows;
    }

    Map<String, Object> group(UUID id) {
        return owner().sql("""
                        select state, strategy, actor_kind, ambiguous, approval_request_id, approved_by, claimed_by,
                               rejection_reason, difference_minor, difference_account_key, evidence::text as evidence
                        from banking.match_group where id = :id
                        """)
                .param("id", id)
                .query((rs, n) -> {
                    Map<String, Object> m = new HashMap<>();
                    for (String c : List.of("state", "strategy", "actor_kind", "rejection_reason",
                            "difference_account_key", "evidence")) {
                        m.put(c, rs.getString(c));
                    }
                    m.put("ambiguous", rs.getBoolean("ambiguous"));
                    m.put("difference_minor", rs.getLong("difference_minor"));
                    for (String c : List.of("approval_request_id", "approved_by", "claimed_by")) {
                        m.put(c, rs.getObject(c, UUID.class));
                    }
                    return m;
                })
                .single();
    }

    int groupVersion(UUID id) {
        return owner().sql("select version from banking.match_group where id = :id").param("id", id)
                .query(Integer.class).single();
    }

    int approvalVersion(UUID request) {
        return owner().sql("select version from approval_request where id = :id").param("id", request)
                .query(Integer.class).single();
    }

    List<String> openItemKeys(UUID group) {
        return owner().sql("select open_item_key from banking.match_item where match_group_id = :g and side = "
                        + "'OPEN_ITEM' order by open_item_key")
                .param("g", group).query(String.class).list();
    }

    String remittanceStatement(String key) {
        return owner().sql("select id::text from intake.statement where tenant_id = :t and statement_key = :k")
                .param("t", sandbox.tenantId()).param("k", key).query(String.class).single();
    }

    long count(String sql) {
        return owner().sql(sql).param("t", sandbox.tenantId()).query(Long.class).single();
    }

    static String proposal(UUID line, String key, long amount, UUID resolves) {
        return "{\"bankLineIds\": [\"" + line + "\"], \"allocations\": [{\"accountKey\": \"REMITTANCE_IN_TRANSIT\", "
                + "\"openItemKey\": \"" + key + "\", \"amountMinor\": " + amount + "}]"
                + (resolves == null ? "" : ", \"resolvesMatchGroupId\": \"" + resolves + "\"") + "}";
    }

    UUID propose(int user, UUID line, String key, long amount, UUID resolves) throws Exception {
        MvcResult result = mvc.perform(post("/api/match-groups").contentType(MediaType.APPLICATION_JSON)
                        .content(proposal(line, key, amount, resolves))
                        .with(sandbox.as(user, CHECKER)).with(xsrf()))
                .andExpect(status().isCreated())
                .andExpect(header().exists(HttpHeaders.LOCATION))
                .andReturn();
        return UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.id"));
    }

    void claim(int user, UUID group) throws Exception {
        mvc.perform(post("/api/match-groups/" + group + "/claim")
                        .header(HttpHeaders.IF_MATCH, "\"" + groupVersion(group) + "\"")
                        .with(sandbox.as(user, CHECKER)).with(xsrf()))
                .andExpect(status().isOk());
    }

    String claimNextId(int user) throws Exception {
        MvcResult result = mvc.perform(post("/api/match-groups/claim-next").with(sandbox.as(user, CHECKER))
                        .with(xsrf()))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }
}
