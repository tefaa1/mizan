package app.mizan.settlement.internal;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.disputes.DisputesJobs;
import app.mizan.intake.IntakeJobs;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.settlement.ContractVersion;
import app.mizan.settlement.SettlementSeedApi;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * {@code settlement.process-statement} on the generator's statements in a real database: matching through
 * {@code commerce.v_shipment}, the planted exceptions as disputes drafts, the business events, the intake transitions,
 * re-issues, footing decisions and the read endpoint.
 */
@PlatformDataTest
class ProcessStatementIT {

    @Autowired
    TransactionTemplate transactions;
    @Autowired
    ProcessStatementHandler handler;
    @Autowired
    SettlementSeedApi seeds;
    @Autowired
    MockMvc mvc;

    final GeneratedWorld world = WorldFixture.world();

    SettlementDb db() {
        SettlementDb db = new SettlementDb();
        List<ContractVersion> installed = asSystem(transactions, db.tenant, s -> seeds.installSeedContracts(db.entity));
        assertThat(installed).hasSize(5);
        // idempotent
        List<ContractVersion> again = asSystem(transactions, db.tenant, s -> seeds.installSeedContracts(db.entity));
        assertThat(again).extracting(ContractVersion::contractId)
                .containsExactlyElementsOf(installed.stream().map(ContractVersion::contractId).toList());
        return db;
    }

    UUID upload(SettlementDb db, GeneratedWorld.ProviderStatement gs, UUID supersedes, Long declared) {
        Map<String, GeneratedWorld.Shipment> byAwb = new java.util.HashMap<>();
        world.shipments().forEach(s -> byAwb.put(s.awb(), s));
        gs.lines().forEach(l -> {
            GeneratedWorld.Shipment s = byAwb.get(l.awb());
            if (s != null) {
                db.shipment(s);
            }
        });
        return db.statement(gs, supersedes, declared);
    }

    void process(SettlementDb db, UUID statement) {
        asSystem(transactions, db.tenant, s -> {
            handler.process(statement);
            return null;
        });
    }

    List<JsonNode> drafts(SettlementDb db) {
        List<JsonNode> drafts = new ArrayList<>();
        for (Map<String, Object> job : db.jobs(DisputesJobs.RAISE_EXCEPTIONS)) {
            WorldFixture.JSON.readTree((String) job.get("payload")).get("drafts").forEach(drafts::add);
        }
        return drafts;
    }

