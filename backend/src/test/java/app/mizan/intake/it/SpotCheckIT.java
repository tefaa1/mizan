package app.mizan.intake.it;

import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.IntakeTestKit;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.StatementState;
import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.parse.GoldenFiles;
import app.mizan.intake.internal.parse.OracleTest;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.template.TemplateDslCodec;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.intake.web.IntakePermissions;
import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.security.DemoBrowser;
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
import tools.jackson.databind.node.ObjectNode;

/** UNVERIFIED parses and their 5-row spot checks (docs/spec/intake.md 8.12). */
@PlatformServicesTest
class SpotCheckIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JsonMapper json;

    IntakeTestKit kit;
    UUID swiftTemplate;

    @BeforeEach
    void sandboxWithTheSeedTemplates() {
        kit = new IntakeTestKit(context, TestSandbox.create(mvc));
        swiftTemplate = kit.installSeedTemplates().getFirst().templateId();
    }

    FileRow unverifiedSwift() {
        FileRow file = kit.process("swift-statement-2026-10-tampered.csv", OracleTest.tamperedSwift("10.00", false), null, null);
        assertThat(file.state()).isEqualTo(ImportFileState.UNVERIFIED);
        assertThat(file.oracleMethod()).isEqualTo(OracleMethod.ROW_IDENTITY);
        assertThat(kit.statement(file.statementId()).state()).isEqualTo(StatementState.PENDING);
        return file;
    }

    @Test
    void anApprovedSpotCheckPublishes() throws Exception {
        FileRow file = unverifiedSwift();
        JsonNode opened = spotCheck(file.id(), null, 201);
        assertThat(opened.at("/rows").size()).isEqualTo(5);
        assertThat(opened.at("/rows/0/cells").size()).isPositive();
        assertThat(opened.at("/rows/0/line/lineNo").asInt()).isPositive();
        JsonNode again = spotCheck(file.id(), null, 200);
        assertThat(again.at("/approvalRequestId")).isEqualTo(opened.at("/approvalRequestId"));
        assertThat(again.at("/rows").toString()).isEqualTo(opened.at("/rows").toString());

        MvcResult decided = decide(UUID.fromString(opened.at("/approvalRequestId").asString()),
                TestSandbox.FINANCE_MANAGER, "APPROVE");
        assertThat(decided.getResponse().getStatus()).as(DemoBrowser.body(decided)).isEqualTo(200);
        FileRow published = kit.file(file.id());
        assertThat(published.state()).isEqualTo(ImportFileState.PUBLISHED);
        assertThat(kit.statement(file.statementId()).state()).isEqualTo(StatementState.PUBLISHED);
        assertThat(kit.statement(file.statementId()).declaredNetMinor())
                .isNotEqualTo(kit.statement(file.statementId()).computedNetMinor());
    }

    @Test
    void aRejectedSpotCheckRejectsTheFileAndSuspendsTheTemplate() throws Exception {
        FileRow file = unverifiedSwift();
        JsonNode opened = spotCheck(file.id(), null, 201);
        MvcResult decided = decide(UUID.fromString(opened.at("/approvalRequestId").asString()),
                TestSandbox.FINANCE_MANAGER, "REJECT");
        assertThat(decided.getResponse().getStatus()).as(DemoBrowser.body(decided)).isEqualTo(200);
        FileRow rejected = kit.file(file.id());
        assertThat(rejected.state()).isEqualTo(ImportFileState.REJECTED);
        assertThat(rejected.rejectReason()).isEqualTo(RejectReason.SPOT_CHECK_REJECTED);
        assertThat(kit.statement(file.statementId()).state()).isEqualTo(StatementState.REJECTED);
        assertThat(kit.template(swiftTemplate).state()).isEqualTo(TemplateState.SUSPENDED);
    }

    @Test
    void theTemplateAuthorCannotSignTheMapperSpotCheck() throws Exception {
        FileRow file = unverifiedSwift();
        ObjectNode body = json.createObjectNode();
        body.put("kind", "REMITTANCE").put("name", "Swift by hand")
                .put("counterpartyPartyId", kit.party("SWIFT").toString())
                .set("dsl", TemplateDslCodec.write(GoldenFiles.manifests().get("swift-csv").dsl()));
        MvcResult mapped = mvc.perform(post("/api/import-files/{id}/mapping", file.id())
                        .contentType(MediaType.APPLICATION_JSON).content(body.toString())
                        .with(kit.sandbox.as(TestSandbox.ANALYST, IntakePermissions.TEMPLATES_AUTHOR)).with(xsrf()))
                .andReturn();
        assertThat(mapped.getResponse().getStatus()).as(DemoBrowser.body(mapped)).isEqualTo(201);
        JsonNode response = json.readTree(DemoBrowser.body(mapped));
        assertThat(response.at("/preview/outcome").asString()).isEqualTo("UNVERIFIED");
        UUID template = UUID.fromString(response.at("/template/id").asString());

        JsonNode opened = spotCheck(file.id(), template, 201);
        assertThat(opened.at("/templateAuthorId").asString()).isEqualTo(kit.sandbox.user(TestSandbox.ANALYST)
                .toString());
        UUID request = UUID.fromString(opened.at("/approvalRequestId").asString());
        MvcResult byAuthor = decide(request, TestSandbox.ANALYST, "APPROVE");
        assertThat(byAuthor.getResponse().getStatus()).isEqualTo(409);
        assertThat(DemoBrowser.body(byAuthor)).contains("maker_cannot_decide");
        MvcResult byManager = decide(request, TestSandbox.FINANCE_MANAGER, "APPROVE");
        assertThat(byManager.getResponse().getStatus()).as(DemoBrowser.body(byManager)).isEqualTo(200);
        assertThat(kit.template(template).spotCheckPassedAt()).isNotNull();
    }

    @Test
    void aVerifiedFileHasNoSpotCheck() throws Exception {
        FileRow file = kit.process("swift-statement-2026-10.csv");
        JsonNode problem = spotCheck(file.id(), null, 409);
        assertThat(problem.at("/code").asString()).isEqualTo("spot_check_not_applicable");
    }

    JsonNode spotCheck(UUID fileId, UUID templateId, int status) throws Exception {
        var request = post("/api/import-files/{id}/spot-check", fileId)
                .with(kit.sandbox.as(TestSandbox.ACCOUNTANT, IntakePermissions.INTAKE_UPLOAD)).with(xsrf());
        if (templateId != null) {
            request.contentType(MediaType.APPLICATION_JSON).content("{\"templateId\":\"" + templateId + "\"}");
        }
        MvcResult result = mvc.perform(request).andReturn();
        assertThat(result.getResponse().getStatus()).as(DemoBrowser.body(result)).isEqualTo(status);
        return json.readTree(DemoBrowser.body(result));
    }

    MvcResult decide(UUID requestId, int user, String decision) throws Exception {
        return mvc.perform(post("/api/approval-requests/{id}/decisions", requestId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"" + decision + "\",\"reason\":\"looked at the rows\"}")
                        .header("If-Match", "\"0\"")
                        .with(kit.sandbox.as(user, "approvals:read")).with(xsrf()))
                .andReturn();
    }
}
