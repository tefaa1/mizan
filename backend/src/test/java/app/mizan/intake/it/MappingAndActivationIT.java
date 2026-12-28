package app.mizan.intake.it;

import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.IntakeApi;
import app.mizan.intake.IntakeTestKit;
import app.mizan.intake.internal.parse.GoldenFiles;
import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.template.TemplateDslCodec;
import app.mizan.intake.internal.template.TemplateManifest;
import app.mizan.intake.internal.template.TemplateSource;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.intake.web.IntakePermissions;
import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.security.DemoBrowser;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Tour step 6: Nile's new layout goes to the mapper, is mapped by hand and activated (docs/spec/intake.md 8.9-8.10). */
@PlatformServicesTest
class MappingAndActivationIT {

    static final String NILE_V2 = "nile-statement-2026-11-26.xlsx";

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JsonMapper json;

    IntakeTestKit kit;
    UUID nileV1;

    @BeforeEach
    void sandboxWithTheSeedTemplates() {
        kit = new IntakeTestKit(context, TestSandbox.create(mvc));
        List<IntakeApi.InstalledTemplate> installed = kit.installSeedTemplates();
        nileV1 = installed.get(1).templateId();
        assertThat(kit.template(nileV1).name()).contains("Nile");
    }

    @Test
    void nileNewLayoutIsMappedActivatedAndTheWaitingFilePublishes() throws Exception {
        FileRow file = kit.process(NILE_V2);
        assertThat(file.state()).isEqualTo(ImportFileState.NEEDS_MAPPING);
        JsonNode detail = call(get("/api/import-files/{id}", file.id()), TestSandbox.ANALYST, 200,
                IntakePermissions.INTAKE_READ);
        assertThat(detail.at("/drafts").size()).as("the baseline stops at the two-row header").isZero();

        JsonNode grid = call(get("/api/import-files/{id}/grid", file.id()), TestSandbox.ANALYST, 200,
                IntakePermissions.INTAKE_READ);
        assertThat(grid.at("/sheet").asString()).isEqualTo("تفاصيل الشحنات");
        assertThat(grid.at("/mergedRegions").toString()).contains("A1:A2").contains("B1:E1");
        assertThat(grid.at("/sheets").size()).isGreaterThanOrEqualTo(2);
        call(get("/api/import-files/{id}/grid", file.id()).param("sheet", "nope"), TestSandbox.ANALYST, 404,
                IntakePermissions.INTAKE_READ);

        ObjectNode body = mapping("Nile Express XLSX (2026 layout)", nileV1, null);
        JsonNode mapped = call(post("/api/import-files/{id}/mapping", file.id())
                .contentType(MediaType.APPLICATION_JSON).content(body.toString()), TestSandbox.ANALYST, 201,
                IntakePermissions.TEMPLATES_AUTHOR);
        assertThat(mapped.at("/preview/outcome").asString()).isEqualTo("VERIFIED");
        assertThat(mapped.at("/preview/oracle/method").asString()).isEqualTo("SUMMARY_TOTALS");
        assertThat(mapped.at("/template/templateVersion").asInt()).isEqualTo(2);
        assertThat(mapped.at("/template/source").asString()).isEqualTo(TemplateSource.MAPPER.name());
        UUID draft = UUID.fromString(mapped.at("/template/id").asString());
        int version = mapped.at("/template/version").asInt();

        // update the DRAFT: 200, version + 1
        ObjectNode update = mapping("Nile Express XLSX (2026 layout)", null, draft);
        JsonNode updated = call(post("/api/import-files/{id}/mapping", file.id())
                .contentType(MediaType.APPLICATION_JSON).content(update.toString()), TestSandbox.ANALYST, 200,
                IntakePermissions.TEMPLATES_AUTHOR);
        assertThat(updated.at("/template/version").asInt()).isGreaterThan(version);
        version = updated.at("/template/version").asInt();

        call(post("/api/templates/{id}/activate", draft), TestSandbox.ANALYST, 428,
                IntakePermissions.TEMPLATES_ACTIVATE);
        call(post("/api/templates/{id}/activate", draft).header("If-Match", "\"99\""), TestSandbox.ANALYST, 412,
                IntakePermissions.TEMPLATES_ACTIVATE);
        MvcResult activated = mvc.perform(post("/api/templates/{id}/activate", draft)
                        .header("If-Match", "\"" + version + "\"")
                        .with(kit.sandbox.as(TestSandbox.ANALYST, IntakePermissions.TEMPLATES_ACTIVATE)).with(xsrf()))
                .andReturn();
        assertThat(activated.getResponse().getStatus()).as(DemoBrowser.body(activated)).isEqualTo(200);
        assertThat(activated.getResponse().getHeader("ETag")).isNotBlank();
        assertThat(kit.template(draft).state()).isEqualTo(TemplateState.ACTIVE);
        assertThat(kit.template(nileV1).state()).isEqualTo(TemplateState.RETIRED);

        kit.runJobs();
        FileRow resumed = kit.file(file.id());
        assertThat(resumed.state()).isEqualTo(ImportFileState.PUBLISHED);
        assertThat(resumed.templateId()).isEqualTo(draft);
        assertThat(kit.statement(resumed.statementId()).lineCount()).isPositive();

        // another family for the same layout cannot be activated while this one is ACTIVE
        JsonNode other = call(post("/api/import-files/{id}/mapping", file.id())
                .contentType(MediaType.APPLICATION_JSON).content(mapping("Nile copy", null, null).toString()),
                TestSandbox.ANALYST, 201, IntakePermissions.TEMPLATES_AUTHOR);
        UUID copy = UUID.fromString(other.at("/template/id").asString());
        JsonNode conflict = call(post("/api/templates/{id}/activate", copy)
                .header("If-Match", "\"" + other.at("/template/version").asInt() + "\""), TestSandbox.ANALYST, 409,
                IntakePermissions.TEMPLATES_ACTIVATE);
        assertThat(conflict.at("/code").asString()).isEqualTo("fingerprint_in_use");

        JsonNode list = call(get("/api/templates").param("state", "ACTIVE"), TestSandbox.ANALYST, 200,
                IntakePermissions.INTAKE_READ);
        assertThat(list.at("/total").asInt()).isEqualTo(13);
    }

