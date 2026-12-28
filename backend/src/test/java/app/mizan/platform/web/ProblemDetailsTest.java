package app.mizan.platform.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.tenancy.TenantContext;
import jakarta.servlet.RequestDispatcher;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

/**
 * The problem+json contract of the API: every error is {@code application/problem+json} with {@code type}, {@code title},
 * {@code status}, {@code detail}, {@code instance} and a machine-readable {@code code}; validation errors add
 * {@code errors: [{field, message}]}.
 */
class ProblemDetailsTest {

    private MockMvc mvc;
    private LocalValidatorFactoryBean validator;

    enum Color { RED, GREEN }

    record OrderLine(@NotBlank String sku, @Min(1) int quantity) {
    }

    @RestController
    static class SampleController {

        @PostMapping("/sample/lines")
        Map<String, Object> create(@Valid @RequestBody OrderLine line) {
            return Map.of("sku", line.sku());
        }

        @GetMapping("/sample/count")
        Map<String, Object> count(@RequestParam("count") @Min(1) int count) {
            return Map.of("count", count);
        }

        @GetMapping("/sample/color")
        Map<String, Object> color(@RequestParam("color") Color color) {
            return Map.of("color", color);
        }

        @PostMapping("/sample/upload")
        Map<String, Object> upload(@RequestPart("file") MultipartFile file) {
            return Map.of("size", file.getSize());
        }

        @GetMapping("/sample/orders/{id}")
        Map<String, Object> order(@PathVariable("id") UUID id) {
            throw DomainException.notFound("Order", id);
        }

        @GetMapping("/sample/credit")
        Map<String, Object> credit() {
            throw new DomainException("credit_limit_exceeded", "The order exceeds the customer's credit limit.",
                    HttpStatus.CONFLICT, Map.of("limit", 1000, "exposure", 1250));
        }

        @GetMapping("/sample/sneaky")
        Map<String, Object> sneaky() {
            throw new DomainException("real_code", "Rejected.", HttpStatus.BAD_REQUEST,
                    Map.of("code", "fake_code", "status", 200, "extra", "kept"));
        }

        @GetMapping("/sample/optimistic")
        Map<String, Object> optimistic() {
            throw new OptimisticLockingFailureException("row version 3 expected 4");
        }

        @GetMapping("/sample/duplicate")
        Map<String, Object> duplicate() {
            throw new DuplicateKeyException("duplicate key value violates unique constraint \"customer_code_key\"");
        }

        @GetMapping("/sample/denied")
        Map<String, Object> denied() {
            throw new AccessDeniedException("Access Denied");
        }

        @GetMapping("/sample/tenant")
        Map<String, Object> tenant() {
            return Map.of("tenant", TenantContext.require());
        }

        @GetMapping("/sample/boom")
        Map<String, Object> boom() {
            throw new IllegalStateException("password=hunter2 in SELECT * FROM secrets");
        }
    }

