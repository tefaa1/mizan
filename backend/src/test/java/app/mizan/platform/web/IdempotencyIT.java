package app.mizan.platform.web;

import static app.mizan.platform.TestSandbox.ACCOUNTANT;
import static app.mizan.platform.TestSandbox.ANALYST;
import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.PlatformTestBeans.IdempotencyEndpoints;
import app.mizan.platform.TestSandbox;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * {@code @Idempotent} (SPEC 2.4): the key is required, the same key and request replays the stored response without
 * running the handler again, the same key with another request is 422, concurrent duplicates wait for the first,
 * failures are not stored, and keys are per tenant and user.
 */
@PlatformServicesTest
class IdempotencyIT {

    @Autowired
    MockMvc mvc;

    TestSandbox sandbox;

    @BeforeEach
    void sandbox() {
        sandbox = TestSandbox.create(mvc);
    }

    @Test
    void theKeyIsRequired() throws Exception {
        MvcResult result = mvc.perform(postJson("/api/test/idempotency/echo", "{\"a\":1}", null, ACCOUNTANT)).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat((String) json(result, "$.code")).isEqualTo("idempotency_key_required");
    }

    @Test
    void theSameKeyAndRequestReplaysTheStoredResponse() throws Exception {
        String key = UUID.randomUUID().toString();
        int before = IdempotencyEndpoints.ECHOES.get();

        MvcResult first = mvc.perform(postJson("/api/test/idempotency/echo", "{\"a\":1}", key, ACCOUNTANT)).andReturn();
        MvcResult replay = mvc.perform(postJson("/api/test/idempotency/echo", "{\"a\":1}", key, ACCOUNTANT)).andReturn();

        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(replay.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());
        assertThat(replay.getResponse().getHeader("Location")).isEqualTo(first.getResponse().getHeader("Location"));
        assertThat(replay.getResponse().getContentType()).startsWith("application/json");
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(first.getResponse().getHeader("Idempotent-Replayed")).isNull();
        assertThat(IdempotencyEndpoints.ECHOES.get()).isEqualTo(before + 1);
        assertThat(owner().sql("""
                        select response_status from idempotency_key where tenant_id = :t and key = :k
                        """).param("t", sandbox.tenantId()).param("k", key).query(Integer.class).single())
                .isEqualTo(201);
    }

    @Test
    void theSameKeyWithAnotherRequestIs422() throws Exception {
        String key = UUID.randomUUID().toString();
        mvc.perform(postJson("/api/test/idempotency/echo", "{\"a\":1}", key, ACCOUNTANT)).andReturn();

        MvcResult reused = mvc.perform(postJson("/api/test/idempotency/echo", "{\"a\":2}", key, ACCOUNTANT)).andReturn();

        assertThat(reused.getResponse().getStatus()).isEqualTo(422);
        assertThat((String) json(reused, "$.code")).isEqualTo("idempotency_key_reused");
    }

    @Test
    void keysArePerUser() throws Exception {
        String key = UUID.randomUUID().toString();
        int before = IdempotencyEndpoints.ECHOES.get();

        MvcResult accountant = mvc.perform(postJson("/api/test/idempotency/echo", "{\"a\":1}", key, ACCOUNTANT))
                .andReturn();
        MvcResult analyst = mvc.perform(postJson("/api/test/idempotency/echo", "{\"a\":2}", key, ANALYST)).andReturn();

        assertThat(accountant.getResponse().getStatus()).isEqualTo(201);
        assertThat(analyst.getResponse().getStatus()).isEqualTo(201);
        assertThat(IdempotencyEndpoints.ECHOES.get()).isEqualTo(before + 2);
    }

    @Test
    void aMissingMultipartPartIsAValidationProblemNamingThePart() throws Exception {
        MvcResult result = mvc.perform(multipart("/api/test/idempotency/upload")
                        .param("note", "no file")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .with(sandbox.as(ACCOUNTANT)).with(xsrf()))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat((String) json(result, "$.code")).isEqualTo("validation_failed");
        assertThat((String) json(result, "$.errors[0].field")).isEqualTo("file");
    }

    @Test
    void multipartRequestsAreFingerprintedByTheirParts() throws Exception {
        String key = UUID.randomUUID().toString();
        int before = IdempotencyEndpoints.UPLOADS.get();

        MvcResult first = mvc.perform(upload(key, "statement.csv", "a,b\n1,2\n", "first")).andReturn();
        MvcResult replay = mvc.perform(upload(key, "statement.csv", "a,b\n1,2\n", "first")).andReturn();
        MvcResult otherBytes = mvc.perform(upload(key, "statement.csv", "a,b\n1,3\n", "first")).andReturn();
        MvcResult otherName = mvc.perform(upload(key, "other.csv", "a,b\n1,2\n", "first")).andReturn();
        MvcResult otherField = mvc.perform(upload(key, "statement.csv", "a,b\n1,2\n", "second")).andReturn();

        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        assertThat(replay.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());
        assertThat(IdempotencyEndpoints.UPLOADS.get()).isEqualTo(before + 1);
        assertThat(List.of(otherBytes, otherName, otherField))
                .allSatisfy(result -> assertThat(result.getResponse().getStatus()).isEqualTo(422));
    }

