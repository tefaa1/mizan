package app.mizan.intake.it;

import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.IntakeTestKit;
import app.mizan.intake.StatementState;
import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.parse.GoldenFiles;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeStore.StatementRow;
import app.mizan.intake.web.IntakePermissions;
import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.security.DemoBrowser;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Business-key revisions, their diff and approval (docs/spec/intake.md 8.7, 8.12, 8.13; tour step 7). */
@PlatformServicesTest
class DedupeAndRevisionIT {

    static final String REV1 = "swift-statement-2026-10.csv";
    static final String REV2 = "swift-statement-2026-10-rev2.csv";

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JsonMapper json;

    @Autowired
    Approvals approvals;

    IntakeTestKit kit;

    @BeforeEach
    void sandboxWithTheSeedTemplates() {
        kit = new IntakeTestKit(context, TestSandbox.create(mvc));
        kit.installSeedTemplates();
    }

    /** The same lines in different bytes: a UTF-8 BOM in front. */
    static byte[] withBom(String file) {
        byte[] bytes = GoldenFiles.file(file);
        byte[] bom = "﻿".getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[bom.length + bytes.length];
        System.arraycopy(bom, 0, out, 0, bom.length);
        System.arraycopy(bytes, 0, out, bom.length, bytes.length);
        return out;
    }

    @Test
    void aReissueOfAPostedStatementPublishesWithItsDiff() throws Exception {
        FileRow rev1 = kit.process(REV1);
        StatementRow first = kit.statement(rev1.statementId());
        kit.transition(first.id(), StatementState.PUBLISHED, StatementState.MATCHED);
        kit.transition(first.id(), StatementState.MATCHED, StatementState.POSTED);

        FileRow same = kit.process("swift-statement-2026-10-bom.csv", withBom(REV1), null, null);
        assertThat(same.state()).isEqualTo(ImportFileState.REJECTED);
        assertThat(same.rejectReason()).isEqualTo(RejectReason.SAME_CONTENT);

        FileRow rev2 = kit.process(REV2);
        assertThat(rev2.state()).isEqualTo(ImportFileState.PUBLISHED);
        StatementRow second = kit.statement(rev2.statementId());
        assertThat(second.revision()).isEqualTo(2);
        assertThat(second.supersedesStatementId()).isEqualTo(first.id());
        assertThat(second.lineCount()).isEqualTo(173);
        assertThat(second.computedNetMinor()).isEqualTo(7_619_105L);
        // REMITTANCE: settlement supersedes the predecessor after applying the difference (D13)
        assertThat(kit.statement(first.id()).state()).isEqualTo(StatementState.POSTED);

        JsonNode diff = getJson("/api/statements/" + second.id() + "/diff");
        assertThat(diff.at("/summary/added").asInt()).isEqualTo(1);
        assertThat(diff.at("/summary/changed").asInt()).isEqualTo(3);
        assertThat(diff.at("/summary/unchanged").asInt()).isEqualTo(169);
        assertThat(diff.at("/summary/removed").asInt()).isZero();
        assertThat(diff.at("/summary/netDeltaMinor").asLong()).isEqualTo(39_008L);
        assertThat(diff.at("/changes/items").toString()).contains("AWB:SW40320533").contains("SW40320210")
                .contains("SW40320276").contains("SW40319960");
        JsonNode added = getJson("/api/statements/" + second.id() + "/diff?change=ADDED");
        assertThat(added.at("/changes/items").size()).isEqualTo(1);
        JsonNode paged = getJson("/api/statements/" + second.id() + "/diff?limit=2");
        assertThat(paged.at("/changes/items").size()).isEqualTo(2);
        assertThat(paged.at("/changes/nextCursor").asString()).isNotBlank();
        MvcResult noPrevious = mvc.perform(get("/api/statements/{id}/diff", first.id())
                .with(kit.sandbox.as(TestSandbox.ANALYST, IntakePermissions.INTAKE_READ))).andReturn();
        assertThat(noPrevious.getResponse().getStatus()).isEqualTo(409);
        assertThat(DemoBrowser.body(noPrevious)).contains("no_previous_revision");

        JsonNode detail = getJson("/api/statements/" + second.id() + "?limit=100");
        assertThat(detail.at("/lines/items").size()).isEqualTo(100);
        String cursor = detail.at("/lines/nextCursor").asString();
        JsonNode rest = getJson("/api/statements/" + second.id() + "?limit=100&cursor=" + cursor);
        assertThat(rest.at("/lines/items").size()).isEqualTo(73);
        assertThat(rest.at("/lines/items/0/lineNo").asInt()).isEqualTo(101);
        JsonNode list = getJson("/api/statements?q=SWIFT:SWF");
        assertThat(list.at("/total").asInt()).isEqualTo(2);
    }

