package app.mizan.disputes;

import static app.mizan.platform.TestSandbox.FINANCE_MANAGER;
import static app.mizan.platform.TestSandbox.OWNER;
import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.platform.TestSandbox;
import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.DocumentRef;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.text.CsvSafe;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.WorldGenerator;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * docs/spec/disputes.md 15.4: the R1 tour steps 10-12 over HTTP on a sandbox of the seed tenant, with the generator's
 * planted cases (the Swift DNR trio, the Swift claim response, the expiring Nile overcharge) and the seed contracts.
 */
@PlatformDataTest
class DisputesFlowIT {

    static final UUID SEED_SWIFT = UUID.fromString("00000000-0000-0000-0005-000000000001");
    static final UUID SEED_NILE = UUID.fromString("00000000-0000-0000-0005-000000000002");
    static final String READ = "disputes:read";
    static final String MANAGE = "claims:manage";

    static GeneratedWorld world;

    @Autowired
    MockMvc mvc;
    @Autowired
    TransactionTemplate transactions;
    @Autowired
    ApplicationContext context;
    @Autowired
    JsonMapper json;
    @Autowired
    DisputesSeedApi seedApi;
    @Autowired
    Documents documents;
    @Autowired
    JobQueue jobs;

    TestSandbox sandbox;
    UUID swift;
    UUID nile;

    @BeforeEach
    void setUp() throws Exception {
        if (world == null) {
            world = WorldGenerator.generate(GeneratorConfig.defaults());
        }
        sandbox = TestSandbox.create(mvc);
        swift = Ids.remap(SEED_SWIFT, sandbox.tenantId());
        nile = Ids.remap(SEED_NILE, sandbox.tenantId());
        contract("SWIFT", swift);
        contract("NILE", nile);
    }

    // --- the tour ---------------------------------------------------------------------------------------------------

