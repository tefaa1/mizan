package app.mizan.platform.webhooks;

import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Webhook payload retention (V8, {@code platform.redact-webhook-payloads}): final deliveries older than the retention
 * (default 30 days) lose their raw payload, RECEIVED and recent ones keep it, a second run changes nothing, and a
 * redacted delivery can no longer be replayed.
 */
@PlatformDataTest
class WebhookRedactionIT {

    @Autowired
    RedactWebhookPayloadsJob job;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MockMvc mvc;

    UUID tenant;
    UUID connector;

    @BeforeEach
    void setUp() {
        tenant = createTenant("REAL");
        connector = Ids.newId();
        owner().sql("""
                        insert into connector (id, tenant_id, kind, code, name)
                        values (:id, :t, 'SHOPIFY_MOCK', 'STORE', 'Store')
                        """)
                .param("id", connector).param("t", tenant).update();
    }

    @Test
    void finalDeliveriesOlderThanTheRetentionAreRedactedOnce() throws Exception {
        UUID oldProcessed = delivery("PROCESSED", 40);
        UUID oldFailed = delivery("FAILED", 31);
        UUID oldDuplicate = delivery("DUPLICATE", 45);
        UUID oldReceived = delivery("RECEIVED", 40);
        UUID recentProcessed = delivery("PROCESSED", 5);

        int first = job.redact();
        int second = job.redact();

        assertThat(first).isGreaterThanOrEqualTo(3);
        assertThat(second).isZero();
        for (UUID redacted : new UUID[] {oldProcessed, oldFailed, oldDuplicate}) {
            assertThat(payload(redacted)).isEqualTo("{\"redacted\": true}");
            assertThat(redactedAt(redacted)).isTrue();
        }
        for (UUID kept : new UUID[] {oldReceived, recentProcessed}) {
            assertThat(payload(kept)).contains("Mona Hassan");
            assertThat(redactedAt(kept)).isFalse();
        }

        UUID user = createUser(tenant, "admin", "Admin");
        mvc.perform(post("/api/webhook-inbox/{id}/replay", oldFailed).with(session(tenant, user, "admin:connectors"))
                        .with(xsrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("webhook_payload_redacted"));
    }

    @Test
    void theRetentionIsAtLeastADayAndTheFunctionNeedsNoTenant() {
        assertThatThrownBy(() -> jdbc.sql("select platform_redact_webhook_payloads(interval '1 hour')")
                .query().singleValue())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("22023"));
        assertThat(jdbc.sql("select platform_redact_webhook_payloads(interval '3650 days')").query(Integer.class)
                .single()).isZero();
        assertThat(job.type()).isEqualTo("platform.redact-webhook-payloads");
    }

    private UUID delivery(String status, int daysAgo) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into webhook_inbox (id, tenant_id, connector_id, provider_event_id, topic, received_at,
                                                   signature_ok, payload, status)
                        values (:id, :t, :c, :event, 'orders/create', now() - make_interval(days => :days), true,
                                cast(:payload as jsonb), :status)
                        """)
                .param("id", id).param("t", tenant).param("c", connector).param("event", "evt-" + id)
                .param("days", daysAgo).param("status", status)
                .param("payload", "{\"customer\": {\"name\": \"Mona Hassan\", \"phone\": \"+201000000000\"}}")
                .update();
        return id;
    }

    private String payload(UUID id) {
        return owner().sql("select payload::text from webhook_inbox where id = :id").param("id", id)
                .query(String.class).single();
    }

    private boolean redactedAt(UUID id) {
        return owner().sql("select payload_redacted_at is not null from webhook_inbox where id = :id")
                .param("id", id).query(Boolean.class).single();
    }
}
