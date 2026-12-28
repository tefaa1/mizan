package app.mizan.settlement;

import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The REST surface of SPEC 5.5: five endpoints under the Settlement tag, each guarded by its SPEC 3.4 permission and
 * validating its input. Behaviour is covered by the internal ITs.
 */
@PlatformDataTest
class SettlementApiContractIT {

    static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    MockMvc mvc;

    UUID tenant;
    UUID user;
    UUID entity;
    final UUID provider = UUID.fromString("00000000-0000-0000-0005-000000000001");
    final UUID statement = Ids.newId();

    @BeforeEach
    void signIn() {
        tenant = createTenant("REAL");
        entity = createEntity(tenant, "EG01");
        user = createUser(tenant, "finance_manager", "Fatma Finance");
    }

    @Test
    void theOpenApiDocumentDescribesTheFiveEndpointsUnderTheSettlementTag() throws Exception {
        mvc.perform(get("/api/openapi"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/providers'].get.tags", hasItem("Settlement")))
                .andExpect(jsonPath("$.paths['/api/providers/{id}/contract'].get.tags", hasItem("Settlement")))
                .andExpect(jsonPath("$.paths['/api/providers/{id}/contract'].put.tags", hasItem("Settlement")))
                .andExpect(jsonPath("$.paths['/api/providers/{id}/contract'].put.parameters[?(@.name == 'If-Match')].required",
                        hasItem(true)))
                .andExpect(jsonPath("$.paths['/api/statements/{id}/settlement'].get.tags", hasItem("Settlement")))
                .andExpect(jsonPath("$.paths['/api/statements/{id}/footing-decision'].post.tags", hasItem("Settlement")))
                .andExpect(jsonPath("$.components.schemas.ContractTerms.properties.rateCard").exists())
                .andExpect(jsonPath("$.components.schemas.StatementSettlementResponse.properties.lines").exists());
    }

    @Test
    void readsNeedSettlementRead() throws Exception {
        for (String path : List.of("/api/providers", "/api/providers/" + provider + "/contract",
                "/api/statements/" + statement + "/settlement")) {
            mvc.perform(get(path).with(session(tenant, user, List.of(entity), "ledger:read")))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("forbidden"));
            mvc.perform(get(path).with(session(tenant, user, List.of(entity), "settlement:read")))
                    .andExpect(path.equals("/api/providers") ? status().isOk() : status().isNotFound());
        }
        mvc.perform(get("/api/providers").param("size", "500").with(session(tenant, user, List.of(entity), "settlement:read")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("size"));
        mvc.perform(get("/api/statements/" + statement + "/settlement").param("size", "0")
                        .with(session(tenant, user, List.of(entity), "settlement:read")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void contractVersionsNeedContractsManageAnIfMatchAndValidTerms() throws Exception {
        String path = "/api/providers/" + provider + "/contract";
        String body = contractRequest().toString();

        mvc.perform(put(path).with(session(tenant, user, List.of(entity), "settlement:read")).with(xsrf())
                        .header(HttpHeaders.IF_MATCH, "\"1\"").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(put(path).with(session(tenant, user, List.of(entity), "contracts:manage")).with(xsrf())
                        .header(HttpHeaders.IF_MATCH, "\"1\"").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("contract_invalid"));
        // If-Match is required (428)
        mvc.perform(put(path).with(session(tenant, user, List.of(entity), "contracts:manage")).with(xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.code").value("if_match_required"));

        ObjectNode broken = contractRequest();
        ((ObjectNode) broken.get("terms")).remove("lag");
        ((ObjectNode) broken.get("terms").get("codFee")).put("rateBp", 20_000);
        broken.put("reason", "");
        mvc.perform(put(path).with(session(tenant, user, List.of(entity), "contracts:manage")).with(xsrf())
                        .header(HttpHeaders.IF_MATCH, "\"1\"").contentType(MediaType.APPLICATION_JSON)
                        .content(broken.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors[*].field", hasItem("terms.lag")))
                .andExpect(jsonPath("$.errors[*].field", hasItem("terms.codFee.rateBp")))
                .andExpect(jsonPath("$.errors[*].field", hasItem("reason")));
    }

    @Test
    void footingDecisionsNeedTheApprovalPermission() throws Exception {
        String path = "/api/statements/" + statement + "/footing-decision";
        String body = "{\"decision\": \"ACCEPT_LINES\", \"reason\": \"The bank credit confirms the lines\"}";

        mvc.perform(post(path).with(session(tenant, user, List.of(entity), "settlement:read", "contracts:manage")).with(xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post(path).with(session(tenant, user, List.of(entity), "statements:decide-footing")).with(xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("not_found"));
        mvc.perform(post(path).with(session(tenant, user, List.of(entity), "statements:decide-footing")).with(xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\": \"AWAIT_REISSUE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].field", hasItem("reason")));
        mvc.perform(post(path).with(session(tenant, user, List.of(entity), "statements:decide-footing")).with(xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\": \"MAYBE\", \"reason\": \"x\"}"))
                .andExpect(status().isBadRequest());
    }

    /** A valid body: the next Swift version with the seed terms. */
    private static ObjectNode contractRequest() {
        ObjectNode request = JSON.createObjectNode();
        request.put("kind", "COURIER");
        request.put("effectiveFrom", "2026-12-10");
        request.put("reason", "New delivery rates from 10 December");
        request.set("terms", JSON.readTree(ContractTermsTest.seedContract("SWIFT")));
        return request;
    }
}