    @BeforeEach
    void setUp() {
        validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        JsonMapper json = JsonMapper.builder().addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class).build();
        mvc = MockMvcBuilders.standaloneSetup(new SampleController())
                .setControllerAdvice(new ProblemDetailsAdvice())
                .setValidator(validator)
                .setMessageConverters(new JacksonJsonHttpMessageConverter(json))
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        validator.close();
    }

    @Test
    void invalidBodyListsEveryInvalidField() throws Exception {
        mvc.perform(post("/sample/lines").contentType(MediaType.APPLICATION_JSON).content("{\"sku\":\" \",\"quantity\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.title").value("Bad Request"))
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.instance").value("/sample/lines"))
                .andExpect(jsonPath("$.errors.length()").value(2))
                .andExpect(jsonPath("$.errors[*].field", Matchers.containsInAnyOrder("sku", "quantity")))
                .andExpect(jsonPath("$.errors[0].message").isNotEmpty());
    }

    @Test
    void invalidRequestParameterIsAValidationError() throws Exception {
        mvc.perform(get("/sample/count").param("count", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors[0].field").value("count"));
    }

    @Test
    void missingRequestParameterIsAValidationError() throws Exception {
        mvc.perform(get("/sample/count"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors[0].field").value("count"))
                .andExpect(jsonPath("$.errors[0].message").value("is required"));
    }

    @Test
    void missingMultipartPartIsAValidationError() throws Exception {
        mvc.perform(multipart("/sample/upload").param("kind", "REMITTANCE"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors[0].field").value("file"))
                .andExpect(jsonPath("$.errors[0].message").value("is required"));
    }

    @Test
    void typeMismatchesExplainTheExpectedValue() throws Exception {
        mvc.perform(get("/sample/count").param("count", "many"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("count"))
                .andExpect(jsonPath("$.errors[0].message").value("must be a number"));
        mvc.perform(get("/sample/color").param("color", "BLUE"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("color"))
                .andExpect(jsonPath("$.errors[0].message").value("must be one of RED, GREEN"));
        mvc.perform(get("/sample/orders/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("id"))
                .andExpect(jsonPath("$.errors[0].message").value("must be a UUID"));
    }

    @Test
    void malformedJsonIsReportedWithoutParserDetails() throws Exception {
        mvc.perform(post("/sample/lines").contentType(MediaType.APPLICATION_JSON).content("{\"sku\": \"A-1\", "))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("malformed_request"))
                .andExpect(jsonPath("$.detail").value("The request body is missing or is not valid JSON."));
    }

    @Test
    void domainExceptionsCarryTheirStatusCodeAndProperties() throws Exception {
        mvc.perform(get("/sample/credit"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value("Conflict"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.code").value("credit_limit_exceeded"))
                .andExpect(jsonPath("$.detail").value("The order exceeds the customer's credit limit."))
                .andExpect(jsonPath("$.instance").value("/sample/credit"))
                .andExpect(jsonPath("$.limit").value(1000))
                .andExpect(jsonPath("$.exposure").value(1250));
    }

    @Test
    void domainExceptionPropertiesCannotOverrideStandardMembers() throws Exception {
        mvc.perform(get("/sample/sneaky"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("real_code"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.extra").value("kept"));
    }

    @Test
    void notFoundDomainException() throws Exception {
        UUID id = UUID.fromString("0190c1f0-0000-7000-8000-000000000001");
        mvc.perform(get("/sample/orders/" + id))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("not_found"))
                .andExpect(jsonPath("$.detail").value("Order " + id + " was not found"));
    }

    @Test
    void concurrencyAndUniquenessConflictsAre409WithoutDatabaseDetails() throws Exception {
        mvc.perform(get("/sample/optimistic"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("concurrent_modification"))
                .andExpect(content().string(Matchers.not(Matchers.containsString("row version"))));
        mvc.perform(get("/sample/duplicate"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("duplicate"))
                .andExpect(content().string(Matchers.not(Matchers.containsString("customer_code_key"))));
    }

    @Test
    void accessDeniedIs403WhenSignedInAnd401Otherwise() throws Exception {
        mvc.perform(get("/sample/denied"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("unauthorized"));

        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("user", "n/a", "audit:read"));
        mvc.perform(get("/sample/denied"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("forbidden"));
    }

    @Test
    void missingTenantIs401() throws Exception {
        mvc.perform(get("/sample/tenant"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("tenant_required"));
    }

    @Test
    void unexpectedErrorsAre500WithAnErrorIdAndNoInternals() throws Exception {
        String body = mvc.perform(get("/sample/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("internal_error"))
                .andExpect(jsonPath("$.errorId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("hunter2", "SELECT", "IllegalStateException");
    }

    @Test
    void unknownRoutesAndMethodsAreProblemsToo() throws Exception {
        mvc.perform(get("/sample/nothing-here"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("not_found"));
        mvc.perform(delete("/sample/credit"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("method_not_allowed"));
    }

    @Test
    void errorControllerRendersContainerErrorsAsProblems() {
        ProblemErrorController controller = new ProblemErrorController();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 413);
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/api/uploads");

        ResponseEntity<ProblemDetail> response = controller.error(request);

        assertThat(response.getStatusCode().value()).isEqualTo(413);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getProperties()).containsEntry("code", "payload_too_large");
        assertThat(response.getBody().getInstance()).hasToString("/api/uploads");
    }

    @Test
    void errorControllerFallsBackTo500() {
        ProblemErrorController controller = new ProblemErrorController();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, new IllegalStateException("filter failed"));

        ResponseEntity<ProblemDetail> response = controller.error(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody().getProperties()).containsEntry("code", "internal_error");
        assertThat(response.getBody().getDetail()).doesNotContain("filter failed");
    }

    @Test
    void pageResponseValidatesAndMaps() {
        PageResponse<Integer> page = PageResponse.of(java.util.List.of(1, 2), 1, 2, 5);

        assertThat(page.map(String::valueOf).items()).containsExactly("1", "2");
        assertThat(PageResponse.offset(3, 50)).isEqualTo(150);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> PageResponse.of(java.util.List.of(), -1, 10, 0))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> PageResponse.of(java.util.List.of(), 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
