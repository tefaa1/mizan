package app.mizan.platform.webhooks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.web.DomainException;
import java.time.Duration;
import java.time.InstantSource;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.util.unit.DataSize;

/**
 * Fix SEC-2: unsigned deliveries cannot use up a connector's allowance (it is spent only after the signature
 * verified), and each client address has its own allowance for rejected deliveries.
 */
class WebhooksControllerTest {

    private static final UUID CONNECTOR = UUID.randomUUID();

    /** An intake that refuses deliveries as forged unless told to accept them. */
    static final class FakeIntake extends WebhookIntakeService {

        final AtomicBoolean signed = new AtomicBoolean();

        FakeIntake() {
            super(null, null, null, null, null, null, InstantSource.system());
        }

        @Override
        Receipt deliver(UUID connectorId, Map<String, String> headers, byte[] body, Runnable authenticated) {
            if (!signed.get()) {
                throw new DomainException("invalid_signature", "forged", HttpStatus.UNAUTHORIZED);
            }
            authenticated.run();
            return new Receipt(UUID.randomUUID(), "RECEIVED", null);
        }
    }

    private static WebhooksController controller(FakeIntake intake, int connectorCapacity, int failureCapacity) {
        WebhookProperties properties = new WebhookProperties(DataSize.ofMegabytes(1), Duration.ofMinutes(5),
                new WebhookProperties.RateLimit(connectorCapacity, Duration.ofMinutes(1)), Duration.ofDays(30),
                new WebhookProperties.FailureLimit(failureCapacity, Duration.ofMinutes(1)));
        return new WebhooksController(intake,
                new WebhookRateLimiter(connectorCapacity, Duration.ofMinutes(1), InstantSource.system()), properties);
    }

    private static MockHttpServletRequest from(String address) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/webhooks/" + CONNECTOR);
        request.setRemoteAddr(address);
        return request;
    }

    @Test
    void forgedDeliveriesDoNotSpendTheConnectorsAllowance() {
        FakeIntake intake = new FakeIntake();
        WebhooksController controller = controller(intake, 2, 100);
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> controller.receive(CONNECTOR, new byte[0], from("198.51.100.1")))
                    .isInstanceOfSatisfying(DomainException.class,
                            e -> assertThat(e.code()).isEqualTo("invalid_signature"));
        }
        intake.signed.set(true);
        assertThat(controller.receive(CONNECTOR, new byte[0], from("198.51.100.2")).getStatusCode().value())
                .isEqualTo(202);
        assertThat(controller.receive(CONNECTOR, new byte[0], from("198.51.100.2")).getStatusCode().value())
                .isEqualTo(202);
        // the connector's own limit still applies to signed deliveries
        assertThatThrownBy(() -> controller.receive(CONNECTOR, new byte[0], from("198.51.100.2")))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo("rate_limited"));
    }

    @Test
    void aClientThatKeepsFailingIsRefusedWithoutAffectingOthers() {
        FakeIntake intake = new FakeIntake();
        WebhooksController controller = controller(intake, 100, 3);
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> controller.receive(CONNECTOR, new byte[0], from("203.0.113.9")))
                    .isInstanceOfSatisfying(DomainException.class,
                            e -> assertThat(e.code()).isEqualTo("invalid_signature"));
        }
        intake.signed.set(true);
        assertThatThrownBy(() -> controller.receive(CONNECTOR, new byte[0], from("203.0.113.9")))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("rate_limited");
                    assertThat(e.status().value()).isEqualTo(429);
                });
        assertThat(controller.receive(CONNECTOR, new byte[0], from("203.0.113.10")).getStatusCode().value())
                .isEqualTo(202);
    }
}