    @Test
    void aReissueOfABankedStatementWaitsForTheRevisionApproval() throws Exception {
        StatementRow first = bankedRev1();
        FileRow rev2 = kit.process(REV2);
        assertThat(rev2.state()).isEqualTo(ImportFileState.VERIFIED);
        StatementRow pending = kit.statement(rev2.statementId());
        assertThat(pending.state()).isEqualTo(StatementState.PENDING);
        ApprovalRequestView request = pendingRevision(pending.id());
        assertThat(request.amount().minor()).isEqualTo(39_008L);

        FileRow again = kit.process("swift-statement-2026-10-rev2-bom.csv", withBom(REV2), null, null);
        assertThat(again.rejectReason()).isEqualTo(RejectReason.REVISION_PENDING);

        MvcResult decided = decide(request, TestSandbox.FINANCE_MANAGER, "APPROVE");
        assertThat(decided.getResponse().getStatus()).as(DemoBrowser.body(decided)).isEqualTo(200);
        assertThat(kit.statement(pending.id()).state()).isEqualTo(StatementState.PUBLISHED);
        assertThat(kit.file(rev2.id()).state()).isEqualTo(ImportFileState.PUBLISHED);
        assertThat(kit.statement(first.id()).state()).isEqualTo(StatementState.BANKED);
    }

    @Test
    void aRejectedRevisionRejectsTheFileAndFreesTheKey() throws Exception {
        bankedRev1();
        FileRow rev2 = kit.process(REV2);
        StatementRow pending = kit.statement(rev2.statementId());
        MvcResult decided = decide(pendingRevision(pending.id()), TestSandbox.FINANCE_MANAGER, "REJECT");
        assertThat(decided.getResponse().getStatus()).as(DemoBrowser.body(decided)).isEqualTo(200);
        assertThat(kit.statement(pending.id()).state()).isEqualTo(StatementState.REJECTED);
        FileRow rejected = kit.file(rev2.id());
        assertThat(rejected.state()).isEqualTo(ImportFileState.REJECTED);
        assertThat(rejected.rejectReason()).isEqualTo(RejectReason.REVISION_REJECTED);
        // a REJECTED file does not block the same bytes
        FileRow retry = kit.process(REV2);
        assertThat(retry.id()).isNotEqualTo(rev2.id());
        assertThat(kit.statement(retry.statementId()).state()).isEqualTo(StatementState.PENDING);
    }

    StatementRow bankedRev1() {
        FileRow rev1 = kit.process(REV1);
        UUID id = rev1.statementId();
        kit.transition(id, StatementState.PUBLISHED, StatementState.MATCHED);
        kit.transition(id, StatementState.MATCHED, StatementState.POSTED);
        kit.transition(id, StatementState.POSTED, StatementState.BANKED);
        return kit.statement(id);
    }

    ApprovalRequestView pendingRevision(UUID statementId) {
        return kit.system(() -> approvals.findPending(ApprovalSubjectTypes.STATEMENT_REVISION, statementId)
                .orElseThrow());
    }

    MvcResult decide(ApprovalRequestView request, int user, String decision) throws Exception {
        return mvc.perform(post("/api/approval-requests/{id}/decisions", request.id())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"" + decision + "\",\"reason\":\"checked\"}")
                        .header("If-Match", "\"" + request.version() + "\"")
                        .with(kit.sandbox.as(user, "approvals:read")).with(xsrf()))
                .andReturn();
    }

    JsonNode getJson(String path) throws Exception {
        MvcResult result = mvc.perform(get(path).with(kit.sandbox.as(TestSandbox.ANALYST,
                IntakePermissions.INTAKE_READ))).andReturn();
        assertThat(result.getResponse().getStatus()).as(path + " " + DemoBrowser.body(result)).isEqualTo(200);
        return json.readTree(DemoBrowser.body(result));
    }
}