    @Test
    void tourStepsTenToTwelve() throws Exception {
        raiseTourExceptions();

        // the three DNR exceptions, the third capped at 2,000.00 by the Swift liability rule
        JsonNode dnr = getJson("/api/exceptions?type=DELIVERED_NOT_REMITTED&providerPartyId=" + swift, READ);
        assertThat(dnr.get("items")).hasSize(3);
        List<String> ids = new ArrayList<>();
        long claimable = 0;
        for (JsonNode e : dnr.get("items")) {
            ids.add(e.get("id").asString());
            claimable += e.get("claimableMinor").asLong();
            assertThat(e.get("state").asString()).isEqualTo("OPEN");
        }
        assertThat(claimable).isEqualTo(90600 + 77700 + 200000);
        JsonNode capped = item(dnr, "SW40320058");
        assertThat(capped.get("capped").asBoolean()).isTrue();
        assertThat(capped.get("liabilityCapMinor").asLong()).isEqualTo(200000);
        assertThat(capped.get("liabilityRule").asString()).isEqualTo("DECLARED_VALUE_CAPPED");

        // the expiring queue holds the Nile overcharge (deadline 6 Dec, 2 business days away)
        JsonNode expiring = getJson("/api/exceptions?expiringWithinBusinessDays=5", READ);
        JsonNode nileOvercharge = item(expiring, world.planted("NILE_EXPIRING_FEE_OVERCHARGE").awb());
        assertThat(nileOvercharge.get("deadlineDate").asString()).isEqualTo("2026-12-06");
        assertThat(nileOvercharge.get("businessDaysToDeadline").asInt()).isEqualTo(2);
        assertThat(nileOvercharge.get("exposureMinor").asLong()).isEqualTo(1710);
        assertThat(nileOvercharge.get("component").asString()).isEqualTo("FEE");
        assertThat(nileOvercharge.get("feeType").asString()).isEqualTo("DELIVERY");

        // step 10: claim, evidence, submit, acknowledge
        MvcResult created = mvc.perform(post("/api/claims").with(sandbox.as(OWNER, MANAGE, READ)).with(xsrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("exceptionIds", ids)))).andReturn();
        assertThat(created.getResponse().getStatus()).as(created.getResponse().getContentAsString()).isEqualTo(201);
        assertThat(created.getResponse().getHeader(HttpHeaders.ETAG)).isEqualTo("\"0\"");
        JsonNode claim = json.readTree(created.getResponse().getContentAsString());
        String claimId = claim.get("id").asString();
        assertThat(created.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo("/api/claims/" + claimId);
        assertThat(claim.get("number").asString()).isEqualTo("CLM-2026-0001");
        assertThat(claim.get("state").asString()).isEqualTo("DRAFT");
        assertThat(claim.get("claimableMinor").asLong()).isEqualTo(368300);
        assertThat(claim.get("lines")).hasSize(3);
        assertThat(claim.get("lines").get(0).get("awb").asString()).isEqualTo("SW40319948");
        assertThat(claim.get("lines").get(2).get("claimableMinor").asLong()).isEqualTo(200000);
        assertThat(claim.get("lines").get(2).get("exposureMinor").asLong()).isEqualTo(263200);

        String preview = mvc.perform(get("/api/claims/" + claimId + "/evidence-pack").with(sandbox.as(OWNER, READ)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(preview).contains("Draft - not sent").contains("data-print-lang=\"bilingual\"");
        assertCsvSafe(mvc.perform(get("/api/claims/" + claimId + "/evidence.csv").with(sandbox.as(OWNER, READ)))
                .andReturn());

        claim = command("/api/claims/" + claimId + "/submit", "{\"digits\": \"LATIN\"}", "\"0\"", 200);
        assertThat(claim.get("state").asString()).isEqualTo("SUBMITTED");
        assertThat(claim.get("submittedOn").asString()).isEqualTo("2026-12-02");
        assertThat(claim.get("responseDueOn").asString()).isEqualTo("2026-12-16");
        assertThat(claim.get("recipientEmail").asString()).isEqualTo("settlements@swift-courier.example");
        Map<String, Object> email = owner().sql("""
                        select kind, subject_type, subject_id, metadata::text as metadata from document where id = :id
                        """)
                .param("id", UUID.fromString(claim.get("emailDocumentId").asString())).query().singleRow();
        assertThat(email.get("kind")).isEqualTo("EMAIL");
        assertThat(email.get("subject_id")).hasToString(claimId);
        JsonNode emailMeta = json.readTree((String) email.get("metadata"));
        assertThat(emailMeta.get("subject").asString()).contains("CLM-2026-0001");
        assertThat(emailMeta.get("attachments")).hasSize(2);
        assertThat(emailMeta.get("attachments").get(0).get("fileName").asString()).endsWith(".csv");
        MvcResult pack = mvc.perform(get("/api/claims/" + claimId + "/evidence-pack").with(sandbox.as(OWNER, READ)))
                .andReturn();
        assertThat(pack.getResponse().getHeader(HttpHeaders.ETAG))
                .isEqualTo("\"" + claim.get("evidencePackDocumentId").asString() + "\"");
        assertThat(pack.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("Draft - not sent")
                .contains("lang=\"ar\"").contains("lang=\"en\"");
        assertCsvSafe(mvc.perform(get("/api/claims/" + claimId + "/evidence.csv").with(sandbox.as(OWNER, READ)))
                .andReturn());

        claim = command("/api/claims/" + claimId + "/acknowledge",
                "{\"acknowledgedOn\": \"2026-12-02\", \"providerReference\": \"SWC-2026-1187\"}", etag(claim), 200);
        assertThat(claim.get("state").asString()).isEqualTo("ACKNOWLEDGED");
        assertThat(claim.get("acknowledgedOn").asString()).isEqualTo("2026-12-02");

        // step 11: the courier's response file decides 2 ACCEPTED, 1 REJECTED
        UUID response = publishClaimResponse();
        runResponseJob(response);
        claim = getJson("/api/claims/" + claimId, READ);
        assertThat(claim.get("state").asString()).isEqualTo("RESPONDED");
        assertThat(claim.get("lines").findValuesAsString("decision"))
                .containsExactly("ACCEPTED", "ACCEPTED", "REJECTED");
        assertThat(claim.get("lines").get(2).get("reasonCode").asString()).isEqualTo("RTS-CONFIRMED");
        assertThat(claim.get("acceptedMinor").asLong()).isEqualTo(168300);
        int responded = claim.get("version").asInt();
        runResponseJob(response); // a re-run of the same file changes nothing
        assertThat(getJson("/api/claims/" + claimId, READ).get("version").asInt()).isEqualTo(responded);

        // the credit note equals the outstanding accepted total: auto-allocated, two RECOVERED, the claim SETTLED
        String creditNote = """
                {"kind": "CREDIT_NOTE", "documentNumber": "SWC-2026-1187", "documentDate": "2026-12-02",
                 "netMinor": 168300, "vatMinor": 0, "amountMinor": 168300, "currency": "EGP"}""";
        MvcResult recorded = recovery(claimId, creditNote, etag(claim), "tour-credit-note");
        assertThat(recorded.getResponse().getStatus()).as(recorded.getResponse().getContentAsString()).isEqualTo(201);
        JsonNode recovery = json.readTree(recorded.getResponse().getContentAsString());
        assertThat(recovery.get("amountMinor").asLong()).isEqualTo(168300);
        assertThat(recovery.get("allocatedMinor").asLong()).isEqualTo(168300);
        assertThat(recovery.get("receivableKey").asString()).isEqualTo("REMIT:SWIFT:CN-SWC-2026-1187");
        assertThat(recovery.get("allocations")).hasSize(2);
        MvcResult replay = recovery(claimId, creditNote, etag(claim), "tour-credit-note");
        assertThat(json.readTree(replay.getResponse().getContentAsString()).get("id").asString())
                .isEqualTo(recovery.get("id").asString());
        Map<String, Object> event = owner().sql("""
                        select event_type, payload::text as payload from ledger.business_event
                        where tenant_id = :t and event_key = :k
                        """)
                .param("t", sandbox.tenantId()).param("k", "ClaimRecovered:" + recovery.get("id").asString())
                .query().singleRow();
        assertThat(event.get("event_type")).isEqualTo("ClaimRecovered");
        JsonNode payload = json.readTree((String) event.get("payload"));
        assertThat(payload.get("allocations")).hasSize(2);
        assertThat(payload.get("providerCode").asString()).isEqualTo("SWIFT");
        claim = getJson("/api/claims/" + claimId, READ);
        assertThat(claim.get("state").asString()).isEqualTo("SETTLED");
        assertThat(claim.get("lines").findValuesAsString("exceptionState"))
                .containsExactly("RECOVERED", "RECOVERED", "REJECTED");

        // the finance manager accepts the RTS-CONFIRMED rejection: CLOSED
        String rejected = claim.get("lines").get(2).get("exceptionId").asString();
        claim = command("/api/claims/" + claimId + "/lines/" + rejected + "/accept-rejection",
                "{\"note\": \"RTS confirmed by the courier feed\"}", etag(claim), 200,
                sandbox.as(FINANCE_MANAGER, "claims:accept-rejection", READ));
        assertThat(claim.get("state").asString()).isEqualTo("CLOSED");
        assertThat(claim.get("closedOn").asString()).isEqualTo("2026-12-02");
        assertThat(auditActions("claim", claimId)).contains("claim.created", "claim.submitted", "claim.acknowledged",
                "claim.responded", "claim.settled", "claim.rejection_accepted", "claim.closed");

        // step 12: the clock advances 10 business days; the Nile overcharge expires and is proposed for write-off
        MvcResult advanced = mvc.perform(post("/api/demo/clock/advance").with(sandbox.as(OWNER, "demo:clock"))
                .with(xsrf()).contentType(MediaType.APPLICATION_JSON).content("{\"businessDays\": 10}")).andReturn();
        assertThat(advanced.getResponse().getStatus()).as(advanced.getResponse().getContentAsString())
                .isEqualTo(200);
        runJobs("platform.clock-advanced", DisputesJobs.DETECT);
        String nileId = nileOvercharge.get("id").asString();
        JsonNode expired = item(getJson("/api/exceptions?type=FEE_OVERCHARGE&state=WRITE_OFF_REQUESTED", READ),
                world.planted("NILE_EXPIRING_FEE_OVERCHARGE").awb());
        assertThat(expired.get("id").asString()).isEqualTo(nileId);
        assertThat(expired.get("expiredOn").asString()).isEqualTo("2026-12-07");
        assertThat(expired.get("writeOffRequestedMinor").asLong()).isEqualTo(1710);
        String approvalId = expired.get("writeOffApprovalId").asString();
        Map<String, Object> approval = owner().sql("""
                        select subject_type, subject_id, state, maker_id from approval_request where id = :id
                        """)
                .param("id", UUID.fromString(approvalId)).query().singleRow();
        assertThat(approval.get("subject_type")).isEqualTo("WRITE_OFF");
        assertThat(approval.get("subject_id")).hasToString(nileId);
        assertThat(approval.get("state")).isEqualTo("PENDING");
        assertThat(auditActions("exception", nileId)).contains("exception.raised", "exception.expired",
                "exception.write_off_requested");

        MvcResult decided = mvc.perform(post("/api/approval-requests/{id}/decisions", approvalId)
                .with(sandbox.as(FINANCE_MANAGER, "approvals:read", "writeoffs:approve", "approvals:final"))
                .with(xsrf()).header(HttpHeaders.IF_MATCH, "\"0\"").contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\": \"APPROVE\"}")).andReturn();
        assertThat(decided.getResponse().getStatus()).as(decided.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode writtenOff = item(getJson("/api/exceptions?type=FEE_OVERCHARGE&state=WRITTEN_OFF", READ),
                world.planted("NILE_EXPIRING_FEE_OVERCHARGE").awb());
        assertThat(writtenOff.get("writtenOffMinor").asLong()).isEqualTo(1710);
        JsonNode writeOff = json.readTree(owner().sql("""
                        select payload::text from ledger.business_event where tenant_id = :t and event_key = :k
                        """)
                .param("t", sandbox.tenantId()).param("k", "WriteOffApproved:" + nileId).query(String.class)
                .single());
        assertThat(writeOff.get("amountMinor").asLong()).isEqualTo(1710);
        assertThat(writeOff.get("component").asString()).isEqualTo("FEE");
        assertThat(writeOff.get("feeType").asString()).isEqualTo("DELIVERY");
        assertThat(writeOff.get("providerCode").asString()).isEqualTo("NILE");
    }

    /** Fix M4: the stored AWB is the normalized one, the suffix of the SHIPMENT:{awb} key recoveries post to. */
    @Test
    void anExceptionStoresTheNormalizedAwbOfItsLedgerKey() {
        ExceptionDraft draft = new ExceptionDraft(sandbox.entityId(), ExceptionType.DELIVERED_NOT_REMITTED,
                "DELIVERED_NOT_REMITTED:SWIFT:M4-CHECK", swift, null, "sw-4031-9948", null, List.of(), 1000, "EGP",
                LocalDate.of(2026, 12, 1), json.createObjectNode());
        Integer raised = asSystem(transactions, sandbox.tenantId(), s -> seedApi.raise(List.of(draft)));
        assertThat(raised).isEqualTo(1);
        String awb = owner().sql("""
                        select awb from disputes.exception_item where tenant_id = :t and evidence_key = :k
                        """)
                .param("t", sandbox.tenantId()).param("k", "DELIVERED_NOT_REMITTED:SWIFT:M4-CHECK")
                .query(String.class).single();
        assertThat(awb).isEqualTo("SW40319948");
    }

    /**
     * Fix M2: a COD write-off never exceeds the Cash-at-courier item. Here no SHIPMENT item is open for the DNR trio (the
     * courier remitted, or nothing is left), so expiry resolves the DNR exceptions instead of proposing a write-off that
     * could not post; the FEE overcharge still expires into its write-off proposal.
     */
    @Test
    void anExpiredDnrWhoseCashAtCourierItemIsClearedIsDismissedNotWrittenOff() throws Exception {
        raiseTourExceptions();
        Long open = owner().sql("""
                        select count(*) from ledger.v_open_item
                        where tenant_id = :t and item_key like 'SHIPMENT:SW%' and closed_on is null and balance_minor > 0
                        """)
                .param("t", sandbox.tenantId()).query(Long.class).single();
        assertThat(open).isZero();
        for (int i = 0; i < 3; i++) { // past the 60 business-day DNR window of the Swift contract
            MvcResult advanced = mvc.perform(post("/api/demo/clock/advance").with(sandbox.as(OWNER, "demo:clock"))
                    .with(xsrf()).contentType(MediaType.APPLICATION_JSON).content("{\"businessDays\": 30}"))
                    .andReturn();
            assertThat(advanced.getResponse().getStatus()).as(advanced.getResponse().getContentAsString())
                    .isEqualTo(200);
            runJobs("platform.clock-advanced", DisputesJobs.DETECT);
        }
        JsonNode dnr = getJson("/api/exceptions?type=DELIVERED_NOT_REMITTED", READ);
        assertThat(dnr.get("items")).hasSize(3);
        for (JsonNode e : dnr.get("items")) {
            assertThat(e.get("state").asString()).as(e.toString()).isEqualTo("DISMISSED");
            assertThat(e.get("dismissalReason").asString()).startsWith("Remitted by the courier");
        }
        Long writeOffs = owner().sql("""
                        select count(*) from approval_request r join disputes.exception_item e on e.id = r.subject_id
                        where r.tenant_id = :t and r.subject_type = 'WRITE_OFF' and e.type = 'DELIVERED_NOT_REMITTED'
                        """)
                .param("t", sandbox.tenantId()).query(Long.class).single();
        assertThat(writeOffs).isZero();
        assertThat(item(getJson("/api/exceptions?type=FEE_OVERCHARGE", READ),
                world.planted("NILE_EXPIRING_FEE_OVERCHARGE").awb()).get("state").asString())
                .isEqualTo("WRITE_OFF_REQUESTED");
    }

    // --- commands, guards and problems ------------------------------------------------------------------------------

    @Test
    void commandsGuardTheirStatesVersionsAndInputs() throws Exception {
        raiseTourExceptions();
        JsonNode dnr = getJson("/api/exceptions?type=DELIVERED_NOT_REMITTED", READ);
        JsonNode first = dnr.get("items").get(0);
        String id = first.get("id").asString();

        // stale If-Match, missing If-Match
        assertThat(status(post("/api/exceptions/" + id + "/dismiss").with(sandbox.as(OWNER, MANAGE)).with(xsrf())
                .header(HttpHeaders.IF_MATCH, "\"7\"").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\": \"x\"}"))).isEqualTo(412);
        assertThat(status(post("/api/exceptions/" + id + "/dismiss").with(sandbox.as(OWNER, MANAGE)).with(xsrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"x\"}"))).isEqualTo(428);

        // an OPEN exception cannot be written off
        MvcResult illegal = mvc.perform(post("/api/exceptions/" + id + "/write-off-request")
                .with(sandbox.as(OWNER, "writeoffs:request")).with(xsrf()).header(HttpHeaders.IF_MATCH, "\"0\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"x\"}")).andReturn();
        assertThat(illegal.getResponse().getStatus()).isEqualTo(409);
        assertThat(json.readTree(illegal.getResponse().getContentAsString()).get("code").asString())
                .isEqualTo("illegal_transition");

        // dismiss, then the exception cannot be claimed
        JsonNode dismissed = command("/api/exceptions/" + id + "/dismiss", "{\"reason\": \"Paid in the next remittance\"}",
                "\"0\"", 200);
        assertThat(dismissed.get("state").asString()).isEqualTo("DISMISSED");
        assertThat(dismissed.get("dismissalReason").asString()).isEqualTo("Paid in the next remittance");
        MvcResult invalid = mvc.perform(post("/api/claims").with(sandbox.as(OWNER, MANAGE)).with(xsrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"exceptionIds\": [\"" + id + "\", \"" + Ids.newId() + "\"]}")).andReturn();
        assertThat(invalid.getResponse().getStatus()).isEqualTo(409);
        JsonNode problem = json.readTree(invalid.getResponse().getContentAsString());
        assertThat(problem.get("code").asString()).isEqualTo("claim_lines_invalid");
        assertThat(problem.get("invalid").findValuesAsString("reason")).containsExactly("NOT_OPEN", "NOT_FOUND");

        // mixed providers
        String nileId = item(getJson("/api/exceptions?type=FEE_OVERCHARGE", READ),
                world.planted("NILE_EXPIRING_FEE_OVERCHARGE").awb()).get("id").asString();
        MvcResult mixed = mvc.perform(post("/api/claims").with(sandbox.as(OWNER, MANAGE)).with(xsrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"exceptionIds\": [\""
                        + dnr.get("items").get(1).get("id").asString() + "\", \"" + nileId + "\"]}")).andReturn();
        assertThat(json.readTree(mixed.getResponse().getContentAsString()).get("invalid")
                .findValuesAsString("reason")).contains("MIXED_PROVIDER");

        // raising the same evidence key again changes nothing
        Integer again = asSystem(transactions, sandbox.tenantId(), s -> seedApi.raise(tourDrafts()));
        assertThat(again).isZero();
    }

    @Test
    void aManualDecisionAndARecoveryBelowTheAcceptedTotalNeedExplicitAllocations() throws Exception {
        raiseTourExceptions();
        JsonNode claim = createAndSubmitTrio();
        String claimId = claim.get("id").asString();
        String a = claim.get("lines").get(0).get("exceptionId").asString();
        // a manual decision on a SUBMITTED claim implies the acknowledgement and RESPONDED
        claim = command("/api/claims/" + claimId + "/lines/" + a + "/decision",
                "{\"acceptedMinor\": 50000, \"reasonCode\": \"PARTIAL-PROOF\"}", etag(claim), 200);
        assertThat(claim.get("state").asString()).isEqualTo("RESPONDED");
        assertThat(claim.get("lines").get(0).get("decision").asString()).isEqualTo("PARTIAL");
        assertThat(claim.get("acknowledgedOn").asString()).isEqualTo("2026-12-02");

        MvcResult required = recovery(claimId, """
                {"kind": "BANK_TRANSFER", "documentNumber": "TRX-1", "documentDate": "2026-12-02",
                 "netMinor": 30000, "vatMinor": 0, "amountMinor": 30000, "currency": "EGP"}""", etag(claim), "k-1");
        assertThat(required.getResponse().getStatus()).isEqualTo(409);
        assertThat(json.readTree(required.getResponse().getContentAsString()).get("code").asString())
                .isEqualTo("allocation_required");

        MvcResult over = recovery(claimId, """
                {"kind": "BANK_TRANSFER", "documentNumber": "TRX-2", "documentDate": "2026-12-02",
                 "netMinor": 60000, "vatMinor": 0, "amountMinor": 60000, "currency": "EGP",
                 "allocations": [{"exceptionId": "%s", "amountMinor": 60000}]}""".formatted(a), etag(claim), "k-2");
        assertThat(over.getResponse().getStatus()).isEqualTo(409);
        assertThat(json.readTree(over.getResponse().getContentAsString()).get("code").asString())
                .isEqualTo("over_recovery");

        // fix M1: explicit allocations must take the whole amount (disputes.md 9.7), else the rest never posts
        MvcResult under = recovery(claimId, """
                {"kind": "BANK_TRANSFER", "documentNumber": "TRX-U", "documentDate": "2026-12-02",
                 "netMinor": 50000, "vatMinor": 0, "amountMinor": 50000, "currency": "EGP",
                 "allocations": [{"exceptionId": "%s", "amountMinor": 30000}]}""".formatted(a), etag(claim), "k-u");
        assertThat(under.getResponse().getStatus()).as(under.getResponse().getContentAsString()).isEqualTo(422);
        assertThat(json.readTree(under.getResponse().getContentAsString()).get("code").asString())
                .isEqualTo("amount_mismatch");

        MvcResult explicit = recovery(claimId, """
                {"kind": "BANK_TRANSFER", "documentNumber": "TRX-3", "documentDate": "2026-12-02",
                 "netMinor": 50000, "vatMinor": 0, "amountMinor": 50000, "currency": "EGP",
                 "allocations": [{"exceptionId": "%s", "amountMinor": 50000}]}""".formatted(a), etag(claim), "k-3");
        assertThat(explicit.getResponse().getStatus()).as(explicit.getResponse().getContentAsString())
                .isEqualTo(201);
        assertThat(json.readTree(explicit.getResponse().getContentAsString()).get("receivableKey").asString())
                .isEqualTo("REMIT:SWIFT:CLAIM-CLM-2026-0001");
        claim = getJson("/api/claims/" + claimId, READ);
        assertThat(claim.get("state").asString()).isEqualTo("RESPONDED"); // two lines still undecided
        assertThat(claim.get("lines").get(0).get("recoveredMinor").asLong()).isEqualTo(50000);

        MvcResult duplicate = recovery(claimId, """
                {"kind": "BANK_TRANSFER", "documentNumber": "TRX-3", "documentDate": "2026-12-02",
                 "netMinor": 1, "vatMinor": 0, "amountMinor": 1, "currency": "EGP",
                 "allocations": [{"exceptionId": "%s", "amountMinor": 1}]}""".formatted(a), etag(claim), "k-4");
        assertThat(duplicate.getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void aLumpSumWaitsForItsApprovalAndIsSharedByLargestRemainder() throws Exception {
        raiseTourExceptions();
        JsonNode claim = createAndSubmitTrio();
        String claimId = claim.get("id").asString();
        MvcResult lump = recovery(claimId, """
                {"kind": "LUMP_SUM", "documentNumber": "LS-1", "documentDate": "2026-12-02",
                 "netMinor": 100000, "vatMinor": 0, "amountMinor": 100000, "currency": "EGP"}""", etag(claim),
                "lump-1");
        assertThat(lump.getResponse().getStatus()).as(lump.getResponse().getContentAsString()).isEqualTo(202);
        JsonNode recovery = json.readTree(lump.getResponse().getContentAsString());
        assertThat(recovery.get("state").asString()).isEqualTo("PENDING_APPROVAL");
        assertThat(recovery.get("proposedAllocations").findValues("amountMinor").stream().mapToLong(JsonNode::asLong)
                .sum()).isEqualTo(100000);
        assertThat(recovery.get("proposedAllocations").findValues("amountMinor").stream().map(JsonNode::asLong)
                .toList()).containsExactly(24599L, 21097L, 54304L);
        String approvalId = recovery.get("approvalRequestId").asString();
        MvcResult decided = mvc.perform(post("/api/approval-requests/{id}/decisions", approvalId)
                .with(sandbox.as(FINANCE_MANAGER, "approvals:read", "claims:accept-rejection")).with(xsrf())
                .header(HttpHeaders.IF_MATCH, "\"0\"").contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\": \"APPROVE\"}")).andReturn();
        assertThat(decided.getResponse().getStatus()).as(decided.getResponse().getContentAsString()).isEqualTo(200);
        claim = getJson("/api/claims/" + claimId, READ);
        assertThat(claim.get("state").asString()).isEqualTo("SETTLED");
        assertThat(claim.get("lines").findValuesAsString("decision")).containsExactly("PARTIAL", "PARTIAL", "PARTIAL");
        assertThat(claim.get("recoveredMinor").asLong()).isEqualTo(100000);
        assertThat(claim.get("recoveries").get(0).get("state").asString()).isEqualTo("ALLOCATED");
    }

    @Test
    void concurrentRecoveriesNeverOverRecover() throws Exception {
        raiseTourExceptions();
        JsonNode claim = createAndSubmitTrio();
        String claimId = claim.get("id").asString();
        for (int i = 0; i < 3; i++) {
            String exceptionId = claim.get("lines").get(i).get("exceptionId").asString();
            long accepted = claim.get("lines").get(i).get("claimedMinor").asLong();
            claim = command("/api/claims/" + claimId + "/lines/" + exceptionId + "/decision",
                    "{\"acceptedMinor\": " + accepted + "}", etag(claim), 200);
        }
        String version = etag(claim);
        String body = """
                {"kind": "BANK_TRANSFER", "documentNumber": "TRX-%d", "documentDate": "2026-12-02",
                 "netMinor": 368300, "vatMinor": 0, "amountMinor": 368300, "currency": "EGP"}""";
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                int n = i;
                Callable<Integer> call = () -> recovery(claimId, body.formatted(n), version, "race-" + n)
                        .getResponse().getStatus();
                results.add(pool.submit(call));
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : results) {
                statuses.add(f.get());
            }
            assertThat(statuses).containsOnlyOnce(201);
        } finally {
            pool.shutdownNow();
        }
        claim = getJson("/api/claims/" + claimId, READ);
        assertThat(claim.get("recoveredMinor").asLong()).isEqualTo(368300);
        assertThat(claim.get("state").asString()).isEqualTo("CLOSED");
        Long allocated = owner().sql("""
                        select coalesce(sum(amount_minor), 0) from disputes.recovery_allocation where claim_id = :c
                        """)
                .param("c", UUID.fromString(claimId)).query(Long.class).single();
        assertThat(allocated).isEqualTo(368300);
    }

    @Test
    void anotherTenantOrEntityNeverSeesTheClaimOrItsDocuments() throws Exception {
        raiseTourExceptions();
        JsonNode claim = createAndSubmitTrio();
        String claimId = claim.get("id").asString();
        UUID other = createTenant("SANDBOX");
        UUID otherUser = createUser(other, "analyst", "Other Analyst");
        UUID otherEntity = createEntity(other, "EG01");
        for (String path : List.of("", "/evidence-pack", "/evidence.csv")) {
            assertThat(status(get("/api/claims/" + claimId + path)
                    .with(session(other, otherUser, List.of(otherEntity), READ)))).as(path).isEqualTo(404);
        }
        assertThat(getJson("/api/exceptions", READ, session(other, otherUser, List.of(otherEntity), READ))
                .get("items")).isEmpty();
        // a second entity of the sandbox tenant sees nothing of EG01 either
        UUID second = createEntity(sandbox.tenantId(), "EG02");
        assertThat(status(get("/api/claims/" + claimId).with(session(sandbox.tenantId(), sandbox.user(OWNER),
                List.of(second), READ)))).isEqualTo(404);
    }

    // --- fixtures ---------------------------------------------------------------------------------------------------

    /** The seed contract of a provider (terms without the rate card, which settlement stores apart). */
    void contract(String code, UUID provider) throws Exception {
        ObjectNode terms;
        try (InputStream in = getClass().getResourceAsStream("/seed/contracts/" + code + ".json")) {
            terms = (ObjectNode) json.readTree(in);
        }
        terms.remove("rateCard");
        owner().sql("""
                        insert into settlement.provider_contract (id, tenant_id, entity_id, provider_party_id, kind,
                            version, effective_from, currency, calendar_id, terms, created_at)
                        select :id, :t, e.id, :p, 'COURIER', 1, date '2026-01-01', 'EGP', e.calendar_id,
                               cast(:terms as jsonb), now()
                        from legal_entity e where e.id = :e
                        """)
                .param("id", Ids.newId()).param("t", sandbox.tenantId()).param("e", sandbox.entityId())
                .param("p", provider).param("terms", json.writeValueAsString(terms)).update();
    }

    List<ExceptionDraft> tourDrafts() {
        List<ExceptionDraft> drafts = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            GeneratedWorld.PlantedCase p = world.planted("SWIFT_DNR_" + i);
            ObjectNode evidence = json.createObjectNode();
            evidence.put("summaryEn", "Delivered on " + p.facts().get("deliveredOn") + ", not remitted");
            ObjectNode row = evidence.putArray("rows").addObject();
            row.put("source", "COURIER_STATUS");
            row.put("reference", p.awb());
            ObjectNode fields = row.putObject("fields");
            fields.put("AWB", p.awb());
            fields.put("Order", (String) p.facts().get("orderRef"));
            fields.put("Delivered on", p.facts().get("deliveredOn").toString());
            drafts.add(new ExceptionDraft(sandbox.entityId(), ExceptionType.DELIVERED_NOT_REMITTED,
                    (String) p.facts().get("evidenceKey"), swift, null, p.awb(), null, List.of(),
                    ((Number) p.facts().get("exposureMinor")).longValue(), "EGP",
                    (LocalDate) p.facts().get("deliveredOn"), evidence));
        }
        GeneratedWorld.PlantedCase n = world.planted("NILE_EXPIRING_FEE_OVERCHARGE");
        ObjectNode evidence = json.createObjectNode();
        evidence.put("feeType", "DELIVERY");
        evidence.put("vatMinor", ((Number) n.facts().get("overchargeVatMinor")).longValue());
        drafts.add(new ExceptionDraft(sandbox.entityId(), ExceptionType.FEE_OVERCHARGE,
                (String) n.facts().get("evidenceKey"), nile, null, n.awb(), null, List.of(),
                ((Number) n.facts().get("exposureMinor")).longValue(), "EGP",
                (LocalDate) n.facts().get("statementDate"), evidence));
        return drafts;
    }

