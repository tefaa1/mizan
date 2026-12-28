package app.mizan.platform.events;

import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.inTenant;
import static app.mizan.platform.tenancy.TestTenants.session;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.events.RecordingSink.Frame;
import app.mizan.platform.security.DemoBrowser;
import app.mizan.platform.security.SessionCookies;
import app.mizan.platform.tenancy.PlatformDataTest;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@PlatformDataTest
class EventHubIT {

    @Autowired
    EventHub hub;

    @Autowired
    MockMvc mvc;

    @Autowired
    PlatformTransactionManager transactionManager;

    UUID tenant;
    UUID user;

    @BeforeEach
    void setUp() {
        tenant = createTenant("REAL");
        user = createUser(tenant, "sales_manager", "Salma Sales");
    }

    @Test
    void eventsPublishedInADatabaseTransactionAreDeliveredAfterCommitOnly() {
        RecordingSink sink = new RecordingSink();
        Subscription subscription = hub.subscribe(tenant, List.of("orders"), sink);
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        try {
            sink.awaitEvent(EventHub.READY_EVENT);

            inTenant(transactions, tenant, status -> {
                hub.publish("orders", "order.cancelled", Map.of("id", "O-1"));
                status.setRollbackOnly();
                return null;
            });
            inTenant(transactions, tenant, status -> {
                hub.publish("orders", "order.created", Map.of("id", "O-2"));
                // still inside the transaction: nothing may have been queued yet
                assertThat(sink.liveEvents()).isEmpty();
                return null;
            });

            Frame created = sink.awaitEvent("order.created");
            assertThat(created.data()).isEqualTo("{\"id\":\"O-2\"}");
            assertThat(sink.liveEvents()).extracting(Frame::name).containsExactly("order.created");
        } finally {
            subscription.close();
        }
    }

    @Test
    void theEventStreamSendsSnapshotsReadyAndLiveEventsOfTheCallersTenant() throws Exception {
        UUID otherTenant = createTenant("REAL");
        MvcResult result = mvc.perform(get("/api/events").param("topics", "clock,orders")
                        .with(session(tenant, user, TestEventTopics.ORDERS_READ)))
                .andExpect(request().asyncStarted())
                .andExpect(status().isOk())
                .andExpect(header().string("X-Accel-Buffering", "no"))
                .andExpect(header().string("Cache-Control", "no-cache, no-transform"))
                .andReturn();
        try {
            assertThat(MediaType.parseMediaType(result.getResponse().getContentType()))
                    .satisfies(type -> assertThat(type.isCompatibleWith(MediaType.TEXT_EVENT_STREAM)).isTrue());
            awaitBody(result, "event:ready");
            String start = body(result);
            assertThat(start).contains("retry:3000", "event:clock.snapshot", "\"asOfDate\":\"2026-12-02\"");
            assertThat(start.indexOf("event:clock.snapshot")).isLessThan(start.indexOf("event:ready"));

            hub.publish(otherTenant, "orders", "order.created", Map.of("id", "NOT-MINE"));
            hub.publish(tenant, "orders", "order.created", Map.of("id", "O-9"));
            hub.publish(tenant, "orders", "order.updated", Map.of("customer", "شركة الدلتا للتوزيع"));

            awaitBody(result, "order.updated");
            // "data:" may or may not be followed by a space; both are valid SSE
            assertThat(body(result)).containsPattern("event:order.created\ndata: ?\\{\"id\":\"O-9\"}\n")
                    .containsPattern("event:order.updated\ndata: ?\\{\"customer\":\"شركة الدلتا للتوزيع\"}\n")
                    .doesNotContain("NOT-MINE");
            assertThat(hub.subscriberCount(tenant)).isEqualTo(1);
        } finally {
            result.getRequest().getAsyncContext().complete();
        }
        await().atMost(Duration.ofSeconds(10)).until(() -> hub.subscriberCount(tenant) == 0);
    }

    @Test
    void theEventStreamNeedsASessionAndValidTopics() throws Exception {
        mvc.perform(get("/api/events").param("topics", "clock"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/events").param("topics", "Orders;drop").with(session(tenant, user)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_topics"));
        mvc.perform(get("/api/events").with(session(tenant, user)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("topics"));
        assertThat(hub.subscriberCount(tenant)).isZero();
    }

    @Test
    void theEventStreamCarriesOnlyDeclaredTopicsTheSessionMayFollow() throws Exception {
        mvc.perform(get("/api/events").param("topics", "clock,payroll").with(session(tenant, user)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("unknown_topic"));
        mvc.perform(get("/api/events").param("topics", "clock,orders").with(session(tenant, user, "audit:read")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("topic_forbidden"));
        assertThat(hub.subscriberCount(tenant)).isZero();
    }

    @Test
    void signingOutEndsTheUsersOpenStreams() throws Exception {
        DemoBrowser browser = new DemoBrowser(mvc);
        UUID sandbox = DemoBrowser.uuid(browser.loginAs("owner"), "$.tenant.id");
        MvcResult stream = mvc.perform(get("/api/events").param("topics", "clock")
                        .cookie(new Cookie(SessionCookies.NAME, browser.session())))
                .andExpect(request().asyncStarted())
                .andReturn();
        awaitBody(stream, "event:ready");
        assertThat(hub.subscriberCount(sandbox)).isEqualTo(1);

        assertThat(browser.post("/api/auth/logout", null).getResponse().getStatus()).isEqualTo(204);

        await().atMost(Duration.ofSeconds(10)).until(() -> hub.subscriberCount(sandbox) == 0);
    }

    private static void awaitBody(MvcResult result, String fragment) {
        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(20))
                .until(() -> body(result).contains(fragment));
    }

    /** The stream as a browser decodes it (SSE is always UTF-8). */
    private static String body(MvcResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }
}