    @Test
    void aConcurrentDuplicateWaitsForTheFirstAndReplaysIt() throws Exception {
        String key = UUID.randomUUID().toString();
        int before = IdempotencyEndpoints.SLOW.get();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<MvcResult> call = () -> mvc.perform(
                    postJson("/api/test/idempotency/slow", "{\"sleepMillis\":1500}", key, ACCOUNTANT)).andReturn();
            Future<MvcResult> first = pool.submit(call);
            Thread.sleep(300);
            Future<MvcResult> second = pool.submit(call);

            MvcResult a = first.get();
            MvcResult b = second.get();

            assertThat(a.getResponse().getStatus()).isEqualTo(200);
            assertThat(b.getResponse().getStatus()).isEqualTo(200);
            assertThat(b.getResponse().getContentAsString()).isEqualTo(a.getResponse().getContentAsString());
            assertThat(IdempotencyEndpoints.SLOW.get()).isEqualTo(before + 1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aDuplicateThatWaitsTooLongIs409() throws Exception {
        String key = UUID.randomUUID().toString();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> first = pool.submit(() -> mvc.perform(
                    postJson("/api/test/idempotency/slow", "{\"sleepMillis\":7000}", key, ACCOUNTANT)).andReturn());
            Thread.sleep(300);

            MvcResult second = mvc.perform(
                    postJson("/api/test/idempotency/slow", "{\"sleepMillis\":7000}", key, ACCOUNTANT)).andReturn();

            assertThat(second.getResponse().getStatus()).isEqualTo(409);
            assertThat((String) json(second, "$.code")).isEqualTo("idempotency_request_in_progress");
            assertThat(second.getResponse().getHeader("Retry-After")).isEqualTo("1");
            assertThat(first.get().getResponse().getStatus()).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void failuresAreNotStoredSoTheKeyCanBeRetried() throws Exception {
        String key = UUID.randomUUID().toString();
        int before = IdempotencyEndpoints.FAILURES.get();

        MvcResult failed = mvc.perform(postJson("/api/test/idempotency/boom", "{\"fail\":true}", key, ACCOUNTANT))
                .andReturn();
        MvcResult retried = mvc.perform(postJson("/api/test/idempotency/boom", "{\"fail\":true}", key, ACCOUNTANT))
                .andReturn();

        assertThat(failed.getResponse().getStatus()).isEqualTo(500);
        assertThat(retried.getResponse().getStatus()).isEqualTo(500);
        assertThat(IdempotencyEndpoints.FAILURES.get()).isEqualTo(before + 2);
        assertThat(owner().sql("select count(*) from idempotency_key where tenant_id = :t and key = :k")
                .param("t", sandbox.tenantId()).param("k", key).query(Long.class).single()).isZero();
    }

    @Test
    void clientErrorsAreStoredAndReplayed() throws Exception {
        String key = UUID.randomUUID().toString();

        MvcResult first = mvc.perform(postJson("/api/test/idempotency/rejected", "{\"x\":\"1\"}", key, ACCOUNTANT))
                .andReturn();
        MvcResult replay = mvc.perform(postJson("/api/test/idempotency/rejected", "{\"x\":\"1\"}", key, ACCOUNTANT))
                .andReturn();

        assertThat(first.getResponse().getStatus()).isEqualTo(409);
        assertThat(replay.getResponse().getStatus()).isEqualTo(409);
        assertThat(replay.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat((String) json(replay, "$.code")).isEqualTo("test_conflict");
    }

    private MockHttpServletRequestBuilder postJson(String path, String body, String key, int user) {
        MockHttpServletRequestBuilder request = post(path).contentType(MediaType.APPLICATION_JSON).content(body)
                .with(sandbox.as(user)).with(xsrf());
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return request;
    }

    private RequestBuilder upload(String key, String fileName, String content, String note) {
        return multipart("/api/test/idempotency/upload")
                .file(new MockMultipartFile("file", fileName, "text/csv", content.getBytes(StandardCharsets.UTF_8)))
                .param("note", note)
                .header("Idempotency-Key", key)
                .with(sandbox.as(ACCOUNTANT)).with(xsrf());
    }
}