    List<String> transitions(SettlementDb db, UUID statement) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> job : db.jobs(IntakeJobs.TRANSITION_STATEMENT)) {
            JsonNode payload = WorldFixture.JSON.readTree((String) job.get("payload"));
            if (payload.get("statementId").asString().equals(statement.toString())) {
                out.add(payload.get("from").asString() + "->" + payload.get("to").asString());
            }
        }
        return out;
    }

    JsonNode event(SettlementDb db, String key) {
        String payload = owner().sql("""
                        select payload::text from ledger.business_event where tenant_id = :t and event_key = :key
                        """).param("t", db.tenant).param("key", key).query(String.class).single();
        return WorldFixture.JSON.readTree(payload);
    }

    @Test
    void theHardLayoutNileStatementFlagsExactlyItsPlantedCasesAndPosts() throws Exception {
        SettlementDb db = db();
        GeneratedWorld.ProviderStatement gs = world.statement("NILE", "NE-20261126", 1);
        UUID id = upload(db, gs, null, gs.netMinor());

        process(db, id);
        process(db, id); // a redelivered job changes nothing

        assertThat(owner().sql("select count(*) from settlement.settlement_line where statement_id = :id")
                .param("id", id).query(Long.class).single()).isEqualTo(gs.lines().size());
        assertThat(owner().sql("""
                        select count(*) from settlement.settlement_line
                        where statement_id = :id and status = 'POSTED' and match_method = 'EXACT_AWB'
                        """).param("id", id).query(Long.class).single()).isEqualTo(gs.lines().size());
        List<JsonNode> drafts = drafts(db);
        assertThat(drafts).extracting(d -> d.get("type").asString() + "|" + d.get("evidenceKey").asString()
                        + "|" + d.get("exposureMinor").asLong())
                .containsExactlyInAnyOrder(
                        "FEE_OVERCHARGE|FEE_OVERCHARGE:NILE:NE-20261126:NE7204109327:DELIVERY|2850",
                        "FEE_OVERCHARGE|FEE_OVERCHARGE:NILE:NE-20261126:NE7204109167:COD_COLLECTION|954",
                        "SHORT_COLLECTION|SHORT_COLLECTION:NILE:NE7204109141|20000");
        assertThat(drafts).allSatisfy(d -> {
            assertThat(d.get("statementId").asString()).isEqualTo(id.toString());
            assertThat(d.get("providerPartyId").asString()).isEqualTo(db.party("NILE").toString());
            assertThat(d.get("shipmentId").asString()).isEqualTo(db.shipments.get(d.get("awb").asString()).toString());
            assertThat(d.get("triggerDate").asString()).isEqualTo(gs.statementDate().toString());
        });
        assertThat(transitions(db, id)).containsExactly("PUBLISHED->MATCHED", "MATCHED->POSTED");

        JsonNode event = event(db, "RemittanceVerified:" + id);
        long cod = 0;
        long fees = 0;
        long vat = 0;
        for (JsonNode line : event.get("lines")) {
            cod += line.get("codMinor").asLong();
            for (JsonNode fee : line.get("fees")) {
                fees += fee.get("netMinor").asLong();
                vat += fee.get("vatMinor").asLong();
            }
        }
        assertThat(event.get("netMinor").asLong()).isEqualTo(gs.netMinor());
        assertThat(cod).isEqualTo(gs.netMinor() + fees + vat);

        mvc.perform(get("/api/statements/" + id + "/settlement").param("size", "10").param("onlyExceptions", "true")
                        .with(session(db.tenant, db.manager, List.of(db.entity), "settlement:read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.providerCode").value("NILE"))
                .andExpect(jsonPath("$.footing.foots").value(true))
                .andExpect(jsonPath("$.totals.lineCount").value(gs.lines().size()))
                .andExpect(jsonPath("$.totals.exceptionLineCount").value(3))
                .andExpect(jsonPath("$.totals.netMinor").value(gs.netMinor()))
                .andExpect(jsonPath("$.lines.items.length()").value(3))
                .andExpect(jsonPath("$.lines.items[?(@.awb == 'NE7204109327')].fees.DELIVERY.expectedMinor")
                        .value(org.hamcrest.Matchers.hasItem(4000)));
    }

    @Test
    void swiftsReissueWaitsForTheFirstRemittanceThenPostsTheDifference() {
        SettlementDb db = db();
        GeneratedWorld.ProviderStatement rev1 = world.statement("SWIFT", "SWF-2026-10", 1);
        GeneratedWorld.ProviderStatement rev2 = world.statement("SWIFT", "SWF-2026-10", 2);
        UUID first = upload(db, rev1, null, rev1.netMinor());
        UUID second = upload(db, rev2, first, rev2.netMinor());

        assertThatThrownBy(() -> process(db, second)).satisfies(failure -> {
            Throwable t = failure;
            while (t != null && !(t instanceof ProcessStatementHandler.PredecessorPending)) {
                t = t.getCause();
            }
            assertThat(t).isNotNull();
        });

        process(db, first);
        assertThat(drafts(db)).isEmpty();
        assertThat(event(db, "RemittanceVerified:" + first).get("netMinor").asLong()).isEqualTo(rev1.netMinor());
        db.setState(first, "POSTED");

        process(db, second);
        JsonNode revised = event(db, "StatementRevised:" + second);
        assertThat(revised.get("netDeltaMinor").asLong()).isEqualTo(39_008);
        assertThat(revised.get("banked").asBoolean()).isFalse();
        assertThat(revised.get("lines")).hasSize(4);
        assertThat(drafts(db)).isEmpty();
        assertThat(owner().sql("""
                        select count(*) from settlement.settlement_line where statement_id = :id and status = 'SUPERSEDED'
                        """).param("id", first).query(Long.class).single()).isEqualTo(rev1.lines().size());
        assertThat(owner().sql("""
                        select count(*) from settlement.settlement_line
                        where statement_id = :id and status = 'POSTED' and shipment_id is not null
                        """).param("id", second).query(Long.class).single()).isEqualTo(rev2.lines().size());
        assertThat(transitions(db, first)).contains("POSTED->SUPERSEDED");
        assertThat(transitions(db, second)).containsExactly("PUBLISHED->MATCHED", "MATCHED->POSTED");
    }

    /**
     * Fix M3: a remitted parcel whose delivery event commerce has not submitted yet (a courier sequence gap) would
     * credit an absent Cash-at-courier item, so its COD would overflow to OVERPAY and the later delivery would open an
     * item nothing nets. The statement waits (nothing settled, a recheck job queued) and settles once the event exists.
     */
    @Test
    void aRemittedParcelWhoseDeliveryEventIsStillDueMakesTheStatementWait() {
        SettlementDb db = db();
        GeneratedWorld.ProviderStatement gs = world.statement("NILE", "NE-20261126", 1);
        Map<String, GeneratedWorld.Shipment> byAwb = new java.util.HashMap<>();
        world.shipments().forEach(s -> byAwb.put(s.awb(), s));
        GeneratedWorld.Shipment late = gs.lines().stream().filter(l -> l.codMinor() > 0)
                .map(l -> byAwb.get(l.awb())).filter(s -> s != null && !s.referenceOnly()
                        && "DELIVERED".equals(s.status()) && "FORWARD".equals(s.kind()))
                .findFirst().orElseThrow();
        UUID lateId = db.shipment(late, false);
        UUID id = upload(db, gs, null, gs.netMinor());

        String payload = """
                {"statementId": "%s", "entityId": "%s", "kind": "REMITTANCE", "counterpartyId": "%s",
                 "revision": 1, "supersedesStatementId": null}""".formatted(id, db.entity, db.party("NILE"));
        asSystem(transactions, db.tenant, s -> {
            handler.handle(WorldFixture.JSON.readTree(payload));
            return null;
        });
        assertThat(owner().sql("select count(*) from settlement.settlement_line where statement_id = :id")
                .param("id", id).query(Long.class).single()).isZero();
        assertThat(owner().sql("select count(*) from ledger.business_event where tenant_id = :t and event_key = :k")
                .param("t", db.tenant).param("k", "RemittanceVerified:" + id).query(Long.class).single()).isZero();
        List<Map<String, Object>> rechecks = db.jobs(app.mizan.settlement.SettlementJobs.PROCESS_STATEMENT);
        assertThat(rechecks).hasSize(1);
        assertThat(WorldFixture.JSON.readTree((String) rechecks.getFirst().get("payload")).get("waitingSince"))
                .isNotNull();

        db.deliveryEvent(lateId, java.sql.Timestamp.from(java.time.Instant.parse("2026-11-20T08:00:00Z")));
        Boolean settled = asSystem(transactions, db.tenant, s -> handler.process(id, java.time.Instant.now()));
        assertThat(settled).isTrue();
        assertThat(owner().sql("select count(*) from settlement.settlement_line where statement_id = :id")
                .param("id", id).query(Long.class).single()).isEqualTo(gs.lines().size());
    }

    @Test
    void aStatementThatDoesNotFootIsHeldUntilAManagerWhoDidNotUploadItAcceptsTheLines() throws Exception {
        SettlementDb db = db();
        GeneratedWorld.ProviderStatement gs = world.statement("NILE", "NE-20261104", 1);
        UUID id = upload(db, gs, null, gs.netMinor() + 5_000);

        process(db, id);

        assertThat(owner().sql("select count(*) from settlement.settlement_line where statement_id = :id and "
                + "status = 'HELD'").param("id", id).query(Long.class).single()).isEqualTo(gs.lines().size());
        assertThat(transitions(db, id)).containsExactly("PUBLISHED->DOES_NOT_FOOT");
        assertThat(drafts(db)).extracting(d -> d.get("type").asString() + "|" + d.get("exposureMinor").asLong())
                .containsExactlyInAnyOrder("FEE_OVERCHARGE|1710", "STATEMENT_DOES_NOT_FOOT|5000");
        assertThat(owner().sql("select count(*) from ledger.business_event where tenant_id = :t "
                + "and source_module <> 'commerce'")
                .param("t", db.tenant).query(Long.class).single()).isZero();
        db.setState(id, "DOES_NOT_FOOT");

        String body = "{\"decision\": \"ACCEPT_LINES\", \"reason\": \"The bank credit matches the lines\"}";
        String path = "/api/statements/" + id + "/footing-decision";
        mvc.perform(post(path).with(session(db.tenant, db.uploader, List.of(db.entity), "statements:decide-footing"))
                        .with(xsrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("segregation_of_duties"));
        mvc.perform(post(path).with(session(db.tenant, db.manager, List.of(db.entity), "statements:decide-footing"))
                        .with(xsrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.statementState").value("POSTED"))
                .andExpect(jsonPath("$.postedLineCount").value(gs.lines().size()));
        mvc.perform(post(path).with(session(db.tenant, db.manager, List.of(db.entity), "statements:decide-footing"))
                        .with(xsrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("statement_not_held"));

        assertThat(transitions(db, id)).containsExactly("PUBLISHED->DOES_NOT_FOOT", "DOES_NOT_FOOT->MATCHED",
                "MATCHED->POSTED");
        JsonNode event = event(db, "RemittanceVerified:" + id);
        assertThat(event.get("lines")).hasSize(gs.lines().size());
        mvc.perform(get("/api/statements/" + id + "/settlement")
                        .with(session(db.tenant, db.manager, List.of(db.entity), "settlement:read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.footing.foots").value(false))
                .andExpect(jsonPath("$.footing.decision").value("ACCEPT_LINES"))
                .andExpect(jsonPath("$.footing.decidedBy").value(db.manager.toString()));
    }

    @Test
    void providersAndContractsAreServedPerEntity() throws Exception {
        SettlementDb db = db();
        mvc.perform(get("/api/providers").with(session(db.tenant, db.manager, List.of(db.entity), "settlement:read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(5))
                .andExpect(jsonPath("$.items[0].code").value("CANAL"))
                .andExpect(jsonPath("$.items[?(@.code == 'SHIPHUB')].kind").value(
                        org.hamcrest.Matchers.hasItem("AGGREGATOR")));
        mvc.perform(get("/api/providers/" + db.party("SWIFT") + "/contract")
                        .with(session(db.tenant, db.manager, List.of(db.entity), "settlement:read")))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("ETag", "\"1\""))
                .andExpect(jsonPath("$.providerCode").value("SWIFT"))
                .andExpect(jsonPath("$.terms.rateCard").isArray());
        // another tenant's entity sees nothing of it
        SettlementDb other = new SettlementDb();
        mvc.perform(get("/api/providers/" + db.party("SWIFT") + "/contract")
                        .with(session(other.tenant, other.manager, List.of(other.entity), "settlement:read")))
                .andExpect(status().isNotFound());
    }
}
