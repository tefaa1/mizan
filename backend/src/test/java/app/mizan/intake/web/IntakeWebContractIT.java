package app.mizan.intake.web;

import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.intake.internal.template.TemplateDslCodec;
import app.mizan.intake.internal.template.TemplateManifest;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Intake's REST contract (docs/spec/intake.md section 9.2): the 11 endpoints of SPEC 5.4 exist with their methods and
 * paths, check their permission (403 without it), are implemented (no 501), and
 * are described in the OpenAPI document with the Idempotency-Key and If-Match headers.
 */
@PlatformDataTest
class IntakeWebContractIT {

    static final String[] ALL_PERMISSIONS = {IntakePermissions.INTAKE_READ, IntakePermissions.INTAKE_UPLOAD,
            IntakePermissions.TEMPLATES_AUTHOR, IntakePermissions.TEMPLATES_ACTIVATE};

    @Autowired
    MockMvc mvc;

    UUID tenant;
    UUID entity;
    UUID user;

    @BeforeEach
    void createTenantAndUser() {
        tenant = createTenant("REAL");
        entity = createEntity(tenant, "EG01");
        user = createUser(tenant, "analyst", "Ali Analyst");
    }

    /** An endpoint: a request builder (without session) and the permission it needs. */
    record Endpoint(String name, String permission, Supplier<AbstractMockHttpServletRequestBuilder<?>> request) {

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Endpoint> endpoints() {
        UUID id = UUID.randomUUID();
        return Stream.of(
                new Endpoint("POST /api/import-files", IntakePermissions.INTAKE_UPLOAD, () -> multipart(
                        "/api/import-files")
                        .file(new MockMultipartFile("file", "swift-statement-2026-10.csv", "text/csv",
                                "Statement No,AWB\n".getBytes(StandardCharsets.UTF_8)))
                        .param("kind", "REMITTANCE")
                        .header("Idempotency-Key", UUID.randomUUID().toString())),
                new Endpoint("GET /api/import-files", IntakePermissions.INTAKE_READ,
                        () -> get("/api/import-files").param("state", "NEEDS_MAPPING", "UNVERIFIED")),
                new Endpoint("GET /api/import-files/{id}", IntakePermissions.INTAKE_READ,
                        () -> get("/api/import-files/{id}", id)),
                new Endpoint("GET /api/import-files/{id}/grid", IntakePermissions.INTAKE_READ,
                        () -> get("/api/import-files/{id}/grid", id).param("sheet", "Statement")),
                new Endpoint("POST /api/import-files/{id}/mapping", IntakePermissions.TEMPLATES_AUTHOR,
                        () -> post("/api/import-files/{id}/mapping", id).contentType(MediaType.APPLICATION_JSON)
                                .content(mappingBody())),
                new Endpoint("POST /api/import-files/{id}/spot-check", IntakePermissions.INTAKE_UPLOAD,
                        () -> post("/api/import-files/{id}/spot-check", id)),
                new Endpoint("POST /api/templates/{id}/activate", IntakePermissions.TEMPLATES_ACTIVATE,
                        () -> post("/api/templates/{id}/activate", id).header(HttpHeaders.IF_MATCH, "\"3\"")),
                new Endpoint("GET /api/templates", IntakePermissions.INTAKE_READ,
                        () -> get("/api/templates").param("state", "ACTIVE")),
                new Endpoint("GET /api/statements", IntakePermissions.INTAKE_READ,
                        () -> get("/api/statements").param("from", "2026-10-01").param("to", "2026-10-31")),
                new Endpoint("GET /api/statements/{id}", IntakePermissions.INTAKE_READ,
                        () -> get("/api/statements/{id}", id).param("limit", "100")),
                new Endpoint("GET /api/statements/{id}/diff", IntakePermissions.INTAKE_READ,
                        () -> get("/api/statements/{id}/diff", id)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("endpoints")
    void everyEndpointChecksItsPermission(Endpoint endpoint) throws Exception {
        String[] others = Arrays.stream(ALL_PERMISSIONS).filter(p -> !p.equals(endpoint.permission()))
                .toArray(String[]::new);
        mvc.perform(endpoint.request().get().with(session(tenant, user, List.of(entity), others)).with(xsrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("forbidden"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("endpoints")
    void everyEndpointIsImplementedAndAnswersWithItsPermission(Endpoint endpoint) throws Exception {
        int status = mvc.perform(endpoint.request().get()
                        .with(session(tenant, user, List.of(entity), endpoint.permission())).with(xsrf()))
                .andReturn().getResponse().getStatus();
        org.assertj.core.api.Assertions.assertThat(status).as(endpoint.name())
                .isNotIn(403, 501).isLessThan(500);
    }

    @Test
    void aMappingWithAMalformedTemplateIsABadRequest() throws Exception {
        mvc.perform(post("/api/import-files/{id}/mapping", Ids.newId()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"kind": "REMITTANCE", "name": "Broken", "dsl": {"dslVersion": 1, "format": "CSV",
                                 "header": {"firstRow": 2, "rowCount": 1}, "data": {"firstRow": 2, "end": "LAST_ROW"},
                                 "columns": [{"field": "AWB", "header": ["AWB"]}]}}
                                """)
                        .with(session(tenant, user, List.of(entity), IntakePermissions.TEMPLATES_AUTHOR))
                        .with(xsrf()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void theEndpointsAreDescribedInTheOpenApiDocument() throws Exception {
        mvc.perform(get("/api/openapi"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/import-files'].post.requestBody.content['multipart/form-data']")
                        .exists())
                .andExpect(jsonPath("$.paths['/api/import-files'].post.parameters[?(@.name == 'Idempotency-Key' "
                        + "&& @.in == 'header' && @.required == true)]").isNotEmpty())
                .andExpect(jsonPath("$.paths['/api/import-files'].get").exists())
                .andExpect(jsonPath("$.paths['/api/import-files/{id}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/import-files/{id}/grid'].get").exists())
                .andExpect(jsonPath("$.paths['/api/import-files/{id}/mapping'].post.requestBody").exists())
                .andExpect(jsonPath("$.paths['/api/import-files/{id}/spot-check'].post").exists())
                .andExpect(jsonPath("$.paths['/api/templates/{id}/activate'].post.parameters[?(@.name == 'If-Match' "
                        + "&& @.in == 'header' && @.required == true)]").isNotEmpty())
                .andExpect(jsonPath("$.paths['/api/templates'].get").exists())
                .andExpect(jsonPath("$.paths['/api/statements'].get").exists())
                .andExpect(jsonPath("$.paths['/api/statements/{id}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/statements/{id}/diff'].get").exists())
                .andExpect(jsonPath("$.paths['/api/statements/{id}'].get.tags[0]").value("Statement intake"))
                .andExpect(jsonPath("$.components.schemas.TemplateDsl").exists())
                .andExpect(jsonPath("$.components.schemas.StatementLineView").exists());
    }

    /** A mapping request whose DSL is the shipped Swift template. */
    private static String mappingBody() {
        try (InputStream in = IntakeWebContractIT.class.getClassLoader()
                .getResourceAsStream("intake/templates/swift-csv.json")) {
            TemplateManifest manifest = TemplateDslCodec.readManifest(new String(in.readAllBytes(),
                    StandardCharsets.UTF_8));
            JsonMapper mapper = JsonMapper.builder().build();
            ObjectNode body = mapper.createObjectNode();
            body.put("kind", manifest.kind().name());
            body.put("name", manifest.name());
            body.set("dsl", TemplateDslCodec.write(manifest.dsl()));
            return mapper.writeValueAsString(body);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