    void raiseTourExceptions() {
        Integer raised = asSystem(transactions, sandbox.tenantId(), s -> seedApi.raise(tourDrafts()));
        assertThat(raised).isEqualTo(4);
    }

    JsonNode createAndSubmitTrio() throws Exception {
        JsonNode dnr = getJson("/api/exceptions?type=DELIVERED_NOT_REMITTED", READ);
        List<String> ids = dnr.get("items").findValuesAsString("id");
        MvcResult created = mvc.perform(post("/api/claims").with(sandbox.as(OWNER, MANAGE, READ)).with(xsrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("exceptionIds", ids)))).andReturn();
        assertThat(created.getResponse().getStatus()).as(created.getResponse().getContentAsString()).isEqualTo(201);
        JsonNode claim = json.readTree(created.getResponse().getContentAsString());
        return command("/api/claims/" + claim.get("id").asString() + "/submit", null, "\"0\"", 200);
    }

    /** The Swift response file of the generator as a published COURIER_RESPONSE statement (intake's line shape). */
    UUID publishClaimResponse() throws Exception {
        List<GeneratedWorld.ClaimResponseLine> rows = world.claimResponse();
        UUID tenant = sandbox.tenantId();
        UUID entity = sandbox.entityId();
        byte[] content = "ticket,awb,decision\r\n".getBytes(StandardCharsets.UTF_8);
        DocumentRef doc = asSystem(transactions, tenant, s -> documents.store(new NewDocument(entity,
                DocumentKind.UPLOAD, null, null, null, "swift-claim-response.csv", "text/csv",
                json.createObjectNode()), content));
        UUID fileId = Ids.newId();
        UUID statementId = Ids.newId();
        UUID uploader = sandbox.user(OWNER);
        owner().sql("""
                        insert into intake.import_file (id, tenant_id, entity_id, file_name, content_type, size_bytes,
                            sha256, document_id, format, kind, counterparty_party_id, state, uploaded_by, uploaded_at,
                            state_changed_at)
                        values (:id, :t, :e, 'swift-claim-response.csv', 'text/csv', :size, :sha, :doc, 'CSV',
                                'COURIER_RESPONSE', :p, 'UPLOADED', :u, now(), now())
                        """)
                .param("id", fileId).param("t", tenant).param("e", entity).param("size", content.length)
                .param("sha", MessageDigest.getInstance("SHA-256").digest(content)).param("doc", doc.id())
                .param("p", swift).param("u", uploader).update();
        owner().sql("""
                        insert into intake.statement (id, tenant_id, entity_id, import_file_id, kind,
                            counterparty_party_id, statement_ref, statement_key, period_start, period_end,
                            statement_date, revision, state, oracle_method, currency, computed_net_minor, line_count,
                            lines_hash, published_at, state_changed_at, created_at)
                        values (:id, :t, :e, :f, 'COURIER_RESPONSE', :p, 'SWC-2026-1187', 'SWIFT:SWC-2026-1187',
                                date '2026-12-02', date '2026-12-02', date '2026-12-02', 1, 'PUBLISHED', 'ROW_IDENTITY',
                                'EGP', 168300, :n, :hash, now(), now(), now())
                        """)
                .param("id", statementId).param("t", tenant).param("e", entity).param("f", fileId).param("p", swift)
                .param("n", rows.size()).param("hash", HexFormat.of().formatHex(new byte[32])).update();
        int no = 0;
        for (GeneratedWorld.ClaimResponseLine r : rows) {
            no++;
            ObjectNode payload = json.createObjectNode();
            payload.put("decision", r.decision());
            payload.put("reasonCode", r.reasonCode());
            payload.put("claimedMinor", r.claimedMinor());
            owner().sql("""
                            insert into intake.statement_line (id, tenant_id, entity_id, statement_id, line_no,
                                line_type, line_key, line_hash, txn_date, reference, reference_normalized, awb,
                                awb_normalized, amount_minor, currency, payload, created_at)
                            values (:id, :t, :e, :s, :no, 'RESPONSE', :key, :hash, :date, :ticket, :ticket, :awb,
                                    commerce.fn_normalize_awb(:awb), :accepted, 'EGP', cast(:payload as jsonb), now())
                            """)
                    .param("id", Ids.newId()).param("t", tenant).param("e", entity).param("s", statementId)
                    .param("no", no).param("key", "RESPONSE:" + r.awb())
                    .param("hash", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(r.awb().getBytes(StandardCharsets.UTF_8))))
                    .param("date", r.responseDate()).param("ticket", r.ticket()).param("awb", r.awb())
                    .param("accepted", r.acceptedMinor()).param("payload", json.writeValueAsString(payload))
                    .update();
        }
        return statementId;
    }

    void runResponseJob(UUID statementId) {
        asSystem(transactions, sandbox.tenantId(), s -> jobs.enqueue(DisputesJobs.PROCESS_RESPONSE,
                Map.of("statementId", statementId.toString(), "entityId", sandbox.entityId().toString(),
                        "kind", "COURIER_RESPONSE", "counterpartyId", swift.toString(), "revision", 1)));
        runJobs(DisputesJobs.PROCESS_RESPONSE);
    }

    void runJobs(String... types) {
        List<String> wanted = List.of(types);
        JobHandler[] handlers = context.getBeansOfType(JobHandler.class).values().stream()
                .filter(h -> wanted.contains(h.type())).toArray(JobHandler[]::new);
        assertThat(handlers).hasSize(types.length);
        for (int i = 0; i < 3; i++) {
            TestJobRunners.runDue(context, handlers);
        }
    }

    // --- HTTP helpers -----------------------------------------------------------------------------------------------

    JsonNode getJson(String path, String... permissions) throws Exception {
        return getJson(path, null, sandbox.as(OWNER, permissions));
    }

    JsonNode getJson(String path, String unused,
            org.springframework.test.web.servlet.request.RequestPostProcessor who) throws Exception {
        MvcResult result = mvc.perform(get(path).with(who)).andReturn();
        assertThat(result.getResponse().getStatus()).as(path + " " + result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    JsonNode command(String path, String body, String ifMatch, int expected) throws Exception {
        return command(path, body, ifMatch, expected, sandbox.as(OWNER, MANAGE, READ));
    }

    JsonNode command(String path, String body, String ifMatch, int expected,
            org.springframework.test.web.servlet.request.RequestPostProcessor who) throws Exception {
        MockHttpServletRequestBuilder request = post(path).with(who).with(xsrf()).header(HttpHeaders.IF_MATCH, ifMatch);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        MvcResult result = mvc.perform(request).andReturn();
        assertThat(result.getResponse().getStatus()).as(path + " " + result.getResponse().getContentAsString())
                .isEqualTo(expected);
        JsonNode dto = json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(result.getResponse().getHeader(HttpHeaders.ETAG)).isEqualTo("\"" + dto.get("version").asInt() + "\"");
        return dto;
    }

    MvcResult recovery(String claimId, String body, String ifMatch, String key) throws Exception {
        return mvc.perform(post("/api/claims/" + claimId + "/recoveries").with(sandbox.as(OWNER, MANAGE, READ))
                .with(xsrf()).header(HttpHeaders.IF_MATCH, ifMatch).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
    }

    int status(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    static String etag(JsonNode dto) {
        return "\"" + dto.get("version").asInt() + "\"";
    }

    static JsonNode item(JsonNode page, String awb) {
        for (JsonNode item : page.get("items")) {
            if (awb.equals(item.path("awb").asString(null))) {
                return item;
            }
        }
        throw new AssertionError("no item with AWB " + awb + " in " + page);
    }

    List<String> auditActions(String subjectType, String subjectId) {
        return owner().sql("""
                        select action from audit_event where tenant_id = :t and subject_type = :st and subject_id = :id
                        order by chain_seq, at, id
                        """)
                .param("t", sandbox.tenantId()).param("st", subjectType).param("id", subjectId)
                .query(String.class).list();
    }

    void assertCsvSafe(MvcResult result) throws Exception {
        assertThat(result.getResponse().getContentType()).startsWith("text/csv");
        assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION)).startsWith("attachment")
                .contains("CLM-2026-0001-evidence.csv");
        String csv = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).startsWith(CsvSafe.BOM);
        for (List<String> row : app.mizan.disputes.internal.CsvCells.split(csv.substring(1))) {
            for (String cell : row) {
                assertThat(CsvSafe.isFormulaSafe(cell, false)).as(cell).isTrue();
            }
        }
    }
}