    @Test
    void aMappingThatDoesNotFitTheFileIsInvalid() throws Exception {
        FileRow file = kit.process(NILE_V2);
        ObjectNode v1 = json.createObjectNode();
        TemplateManifest manifest = GoldenFiles.manifests().get("nile-xlsx-v1");
        v1.put("kind", "REMITTANCE").put("name", "wrong").set("dsl", TemplateDslCodec.write(manifest.dsl()));
        JsonNode invalid = call(post("/api/import-files/{id}/mapping", file.id())
                .contentType(MediaType.APPLICATION_JSON).content(v1.toString()), TestSandbox.ANALYST, 422,
                IntakePermissions.TEMPLATES_AUTHOR);
        assertThat(invalid.at("/code").asString()).isEqualTo("invalid_template");
        assertThat(invalid.at("/errors").size()).as(invalid.toString()).isPositive();
    }

    ObjectNode mapping(String name, UUID base, UUID draft) {
        TemplateManifest manifest = GoldenFiles.manifests().get("nile-xlsx-v2");
        ObjectNode body = json.createObjectNode();
        body.put("kind", "REMITTANCE").put("name", name)
                .put("counterpartyPartyId", kit.party("NILE").toString());
        if (base != null) {
            body.put("baseTemplateId", base.toString());
        }
        if (draft != null) {
            body.put("draftTemplateId", draft.toString());
        }
        body.set("dsl", TemplateDslCodec.write(manifest.dsl()));
        return body;
    }

    JsonNode call(MockHttpServletRequestBuilder request, int user, int status, String... permissions)
            throws Exception {
        MvcResult result = mvc.perform(request.with(kit.sandbox.as(user, permissions)).with(xsrf())).andReturn();
        String body = DemoBrowser.body(result);
        assertThat(result.getResponse().getStatus()).as(body).isEqualTo(status);
        return body.isBlank() ? json.createObjectNode() : json.readTree(body);
    }
}
