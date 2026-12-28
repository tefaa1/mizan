package app.mizan.ledger;

import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Lane A's REST surface (SPEC 5.2, 15 endpoints): each endpoint exists, is guarded by its SPEC 3.4 permission, validates
 * its parameters and answers (never 501 or 5xx); the OpenAPI document lists them. Behaviour is covered by the endpoint
 * ITs of each controller.
 */
@PlatformDataTest
class LedgerEndpointsIT {

    /** Method, path and required permission of every endpoint of the lane. */
    record Endpoint(String method, String path, String permission, int status) {

        MockHttpServletRequestBuilder request() {
            return method.equals("GET") ? get(path)
                    : post(path).contentType(MediaType.APPLICATION_JSON).content("{}").with(xsrf());
        }
    }

    static final UUID SOME_ID = UUID.fromString("00000000-0000-7000-8000-000000000001");

    static final List<Endpoint> ENDPOINTS = List.of(
            new Endpoint("GET", "/api/accounts", "ledger:read", 200),
            new Endpoint("GET", "/api/periods", "ledger:read", 200),
            new Endpoint("GET", "/api/journals", "ledger:read", 200),
            new Endpoint("GET", "/api/journals/" + SOME_ID, "ledger:read", 404),
            new Endpoint("GET", "/api/open-items", "ledger:read", 200),
            new Endpoint("GET", "/api/business-events", "ledger:read", 200),
            new Endpoint("GET", "/api/ledger/trial-balance", "ledger:read", 200),
            new Endpoint("GET", "/api/ledger/gl-detail", "ledger:read", 400),
            new Endpoint("GET", "/api/go-live", "ledger:read", 200),
            new Endpoint("POST", "/api/go-live/tie-outs", "golive:prepare", 409),
            new Endpoint("POST", "/api/go-live/submit", "golive:prepare", 409),
            new Endpoint("GET", "/api/invariants", "ledger:read", 200),
            new Endpoint("GET", "/api/posting-rulesets", "rules:read", 200),
            new Endpoint("GET", "/api/posting-rulesets/" + SOME_ID, "rules:read", 404),
            new Endpoint("GET", "/api/tax-codes", "ledger:read", 200));

    @Autowired
    MockMvc mvc;

    UUID tenant;
    UUID user;
    UUID entity;

    @BeforeEach
    void setUp() {
        tenant = createTenant("REAL");
        user = createUser(tenant, "accountant", "Amira Accountant");
        entity = createEntity(tenant, "EG01");
    }

    @Test
    void everyEndpointAnswersWithItsPermission() throws Exception {
        for (Endpoint endpoint : ENDPOINTS) {
            var result = mvc.perform(endpoint.request().with(session(tenant, user, List.of(entity),
                            endpoint.permission())))
                    .andExpect(status().is(endpoint.status()));
            if (endpoint.status() >= 400) {
                result.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
            }
        }
    }

    @Test
    void everyEndpointRequiresItsPermission() throws Exception {
        for (Endpoint endpoint : ENDPOINTS) {
            mvc.perform(endpoint.request().with(session(tenant, user, List.of(entity), "demo:reset")))
                    .andExpect(status().isForbidden())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
            mvc.perform(endpoint.request())
                    .andExpect(status().isUnauthorized());
        }
        // preparing the go-live is the accountant's: reading the ledger is not enough
        mvc.perform(post("/api/go-live/tie-outs").with(xsrf())
                        .with(session(tenant, user, List.of(entity), "ledger:read", "golive:approve")))
                .andExpect(status().isForbidden());
    }

    @Test
    void parametersAreValidated() throws Exception {
        mvc.perform(get("/api/journals").param("limit", "500")
                        .with(session(tenant, user, List.of(entity), "ledger:read")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"));
        mvc.perform(get("/api/open-items").param("keyPrefix", "ship ment")
                        .with(session(tenant, user, List.of(entity), "ledger:read")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/ledger/trial-balance").param("asOf", "02/12/2026")
                        .with(session(tenant, user, List.of(entity), "ledger:read")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/go-live/submit").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\": \"" + "x".repeat(501) + "\"}").with(xsrf())
                        .with(session(tenant, user, List.of(entity), "golive:prepare")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"));
        mvc.perform(get("/api/journals/not-a-uuid").with(session(tenant, user, List.of(entity), "ledger:read")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/posting-rulesets/" + Ids.newId()).param("state", "LIVE")
                        .with(session(tenant, user, List.of(entity), "rules:read")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ruleset_not_found"));
        mvc.perform(get("/api/posting-rulesets").param("state", "LIVE")
                        .with(session(tenant, user, List.of(entity), "rules:read")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void theOpenApiDocumentListsTheLaneEndpointsUnderTheModuleTags() throws Exception {
        mvc.perform(get("/api/openapi"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/accounts'].get.tags[0]").value("Ledger"))
                .andExpect(jsonPath("$.paths['/api/periods'].get").exists())
                .andExpect(jsonPath("$.paths['/api/journals'].get").exists())
                .andExpect(jsonPath("$.paths['/api/journals/{id}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/open-items'].get").exists())
                .andExpect(jsonPath("$.paths['/api/business-events'].get").exists())
                .andExpect(jsonPath("$.paths['/api/ledger/trial-balance'].get").exists())
                .andExpect(jsonPath("$.paths['/api/ledger/gl-detail'].get").exists())
                .andExpect(jsonPath("$.paths['/api/go-live'].get").exists())
                .andExpect(jsonPath("$.paths['/api/go-live/tie-outs'].post").exists())
                .andExpect(jsonPath("$.paths['/api/go-live/submit'].post.requestBody").exists())
                .andExpect(jsonPath("$.paths['/api/invariants'].get").exists())
                .andExpect(jsonPath("$.paths['/api/posting-rulesets'].get.tags[0]").value("Posting rules"))
                .andExpect(jsonPath("$.paths['/api/posting-rulesets/{id}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/tax-codes'].get.tags[0]").value("Tax"))
                .andExpect(jsonPath("$.components.schemas.JournalDto.properties.lines").exists())
                .andExpect(jsonPath("$.components.schemas.LedgerOpenItemDto.properties.balanceMinor").exists())
                .andExpect(jsonPath("$.components.schemas.TrialBalanceDto.properties.totalDebitMinor").exists());
    }
}
