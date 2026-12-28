package app.mizan.platform.webhooks;

import static app.mizan.platform.TestSandbox.ADMIN;
import static app.mizan.platform.TestSandbox.ANALYST;
import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.PlatformTestBeans.FxRatesProcessor;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.web.DomainException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Webhook intake (PRODUCT 6 "Webhook handling", SPEC 2): signature and timestamp checked before parsing, the raw
 * payload stored and answered quickly, deduplication on the provider event id (also under parallel deliveries),
 * asynchronous processing by the connector kind's processor, failures kept for replay, secrets encrypted at rest.
 */
@PlatformServicesTest
class WebhookIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    ConnectorService connectors;

    @Autowired
    WebhookIntake intake;

    @Autowired
    ProcessWebhookJob processJob;

    @Autowired
    ApplicationContext context;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JsonMapper json;

    TestSandbox sandbox;
    TransactionTemplate transactions;
    ConnectorView connector;

    @BeforeEach
    void sandboxWithAnFxConnector() {
        transactions = new TransactionTemplate(transactionManager);
        sandbox = TestSandbox.create(mvc);
        connector = asSystem(transactions, sandbox.tenantId(), status -> connectors.create(ConnectorKind.FX_MOCK,
                "FX-FEED-T", "FX rates feed (mock)", json.readTree("{\"base\": \"EGP\"}")));
    }

    @Test
    void aSignedDeliveryIsStoredAndProcessedAsynchronously() throws Exception {
        String eventId = "evt-" + UUID.randomUUID();
        byte[] body = "{\"rates\": {\"USD\": \"48.25\"}}".getBytes(StandardCharsets.UTF_8);

        MvcResult result = mvc.perform(delivery(connector.id(), sign(eventId, "Rates/Updated", body), body))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(202);
        assertThat((String) json(result, "$.status")).isEqualTo("RECEIVED");
        UUID inboxId = UUID.fromString(json(result, "$.inboxId"));
        assertThat(inboxRow(inboxId)).containsEntry("status", "RECEIVED").containsEntry("topic", "rates/updated")
                .containsEntry("signature_ok", true);

        TestJobRunners.runDue(context, processJob);

        assertThat(inboxRow(inboxId)).containsEntry("status", "PROCESSED").containsEntry("attempts", 1);
        assertThat(FxRatesProcessor.processedEventIds()).contains(eventId);
    }

    @Test
    void aRepeatedEventIdIsRecordedAsADuplicateAndNotProcessedTwice() throws Exception {
        String eventId = "evt-" + UUID.randomUUID();
        byte[] body = "{\"rates\": {}}".getBytes(StandardCharsets.UTF_8);
        MvcResult first = mvc.perform(delivery(connector.id(), sign(eventId, "rates/updated", body), body))
                .andReturn();

        MvcResult again = mvc.perform(delivery(connector.id(), sign(eventId, "rates/updated", body), body))
                .andReturn();

        assertThat(again.getResponse().getStatus()).isEqualTo(200);
        assertThat((String) json(again, "$.status")).isEqualTo("DUPLICATE");
        assertThat((String) json(again, "$.originalInboxId")).isEqualTo(json(first, "$.inboxId"));
        assertThat(inboxRow(UUID.fromString(json(again, "$.inboxId")))).containsEntry("status", "DUPLICATE");
        assertThat(owner().sql("""
                        select count(*) from work_item where type = 'platform.process-webhook' and tenant_id = :t
                        """).param("t", sandbox.tenantId()).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void parallelDuplicatesYieldOneBusinessEvent() throws Exception {
        String eventId = "evt-" + UUID.randomUUID();
        byte[] body = "{\"rates\": {\"SAR\": \"12.86\"}}".getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = sign(eventId, "rates/updated", body);
        int parallel = 8;
        ExecutorService pool = Executors.newFixedThreadPool(parallel);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MvcResult>> results = new ArrayList<>();
            for (int i = 0; i < parallel; i++) {
                Callable<MvcResult> call = () -> {
                    start.await();
                    return mvc.perform(delivery(connector.id(), headers, body)).andReturn();
                };
                results.add(pool.submit(call));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<MvcResult> result : results) {
                statuses.add(result.get().getResponse().getStatus());
            }

            assertThat(statuses).containsOnly(200, 202).filteredOn(status -> status == 202).hasSize(1);
            assertThat(owner().sql("""
                            select status, count(*) as n from webhook_inbox
                            where tenant_id = :t and connector_id = :c group by status
                            """).param("t", sandbox.tenantId()).param("c", connector.id())
                    .query((rs, n) -> Map.entry(rs.getString("status"), rs.getLong("n"))).list())
                    .containsExactlyInAnyOrder(Map.entry("RECEIVED", 1L), Map.entry("DUPLICATE", (long) parallel - 1));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void forgedOrTamperedDeliveriesAreRefusedBeforeParsingAndNotStored() throws Exception {
        String eventId = "evt-" + UUID.randomUUID();
        byte[] body = "{\"rates\": {}}".getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = sign(eventId, "rates/updated", body);

        Map<String, String> forged = new HashMap<>(headers);
        forged.put(WebhookHeaders.HMAC, "AAAA" + headers.get(WebhookHeaders.HMAC).substring(4));
        MvcResult badSignature = mvc.perform(delivery(connector.id(), forged, body)).andReturn();
        MvcResult tamperedBody = mvc.perform(delivery(connector.id(), headers,
                "{\"rates\": {\"USD\": \"1\"}}".getBytes(StandardCharsets.UTF_8))).andReturn();
        Map<String, String> otherEvent = new HashMap<>(headers);
        otherEvent.put(WebhookHeaders.EVENT_ID, eventId + "-replayed");
        MvcResult newEventId = mvc.perform(delivery(connector.id(), otherEvent, body)).andReturn();
        Map<String, String> notParsed = sign(eventId, "rates/updated", "not json".getBytes(StandardCharsets.UTF_8));
        notParsed.put(WebhookHeaders.HMAC, headers.get(WebhookHeaders.HMAC));
        MvcResult garbage = mvc.perform(delivery(connector.id(), notParsed,
                "not json".getBytes(StandardCharsets.UTF_8))).andReturn();

        for (MvcResult result : List.of(badSignature, tamperedBody, newEventId, garbage)) {
            assertThat(result.getResponse().getStatus()).isEqualTo(401);
            assertThat((String) json(result, "$.code")).isEqualTo("invalid_signature");
        }
        assertThat(inboxCount()).isZero();
    }

    @Test
    void staleTimestampsAreRefused() throws Exception {
        byte[] body = "{\"rates\": {}}".getBytes(StandardCharsets.UTF_8);
        String eventId = "evt-" + UUID.randomUUID();
        String old = Long.toString(Instant.now().minusSeconds(6 * 60).getEpochSecond());
        String secret = asSystem(transactions, sandbox.tenantId(),
                status -> connectors.secret(connector.id()).orElseThrow());
        Map<String, String> headers = Map.of(
                WebhookHeaders.HMAC, WebhookSignatures.sign(secret, old, eventId, "rates/updated", body),
                WebhookHeaders.TIMESTAMP, old,
                WebhookHeaders.EVENT_ID, eventId,
                WebhookHeaders.TOPIC, "rates/updated");

        MvcResult result = mvc.perform(delivery(connector.id(), headers, body)).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat((String) json(result, "$.code")).isEqualTo("stale_timestamp");
        assertThat(inboxCount()).isZero();
    }

    @Test
    void malformedDeliveriesAreRefused() throws Exception {
        byte[] array = "[1, 2]".getBytes(StandardCharsets.UTF_8);
        MvcResult notAnObject = mvc.perform(delivery(connector.id(),
                sign("evt-" + UUID.randomUUID(), "rates/updated", array), array)).andReturn();
        assertThat(notAnObject.getResponse().getStatus()).isEqualTo(400);
        assertThat((String) json(notAnObject, "$.code")).isEqualTo("invalid_payload");

        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        Map<String, String> noTopic = new HashMap<>(sign("evt-" + UUID.randomUUID(), "rates/updated", body));
        noTopic.remove(WebhookHeaders.TOPIC);
        MvcResult missing = mvc.perform(delivery(connector.id(), noTopic, body)).andReturn();
        assertThat(missing.getResponse().getStatus()).isEqualTo(400);
        assertThat((String) json(missing, "$.code")).isEqualTo("invalid_webhook");
        assertThat((List<String>) json(missing, "$.missingHeaders")).containsExactly(WebhookHeaders.TOPIC);

        MvcResult unknown = mvc.perform(delivery(UUID.randomUUID(), noTopic, body)).andReturn();
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);

        byte[] tooLarge = new byte[1024 * 1024 + 1];
        MvcResult large = mvc.perform(delivery(connector.id(), noTopic, tooLarge)).andReturn();
        assertThat(large.getResponse().getStatus()).isEqualTo(413);
        assertThat(large.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat((String) json(large, "$.code")).isEqualTo("payload_too_large");
    }

    @Test
    void aPausedConnectorAcceptsNothing() throws Exception {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = sign("evt-" + UUID.randomUUID(), "rates/updated", body);
        owner().sql("update connector set state = 'PAUSED' where id = :id").param("id", connector.id()).update();

        MvcResult result = mvc.perform(delivery(connector.id(), headers, body)).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(409);
        assertThat((String) json(result, "$.code")).isEqualTo("connector_inactive");
    }

    @Test
    void failedProcessingIsKeptAndCanBeReplayedByAnAdmin() throws Exception {
        String eventId = "evt-" + UUID.randomUUID();
        byte[] body = "{\"fail\": true}".getBytes(StandardCharsets.UTF_8);
        MvcResult received = mvc.perform(delivery(connector.id(), sign(eventId, "rates/updated", body), body))
                .andReturn();
        UUID inboxId = UUID.fromString(json(received, "$.inboxId"));

        TestJobRunners.runDue(context, processJob);

        assertThat(inboxRow(inboxId)).containsEntry("status", "FAILED").containsEntry("attempts", 1);
        assertThat((String) inboxRow(inboxId).get("last_error")).contains("simulated processing failure");

        MvcResult list = mvc.perform(get("/api/webhook-inbox").param("status", "FAILED")
                .with(sandbox.as(ADMIN, "admin:connectors"))).andReturn();
        assertThat(list.getResponse().getStatus()).isEqualTo(200);
        assertThat((List<String>) json(list, "$.items[*].providerEventId")).containsExactly(eventId);
        assertThat((String) json(list, "$.items[0].connectorCode")).isEqualTo("FX-FEED-T");

        MvcResult forbidden = mvc.perform(post("/api/webhook-inbox/{id}/replay", inboxId)
                .with(sandbox.as(ANALYST)).with(xsrf())).andReturn();
        assertThat(forbidden.getResponse().getStatus()).isEqualTo(403);

        MvcResult replayed = mvc.perform(post("/api/webhook-inbox/{id}/replay", inboxId)
                .with(sandbox.as(ADMIN, "admin:connectors")).with(xsrf())).andReturn();
        assertThat(replayed.getResponse().getStatus()).isEqualTo(202);
        assertThat((String) json(replayed, "$.status")).isEqualTo("RECEIVED");
        assertThat(owner().sql("select count(*) from audit_event where tenant_id = :t and action = 'webhook.replayed'")
                .param("t", sandbox.tenantId()).query(Long.class).single()).isEqualTo(1);

        MvcResult again = mvc.perform(post("/api/webhook-inbox/{id}/replay", inboxId)
                .with(sandbox.as(ADMIN, "admin:connectors")).with(xsrf())).andReturn();
        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat((String) json(again, "$.code")).isEqualTo("webhook_not_replayable");
    }

    @Test
    void secretsAreEncryptedAtRestAndNeverListed() {
        String secret = asSystem(transactions, sandbox.tenantId(),
                status -> connectors.secret(connector.id()).orElseThrow());
        Map<String, Object> row = owner().sql("select secret_ciphertext, secret_key_id from connector where id = :id")
                .param("id", connector.id()).query().singleRow();

        assertThat(new String((byte[]) row.get("secret_ciphertext"), StandardCharsets.ISO_8859_1))
                .doesNotContain(secret);
        assertThat(row.get("secret_key_id")).isNotNull();
        assertThat(connector.hasSecret()).isTrue();
        assertThat(json.writeValueAsString(connector)).doesNotContain(secret);
    }

    @Test
    void inProcessDeliveriesMustTargetTheBoundTenantsConnector() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = sign("evt-" + UUID.randomUUID(), "rates/updated", body);
        TestSandbox other = TestSandbox.create(mvc);

        assertThatThrownBy(() -> asSystem(transactions, other.tenantId(),
                status -> intake.receive(connector.id(), headers, body)))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo("not_found"));
        UUID id = asSystem(transactions, sandbox.tenantId(), status -> intake.receive(connector.id(), headers, body));
        assertThat(inboxRow(id)).containsEntry("status", "RECEIVED");
    }

    @Test
    void seededConnectorsGetTheirSecretOnFirstUse() throws Exception {
        UUID shopify = asSystem(transactions, sandbox.tenantId(),
                status -> connectors.findByCode("SAHRA-STORE").orElseThrow().id());
        assertThat(asSystem(transactions, sandbox.tenantId(), status -> connectors.find(shopify).orElseThrow())
                .hasSecret()).isFalse();
        byte[] body = "{\"id\": 1}".getBytes(StandardCharsets.UTF_8);

        Map<String, String> headers = asSystem(transactions, sandbox.tenantId(),
                status -> connectors.sign(shopify, "evt-" + UUID.randomUUID(), "unknown/topic", body));
        MvcResult result = mvc.perform(delivery(shopify, headers, body)).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(202);
        assertThat(owner().sql("select count(*) from audit_event where tenant_id = :t "
                        + "and action = 'connector.secret_generated'")
                .param("t", sandbox.tenantId()).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void theShopifyMockSendsSignedDeliveriesThroughTheSameIntake() throws Exception {
        UUID store = asSystem(transactions, sandbox.tenantId(),
                status -> connectors.findByCode("SAHRA-STORE").orElseThrow().id());
        String event = "{\"eventId\": \"mock-" + UUID.randomUUID() + "\"}";

        MvcResult sent = mvc.perform(mockEvent(store, event).with(sandbox.as(ADMIN, "admin:connectors")))
                .andReturn();
        MvcResult again = mvc.perform(mockEvent(store, event).with(sandbox.as(ADMIN, "admin:connectors")))
                .andReturn();

        assertThat(sent.getResponse().getStatus()).isEqualTo(202);
        UUID inboxId = UUID.fromString(json(sent, "$.inboxId"));
        assertThat(inboxRow(inboxId)).containsEntry("status", "RECEIVED").containsEntry("topic", "orders/create")
                .containsEntry("signature_ok", true);
        assertThat(owner().sql("select payload ->> 'financial_status' from webhook_inbox where id = :id")
                .param("id", inboxId).query(String.class).single()).isEqualTo("pending");
        assertThat(again.getResponse().getStatus()).isEqualTo(200);
        assertThat((String) json(again, "$.status")).isEqualTo("DUPLICATE");
        assertThat(mvc.perform(mockEvent(store, event).with(sandbox.as(ANALYST))).andReturn().getResponse()
                .getStatus()).isEqualTo(403);
        TestSandbox other = TestSandbox.create(mvc);
        MvcResult foreign = mvc.perform(mockEvent(store, "{}").with(other.as(ADMIN, "admin:connectors")))
                .andReturn();
        assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void aConnectorsDeliveriesAreAppliedInTheOrderTheyArrived() throws Exception {
        String earlier = "evt-" + UUID.randomUUID();
        String later = "evt-" + UUID.randomUUID();
        UUID first = deliver(earlier, "{\"rates\": {\"USD\": \"48.10\"}}");
        UUID second = deliver(later, "{\"rates\": {\"USD\": \"48.30\"}}");

        runJobOf(second); // the later delivery's job runs first: it applies the earlier one, which is still waiting

        assertThat(inboxRow(first)).containsEntry("status", "PROCESSED");
        assertThat(inboxRow(second)).containsEntry("status", "RECEIVED");

        runJobOf(first); // its own row is applied already: it applies the next waiting one

        assertThat(inboxRow(second)).containsEntry("status", "PROCESSED");
        assertThat(FxRatesProcessor.processedEventIds()).containsSubsequence(earlier, later);
    }

    @Test
    void aFailedDeliveryDoesNotHoldBackLaterOnesAndIsRetriedByItsOwnJob() throws Exception {
        UUID failing = deliver("evt-" + UUID.randomUUID(), "{\"fail\": true}");
        UUID next = deliver("evt-" + UUID.randomUUID(), "{\"rates\": {}}");

        assertThatThrownBy(() -> runJobOf(failing)).hasMessageContaining("simulated processing failure");
        runJobOf(next);
        assertThatThrownBy(() -> runJobOf(failing)).hasMessageContaining("simulated processing failure");

        assertThat(inboxRow(next)).containsEntry("status", "PROCESSED");
        assertThat(inboxRow(failing)).containsEntry("status", "FAILED").containsEntry("attempts", 2);
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    private Map<String, String> sign(String eventId, String topic, byte[] body) {
        return new HashMap<>(asSystem(transactions, sandbox.tenantId(),
                status -> connectors.sign(connector.id(), eventId, topic, body)));
    }

    private static MockHttpServletRequestBuilder delivery(UUID connectorId, Map<String, String> headers,
            byte[] body) {
        MockHttpServletRequestBuilder request = post("/api/webhooks/{id}", connectorId)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        headers.forEach((name, value) -> {
            if (!name.equalsIgnoreCase("content-type")) {
                request.header(name, value);
            }
        });
        return request;
    }

    private Map<String, Object> inboxRow(UUID id) {
        return owner().sql("select status, topic, signature_ok, attempts, last_error from webhook_inbox where id = :id")
                .param("id", id).query().singleRow();
    }

    private long inboxCount() {
        return owner().sql("select count(*) from webhook_inbox where tenant_id = :t and connector_id = :c")
                .param("t", sandbox.tenantId()).param("c", connector.id()).query(Long.class).single();
    }

    private static MockHttpServletRequestBuilder mockEvent(UUID connectorId, String jsonBody) {
        return post("/mock/shopify/connectors/{id}/events", connectorId).with(xsrf())
                .contentType(MediaType.APPLICATION_JSON).content(jsonBody);
    }

    private UUID deliver(String eventId, String jsonBody) throws Exception {
        byte[] body = jsonBody.getBytes(StandardCharsets.UTF_8);
        MvcResult result = mvc.perform(delivery(connector.id(), sign(eventId, "rates/updated", body), body))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(202);
        return UUID.fromString(json(result, "$.inboxId"));
    }

    /** Runs the processing job of one inbox row, as the job runner would (tenant bound, one transaction). */
    private void runJobOf(UUID inboxId) {
        asSystem(transactions, sandbox.tenantId(), status -> {
            processJob.handle(json.readTree("{\"inboxId\": \"" + inboxId + "\"}"));
            return null;
        });
    }
}
