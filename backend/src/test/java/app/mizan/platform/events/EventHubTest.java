package app.mizan.platform.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import app.mizan.platform.events.RecordingSink.Frame;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.tenancy.TenantNotBoundException;
import app.mizan.platform.web.DomainException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EventHubTest {

    private static final UUID TENANT_A = UUID.fromString("0190c1f0-0000-7000-8000-00000000000a");
    private static final UUID TENANT_B = UUID.fromString("0190c1f0-0000-7000-8000-00000000000b");

    private final JsonMapper json = JsonMapper.builder().build();
    private final List<EventHub> hubs = new ArrayList<>();

    @AfterEach
    void stopHubs() {
        hubs.forEach(EventHub::stop);
    }

    @Test
    void snapshotsComeFirstThenReadyThenLiveEvents() {
        EventHub hub = hub(provider("orders", () -> Map.of("open", 2)));
        RecordingSink sink = new RecordingSink();

        Subscription subscription = hub.subscribe(TENANT_A, List.of("orders", "clock"), sink);
        sink.awaitEvent(EventHub.READY_EVENT);
        hub.publish(TENANT_A, "orders", "order.created", Map.of("id", "o-1"));
        sink.awaitEvent("order.created");

        assertThat(sink.eventNames()).containsExactly("orders.snapshot", "ready", "order.created");
        assertThat(sink.events().get(0).data()).isEqualTo("{\"open\":2}");
        JsonNode ready = json.readTree(sink.events().get(1).data());
        assertThat(ready.get("subscriptionId").asString()).isEqualTo(subscription.id().toString());
        assertThat(ready.get("topics").valueStream().map(JsonNode::asString)).containsExactly("orders", "clock");
        assertThat(sink.events().get(2).data()).isEqualTo("{\"id\":\"o-1\"}");
        assertThat(subscription.tenantId()).isEqualTo(TENANT_A);
    }

    @Test
    void snapshotsAreTakenAsTheSubscribersTenant() {
        AtomicReference<Optional<UUID>> tenantDuringSnapshot = new AtomicReference<>();
        EventHub hub = hub(provider("orders", () -> {
            tenantDuringSnapshot.set(TenantContext.current());
            return Map.of();
        }));

        hub.subscribe(TENANT_A, List.of("orders"), new RecordingSink());

        assertThat(tenantDuringSnapshot.get()).contains(TENANT_A);
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    void eventsReachOnlySubscribersOfTheirTenantAndTopic() {
        EventHub hub = hub();
        RecordingSink tenantAOrders = subscribed(hub, TENANT_A, "orders");
        RecordingSink tenantBOrders = subscribed(hub, TENANT_B, "orders");
        RecordingSink tenantAClock = subscribed(hub, TENANT_A, "clock");

        hub.publish(TENANT_A, "orders", "order.created", Map.of("id", "o-1"));
        hub.publish(TENANT_B, "orders", "marker", Map.of());
        hub.publish(TENANT_A, "clock", "marker", Map.of());

        tenantAOrders.awaitEvent("order.created");
        tenantBOrders.awaitEvent("marker");
        tenantAClock.awaitEvent("marker");
        assertThat(tenantAOrders.liveEvents()).extracting(Frame::name).containsExactly("order.created");
        assertThat(tenantBOrders.liveEvents()).extracting(Frame::name).containsExactly("marker");
        assertThat(tenantAClock.liveEvents()).extracting(Frame::name).containsExactly("marker");
    }

    @Test
    void publishGoesToTheBoundTenant() {
        EventHub hub = hub();
        RecordingSink sink = subscribed(hub, TENANT_A, "orders");

        TenantContext.runAs(TENANT_A, () -> hub.publish("orders", "order.created", Map.of()));

        sink.awaitEvent("order.created");
        assertThatThrownBy(() -> hub.publish("orders", "order.created", Map.of()))
                .isInstanceOf(TenantNotBoundException.class);
    }

    @Test
    void eventsPublishedInATransactionAreDeliveredOnlyAfterCommit() {
        EventHub hub = hub();
        RecordingSink sink = subscribed(hub, TENANT_A, "orders");
        TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

        transaction.executeWithoutResult(status -> {
            hub.publish(TENANT_A, "orders", "order.created", Map.of());
            // A publisher on another thread (no transaction) is delivered at once. Events of one subscriber are sent
            // in queue order, so had the transactional event been queued already it would arrive before the marker.
            CompletableFuture.runAsync(() -> hub.publish(TENANT_A, "orders", "marker", Map.of())).join();
            sink.awaitEvent("marker");
            assertThat(sink.liveEvents()).extracting(Frame::name).containsExactly("marker");
        });

        sink.awaitEvent("order.created");
        assertThat(sink.liveEvents()).extracting(Frame::name).containsExactly("marker", "order.created");
    }

    @Test
    void eventsOfARolledBackTransactionAreDropped() {
        EventHub hub = hub();
        RecordingSink sink = subscribed(hub, TENANT_A, "orders");
        TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

        transaction.executeWithoutResult(status -> {
            hub.publish(TENANT_A, "orders", "order.created", Map.of());
            status.setRollbackOnly();
        });
        hub.publish(TENANT_A, "orders", "marker", Map.of());

        sink.awaitEvent("marker");
        assertThat(sink.liveEvents()).extracting(Frame::name).containsExactly("marker");
    }

    @Test
    void aSubscriberThatFallsTooFarBehindIsDisconnectedWithoutSlowingPublishers() {
        EventHub hub = hub(new EventProperties(Duration.ofSeconds(15), Duration.ofMinutes(30), 4, 50, 10,
                Duration.ofSeconds(3)));
        RecordingSink stalled = new RecordingSink();
        stalled.block();
        Subscription subscription = hub.subscribe(TENANT_A, List.of("orders"), stalled);
        RecordingSink healthy = subscribed(hub, TENANT_A, "orders");

        for (int i = 0; i < 10; i++) {
            hub.publish(TENANT_A, "orders", "order.created", Map.of("n", i));
            // the healthy client keeps up (never more than one event queued); the stalled one reads nothing
            int received = i + 1;
            await().atMost(Duration.ofSeconds(10)).until(() -> healthy.liveEvents().size() == received);
        }

        assertThat(subscription.isOpen()).isFalse();
        assertThat(hub.subscriberCount(TENANT_A)).isEqualTo(1);
        stalled.open();
        await().atMost(Duration.ofSeconds(10)).until(stalled::isCompleted);
    }

    @Test
    void aClientThatWentAwayIsRemoved() {
        EventHub hub = hub();
        RecordingSink gone = new RecordingSink();
        gone.failSends();

        Subscription subscription = hub.subscribe(TENANT_A, List.of("orders"), gone);

        await().atMost(Duration.ofSeconds(10)).until(() -> hub.subscriberCount(TENANT_A) == 0);
        assertThat(subscription.isOpen()).isFalse();
        assertThat(gone.isCompleted()).isFalse();
    }

    @Test
    void heartbeatsKeepIdleStreamsAlive() {
        EventHub hub = hub(new EventProperties(Duration.ofMillis(50), Duration.ofMinutes(30), 100, 50, 10,
                Duration.ofSeconds(3)));
        RecordingSink sink = subscribed(hub, TENANT_A, "orders");

        await().atMost(Duration.ofSeconds(10))
                .until(() -> sink.frames().stream().filter(Frame::isComment).count() >= 2);
        assertThat(sink.frames().stream().filter(Frame::isComment).map(Frame::data)).allMatch("keepalive"::equals);
    }

    @Test
    void topicListsAreValidated() {
        assertThat(EventHub.parseTopics(" orders, clock ,,orders")).containsExactly("orders", "clock");
        assertThat(EventHub.parseTopics("invoice.overdue,ai:suggestions,stock_levels-2"))
                .containsExactly("invoice.overdue", "ai:suggestions", "stock_levels-2");

        for (String invalid : List.of("", " , ", "Orders", "orders,../etc", "a b", "-orders")) {
            assertThatThrownBy(() -> EventHub.parseTopics(invalid))
                    .isInstanceOfSatisfying(DomainException.class, e -> {
                        assertThat(e.code()).isEqualTo("invalid_topics");
                        assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    });
        }
        String tooMany = String.join(",", IntStream.range(0, EventHub.MAX_TOPICS + 1).mapToObj(i -> "t" + i).toList());
        assertThatThrownBy(() -> EventHub.parseTopics(tooMany)).isInstanceOf(DomainException.class);

        EventHub hub = hub();
        assertThatThrownBy(() -> hub.subscribe(TENANT_A, List.of("BAD"), new RecordingSink()))
                .isInstanceOf(DomainException.class);
        assertThat(hub.subscriberCount()).isZero();
        assertThatThrownBy(() -> hub.publish(TENANT_A, "Bad Topic", "x", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void eachTenantHasALimitOfOpenStreams() {
        EventHub hub = hub(new EventProperties(Duration.ofSeconds(15), Duration.ofMinutes(30), 100, 2, 10,
                Duration.ofSeconds(3)));
        Subscription first = hub.subscribe(TENANT_A, List.of("orders"), new RecordingSink());
        hub.subscribe(TENANT_A, List.of("orders"), new RecordingSink());

        assertThatThrownBy(() -> hub.subscribe(TENANT_A, List.of("orders"), new RecordingSink()))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("too_many_streams");
                    assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                });
        hub.subscribe(TENANT_B, List.of("orders"), new RecordingSink());

        first.close();
        hub.subscribe(TENANT_A, List.of("orders"), new RecordingSink());
        assertThat(hub.subscriberCount(TENANT_A)).isEqualTo(2);
    }

    @Test
    void closingASubscriptionEndsTheStream() {
        EventHub hub = hub();
        RecordingSink sink = new RecordingSink();
        Subscription subscription = hub.subscribe(TENANT_A, List.of("orders"), sink);
        sink.awaitEvent(EventHub.READY_EVENT);

        subscription.close();
        subscription.close();

        await().atMost(Duration.ofSeconds(10)).until(sink::isCompleted);
        assertThat(hub.subscriberCount(TENANT_A)).isZero();
        hub.publish(TENANT_A, "orders", "order.created", Map.of());
        assertThat(sink.liveEvents()).isEmpty();
    }

    @Test
    void stoppingTheHubEndsEveryStreamAndRefusesNewOnesUntilRestarted() {
        EventHub hub = hub();
        RecordingSink first = subscribed(hub, TENANT_A, "orders");
        RecordingSink second = subscribed(hub, TENANT_B, "clock");

        hub.stop();

        await().atMost(Duration.ofSeconds(10)).until(() -> first.isCompleted() && second.isCompleted());
        assertThat(hub.subscriberCount()).isZero();
        assertThatThrownBy(() -> hub.subscribe(TENANT_A, List.of("orders"), new RecordingSink()))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("shutting_down");
                    assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                });

        hub.start();
        subscribed(hub, TENANT_A, "orders");
        assertThat(hub.subscriberCount()).isEqualTo(1);
    }

    @Test
    void aFailingSnapshotProviderDoesNotBreakTheSubscription() {
        EventHub hub = hub(provider("orders", () -> {
            throw new IllegalStateException("database unavailable");
        }), provider("clock", () -> Map.of("offsetSeconds", 0)));
        RecordingSink sink = new RecordingSink();

        hub.subscribe(TENANT_A, List.of("orders", "clock"), sink);

        sink.awaitEvent(EventHub.READY_EVENT);
        assertThat(sink.eventNames()).containsExactly("clock.snapshot", "ready");
    }

    // --- browser streams: topics, limits and lifetime follow the session ------------------------------------------------

    @Test
    void browsersMayFollowOnlyDeclaredTopicsTheirPermissionsAllow() {
        EventHub hub = hub();
        Subscriber clerk = subscriber(TENANT_A, USER_1, "audit:read");
        Subscriber salesManager = subscriber(TENANT_A, USER_2, "orders:read");

        assertThatThrownBy(() -> hub.subscribe(clerk, List.of("clock", "payroll"), new RecordingSink()))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("unknown_topic");
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                });
        assertThatThrownBy(() -> hub.subscribe(clerk, List.of("clock", "orders"), new RecordingSink()))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("topic_forbidden");
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                });
        assertThat(hub.subscriberCount()).isZero();

        RecordingSink clock = new RecordingSink();
        hub.subscribe(clerk, List.of("clock"), clock);
        RecordingSink orders = new RecordingSink();
        hub.subscribe(salesManager, List.of("orders", "clock"), orders);
        clock.awaitEvent(EventHub.READY_EVENT);
        orders.awaitEvent(EventHub.READY_EVENT);
        // server-side subscriptions are not restricted to declared topics
        hub.subscribe(TENANT_A, List.of("payroll"), new RecordingSink());
        assertThat(hub.subscriberCount(TENANT_A)).isEqualTo(3);
    }

    @Test
    void eachUserHasALimitOfOpenStreams() {
        EventHub hub = hub(new EventProperties(Duration.ofSeconds(15), Duration.ofMinutes(30), 100, 50, 2,
                Duration.ofSeconds(3)));
        Subscriber user = subscriber(TENANT_A, USER_1);
        Subscription first = hub.subscribe(user, List.of("clock"), new RecordingSink());
        hub.subscribe(user, List.of("clock"), new RecordingSink());

        assertThatThrownBy(() -> hub.subscribe(user, List.of("clock"), new RecordingSink()))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("too_many_streams");
                    assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                });
        hub.subscribe(subscriber(TENANT_A, USER_2), List.of("clock"), new RecordingSink());

        first.close();
        hub.subscribe(user, List.of("clock"), new RecordingSink());
        assertThat(hub.subscriberCount(TENANT_A)).isEqualTo(3);
    }

    @Test
    void aStreamEndsWhenItsSessionExpires() {
        Clock clock = Clock.fixed(Instant.parse("2026-03-01T08:00:00Z"), ZoneOffset.UTC);
        EventHub hub = hub(EventProperties.defaults(), clock);
        RecordingSink sink = new RecordingSink();

        Subscription subscription = hub.subscribe(
                new Subscriber(TENANT_A, USER_1, Set.of(), clock.instant().plusMillis(300)), List.of("clock"), sink);
        sink.awaitEvent(EventHub.READY_EVENT);

        await().atMost(Duration.ofSeconds(10)).until(sink::isCompleted);
        assertThat(subscription.isOpen()).isFalse();
        assertThat(hub.subscriberCount(TENANT_A)).isZero();

        assertThatThrownBy(() -> hub.subscribe(new Subscriber(TENANT_A, USER_1, Set.of(), clock.instant()),
                List.of("clock"), new RecordingSink()))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("session_expired");
                    assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
                });
    }

    @Test
    void closingAUserEndsOnlyThatUsersStreamsAndClosingATenantEndsAll() {
        EventHub hub = hub();
        RecordingSink first = subscribed(hub, subscriber(TENANT_A, USER_1));
        RecordingSink second = subscribed(hub, subscriber(TENANT_A, USER_1));
        RecordingSink colleague = subscribed(hub, subscriber(TENANT_A, USER_2));
        RecordingSink otherTenant = subscribed(hub, subscriber(TENANT_B, USER_1));

        hub.closeUser(TENANT_A, USER_1);

        await().atMost(Duration.ofSeconds(10)).until(() -> first.isCompleted() && second.isCompleted());
        assertThat(colleague.isCompleted()).isFalse();
        assertThat(otherTenant.isCompleted()).isFalse();
        assertThat(hub.subscriberCount(TENANT_A)).isEqualTo(1);

        RecordingSink server = subscribed(hub, TENANT_A, "clock");
        hub.closeTenant(TENANT_A);

        await().atMost(Duration.ofSeconds(10)).until(() -> colleague.isCompleted() && server.isCompleted());
        assertThat(hub.subscriberCount(TENANT_A)).isZero();
        assertThat(hub.subscriberCount(TENANT_B)).isEqualTo(1);
    }

    @Test
    void streamsOfASignOutEndOnlyOnceItCommits() {
        EventHub hub = hub();
        RecordingSink sink = subscribed(hub, subscriber(TENANT_A, USER_1));
        TransactionTemplate transaction = new TransactionTemplate(new NoOpTransactionManager());

        transaction.executeWithoutResult(status -> {
            hub.closeUser(TENANT_A, USER_1);
            status.setRollbackOnly();
        });
        assertThat(hub.subscriberCount(TENANT_A)).as("rolled back: the session lives on").isEqualTo(1);

        transaction.executeWithoutResult(status -> {
            hub.closeUser(TENANT_A, USER_1);
            assertThat(hub.subscriberCount(TENANT_A)).as("not before commit").isEqualTo(1);
        });
        await().atMost(Duration.ofSeconds(10)).until(sink::isCompleted);
        assertThat(hub.subscriberCount(TENANT_A)).isZero();
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    private static final UUID USER_1 = UUID.fromString("0190c1f0-0000-7000-8000-000000000001");
    private static final UUID USER_2 = UUID.fromString("0190c1f0-0000-7000-8000-000000000002");

    /** Topics as modules declare them: the clock for everyone, orders for holders of {@code orders:read}. */
    private static final List<EventTopic> TOPICS = List.of(EventTopic.open("clock"),
            EventTopic.requiring("orders", "orders:read"));

    private EventHub hub(TopicSnapshotProvider... providers) {
        return hub(EventProperties.defaults(), providers);
    }

    private EventHub hub(EventProperties properties, TopicSnapshotProvider... providers) {
        return hub(properties, Clock.systemUTC(), providers);
    }

    private EventHub hub(EventProperties properties, Clock clock, TopicSnapshotProvider... providers) {
        EventHub hub = new EventHub(json, () -> List.of(providers), () -> TOPICS,
                TransactionOperations.withoutTransaction(), properties, clock);
        hub.start();
        hubs.add(hub);
        return hub;
    }

    private static Subscriber subscriber(UUID tenantId, UUID userId, String... permissions) {
        return new Subscriber(tenantId, userId, Set.of(permissions), null);
    }

    private static RecordingSink subscribed(EventHub hub, Subscriber subscriber) {
        RecordingSink sink = new RecordingSink();
        hub.subscribe(subscriber, List.of("clock"), sink);
        sink.awaitEvent(EventHub.READY_EVENT);
        return sink;
    }

    private static RecordingSink subscribed(EventHub hub, UUID tenantId, String topic) {
        RecordingSink sink = new RecordingSink();
        hub.subscribe(tenantId, List.of(topic), sink);
        sink.awaitEvent(EventHub.READY_EVENT);
        return sink;
    }

    private static TopicSnapshotProvider provider(String topic, Supplier<Object> snapshot) {
        return new TopicSnapshotProvider() {
            @Override
            public String topic() {
                return topic;
            }

            @Override
            public Object snapshot() {
                return snapshot.get();
            }
        };
    }

    /** Drives real transaction synchronization (afterCommit, afterCompletion) without a resource. */
    static final class NoOpTransactionManager extends AbstractPlatformTransactionManager {

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
