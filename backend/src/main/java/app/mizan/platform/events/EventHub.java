package app.mizan.platform.events;

import app.mizan.platform.events.Subscription.OutboundEvent;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import java.io.IOException;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tenant-scoped Server-Sent Events hub.
 *
 * <p>Browsers subscribe to declared topics ({@code GET /api/events?topics=a,b}, see {@link EventTopic}); modules call
 * {@link #publish(String, String, Object)}. An event reaches only the subscribers of the publishing tenant that asked
 * for the topic, and when published inside a transaction it is delivered only after that transaction commits (a
 * rolled-back change is never announced). The payload is serialized at publish time. On connect, each matching
 * {@link TopicSnapshotProvider} sends the current state first, then a {@code ready} event, then live events.
 *
 * <p>A browser stream belongs to the session that opened it ({@link Subscriber}): it carries only the declared topics
 * the session's permissions allow, it ends when the session token expires, and it is ended as soon as the session is
 * ({@link #closeUser} on sign-out and persona switch, {@link #closeTenant} when a sandbox is reset or deleted), so a
 * stream never outlives the session it was authorized for.
 */
public class EventHub implements SmartLifecycle {

    public static final int MAX_TOPICS = 20;
    public static final String READY_EVENT = "ready";

    private static final Logger log = LoggerFactory.getLogger(EventHub.class);
    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._:-]{0,63}");
    /** The servlet container's own timeout fires this long after the stream's deadline: a backstop only. */
    private static final Duration EMITTER_GRACE = Duration.ofSeconds(10);

    private final JsonMapper json;
    private final Supplier<List<TopicSnapshotProvider>> snapshotProviders;
    private final Supplier<List<EventTopic>> topicDeclarations;
    private final TransactionOperations snapshotTransaction;
    private final EventProperties properties;
    private final InstantSource clock;
    private final ConcurrentMap<UUID, Set<Subscription>> byTenant = new ConcurrentHashMap<>();
    private volatile Map<String, EventTopic> declaredTopics;
    private volatile boolean running;
    private volatile boolean stopped;

    /**
     * @param snapshotProviders   looked up lazily on every subscribe, so a provider may itself depend on services that
     *                            publish events without creating a bean cycle
     * @param topicDeclarations   the topics browsers may subscribe to; read once, on the first browser subscription
     * @param snapshotTransaction read-only transaction the snapshots are computed in
     * @param clock               real time, to end streams when their session expires
     */
    public EventHub(JsonMapper json, Supplier<List<TopicSnapshotProvider>> snapshotProviders,
            Supplier<List<EventTopic>> topicDeclarations, TransactionOperations snapshotTransaction,
            EventProperties properties, InstantSource clock) {
        this.json = json;
        this.snapshotProviders = snapshotProviders;
        this.topicDeclarations = topicDeclarations;
        this.snapshotTransaction = snapshotTransaction;
        this.properties = properties;
        this.clock = clock;
    }

    // --- publishing -------------------------------------------------------------------------------------------------

    /** Publishes to the subscribers of the current tenant; after commit when called inside a transaction. */
    public void publish(String topic, String eventName, Object payload) {
        publish(TenantContext.require(), topic, eventName, payload);
    }

    /** Publishes to the subscribers of {@code tenantId}; after commit when called inside a transaction. */
    public void publish(UUID tenantId, String topic, String eventName, Object payload) {
        requireName("topic", topic);
        requireName("event name", eventName);
        OutboundEvent event = new OutboundEvent(eventName, json.writeValueAsString(payload));
        afterCommit(() -> deliver(tenantId, topic, event));
    }

    private void deliver(UUID tenantId, String topic, OutboundEvent event) {
        Set<Subscription> subscriptions = byTenant.get(tenantId);
        if (subscriptions == null) {
            return;
        }
        for (Subscription subscription : subscriptions) {
            if (subscription.accepts(topic)) {
                subscription.offer(event);
            }
        }
    }

    // --- subscribing ------------------------------------------------------------------------------------------------

    /**
     * Opens the SSE stream of a signed-in browser ({@code GET /api/events}): only declared topics its permissions
     * allow, ending at the latest when its session expires.
     *
     * @throws DomainException 400 {@code invalid_topics} / {@code unknown_topic}, 403 {@code topic_forbidden}, 401
     *                         {@code session_expired}, 429 {@code too_many_streams}, 503 {@code shutting_down}
     */
    public SseEmitter subscribe(Subscriber subscriber, Collection<String> topics) {
        Set<String> topicSet = authorize(subscriber, validateTopics(topics));
        Duration lifetime = lifetime(subscriber);
        SseEmitter emitter = new SseEmitter(lifetime.plus(EMITTER_GRACE).toMillis());
        Subscription subscription = open(subscriber.tenantId(), subscriber.userId(), topicSet, lifetime,
                new SseEmitterSink(emitter, properties.clientRetry()));
        emitter.onCompletion(subscription::close);
        emitter.onTimeout(subscription::close);
        emitter.onError(error -> subscription.close());
        return emitter;
    }

    /** {@link #subscribe(Subscriber, Collection)} into any sink, with the same checks and lifetime. */
    public Subscription subscribe(Subscriber subscriber, Collection<String> topics, EventSink sink) {
        Set<String> topicSet = authorize(subscriber, validateTopics(topics));
        return open(subscriber.tenantId(), subscriber.userId(), topicSet, lifetime(subscriber), sink);
    }

    /**
     * Opens a server-side stream for {@code tenantId} into any sink: any well-formed topic, no session, open until the
     * caller closes the returned subscription (or the tenant's streams are closed).
     */
    public Subscription subscribe(UUID tenantId, Collection<String> topics, EventSink sink) {
        return open(tenantId, null, validateTopics(topics), null, sink);
    }

    private Subscription open(UUID tenantId, UUID userId, Set<String> topics, Duration lifetime, EventSink sink) {
        if (stopped) {
            throw new DomainException("shutting_down", "The server is restarting. Reconnect in a moment.",
                    HttpStatus.SERVICE_UNAVAILABLE);
        }
        Subscription subscription = new Subscription(tenantId, userId, topics, sink, properties.heartbeatInterval(),
                properties.queueCapacity(), lifetime, this::unregister);
        register(subscription);
        try {
            // Registered before the snapshot is read, and the sender sends the snapshot before anything queued
            // meanwhile: no event can fall between the snapshot and the live stream.
            List<OutboundEvent> initial = new ArrayList<>(snapshots(tenantId, topics));
            initial.add(new OutboundEvent(READY_EVENT,
                    json.writeValueAsString(Map.of("subscriptionId", subscription.id(), "topics", topics))));
            subscription.setInitialEvents(initial);
            Thread.ofVirtual().name("sse-" + subscription.id()).start(subscription::drain);
        } catch (RuntimeException e) {
            subscription.close();
            throw e;
        }
        return subscription;
    }

    /** Parses and validates a comma-separated topic list as sent by clients. */
    public static Set<String> parseTopics(String csv) {
        List<String> topics = new ArrayList<>();
        if (csv != null) {
            for (String topic : csv.split(",")) {
                if (!topic.isBlank()) {
                    topics.add(topic.strip());
                }
            }
        }
        return validateTopics(topics);
    }

    private static Set<String> validateTopics(Collection<String> topics) {
        Set<String> result = new LinkedHashSet<>(topics == null ? List.of() : topics);
        if (result.isEmpty() || result.size() > MAX_TOPICS) {
            throw DomainException.badRequest("invalid_topics",
                    "Subscribe to between 1 and " + MAX_TOPICS + " topics, e.g. ?topics=clock");
        }
        for (String topic : result) {
            if (topic == null || !NAME.matcher(topic).matches()) {
                throw DomainException.badRequest("invalid_topics",
                        "Invalid topic '" + topic + "': use lower-case letters, digits and . _ : -");
            }
        }
        return result;
    }

    /** Every requested topic must be declared, and the subscriber must hold the permission it requires. */
    private Set<String> authorize(Subscriber subscriber, Set<String> topics) {
        Map<String, EventTopic> declared = declaredTopics();
        for (String topic : topics) {
            EventTopic declaration = declared.get(topic);
            if (declaration == null) {
                throw DomainException.badRequest("unknown_topic", "There is no event topic '" + topic + "'.");
            }
            if (!declaration.permits(subscriber.permissions())) {
                throw new DomainException("topic_forbidden", "You do not have access to the events of '" + topic
                        + "'.", HttpStatus.FORBIDDEN);
            }
        }
        return topics;
    }

    private Map<String, EventTopic> declaredTopics() {
        Map<String, EventTopic> declared = declaredTopics;
        if (declared == null) {
            Map<String, EventTopic> byName = new HashMap<>();
            for (EventTopic topic : topicDeclarations.get()) {
                requireName("topic", topic.name());
                EventTopic previous = byName.putIfAbsent(topic.name(), topic);
                if (previous != null && !previous.equals(topic)) {
                    throw new IllegalStateException("Event topic '" + topic.name()
                            + "' is declared twice with different permissions: " + previous + ", " + topic);
                }
            }
            declared = Map.copyOf(byName);
            declaredTopics = declared;
        }
        return declared;
    }

    /** How long a browser stream may stay open: the configured maximum, cut short by the session's expiry. */
    private Duration lifetime(Subscriber subscriber) {
        Duration lifetime = properties.emitterTimeout();
        if (subscriber.expiresAt() != null) {
            Duration untilExpiry = Duration.between(clock.instant(), subscriber.expiresAt());
            if (!untilExpiry.isPositive()) {
                throw new DomainException("session_expired", "Your session has expired. Sign in again.",
                        HttpStatus.UNAUTHORIZED);
            }
            if (untilExpiry.compareTo(lifetime) < 0) {
                lifetime = untilExpiry;
            }
        }
        return lifetime;
    }

    private List<OutboundEvent> snapshots(UUID tenantId, Set<String> topics) {
        List<TopicSnapshotProvider> providers = snapshotProviders.get().stream()
                .filter(p -> topics.contains(p.topic()))
                .toList();
        if (providers.isEmpty()) {
            return List.of();
        }
        List<OutboundEvent> events = new ArrayList<>();
        TenantContext.runAs(tenantId, () -> snapshotTransaction.executeWithoutResult(status -> {
            for (TopicSnapshotProvider provider : providers) {
                try {
                    Object snapshot = provider.snapshot();
                    if (snapshot != null) {
                        events.add(new OutboundEvent(provider.eventName(), json.writeValueAsString(snapshot)));
                    }
                } catch (RuntimeException e) {
                    log.warn("Snapshot provider for topic {} failed; the subscriber starts without it",
                            provider.topic(), e);
                }
            }
        }));
        return events;
    }

    private void register(Subscription subscription) {
        byTenant.compute(subscription.tenantId(), (tenant, set) -> {
            Set<Subscription> subscriptions = set != null ? set : ConcurrentHashMap.newKeySet();
            if (subscriptions.size() >= properties.maxStreamsPerTenant()) {
                throw tooManyStreams("Too many open event streams for this workspace. Close a tab and retry.");
            }
            UUID userId = subscription.userId();
            if (userId != null && subscriptions.stream().filter(s -> userId.equals(s.userId())).count()
                    >= properties.maxStreamsPerUser()) {
                throw tooManyStreams("Too many open event streams for your account. Close a tab and retry.");
            }
            subscriptions.add(subscription);
            return subscriptions;
        });
    }

    private void unregister(Subscription subscription) {
        byTenant.computeIfPresent(subscription.tenantId(), (tenant, set) -> {
            set.remove(subscription);
            return set.isEmpty() ? null : set;
        });
    }

    private static DomainException tooManyStreams(String message) {
        return new DomainException("too_many_streams", message, HttpStatus.TOO_MANY_REQUESTS);
    }

    // --- ending streams with their session --------------------------------------------------------------------------

    /**
     * Ends the browser streams of {@code userId} in {@code tenantId}, because that user's sessions ended (sign-out,
     * persona switch). Inside a transaction this happens after commit, together with the revocation it follows.
     */
    public void closeUser(UUID tenantId, UUID userId) {
        afterCommit(() -> close(tenantId, subscription -> userId.equals(subscription.userId())));
    }

    /** Ends every stream of {@code tenantId} (its sandbox was reset or deleted); after commit inside a transaction. */
    public void closeTenant(UUID tenantId) {
        afterCommit(() -> close(tenantId, subscription -> true));
    }

    private void close(UUID tenantId, Predicate<Subscription> which) {
        Set<Subscription> subscriptions = byTenant.get(tenantId);
        if (subscriptions == null) {
            return;
        }
        int closed = 0;
        for (Subscription subscription : List.copyOf(subscriptions)) {
            if (which.test(subscription)) {
                subscription.close();
                closed++;
            }
        }
        if (closed > 0) {
            log.debug("Closed {} event stream(s) of tenant {}", closed, tenantId);
        }
    }

    /** Runs {@code action} after the current transaction commits (never on rollback), or now without one. */
    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    // --- introspection ----------------------------------------------------------------------------------------------

    public int subscriberCount() {
        return byTenant.values().stream().mapToInt(Set::size).sum();
    }

    public int subscriberCount(UUID tenantId) {
        Set<Subscription> subscriptions = byTenant.get(tenantId);
        return subscriptions == null ? 0 : subscriptions.size();
    }

    // --- lifecycle --------------------------------------------------------------------------------------------------

    @Override
    public void start() {
        stopped = false;
        running = true;
    }

    /** Ends every stream before the web server's graceful shutdown starts waiting for open requests. */
    @Override
    public void stop() {
        stopped = true;
        running = false;
        byTenant.values().forEach(set -> set.forEach(Subscription::close));
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private static void requireName(String what, String value) {
        if (value == null || !NAME.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid " + what + " '" + value + "'");
        }
    }

    /** Writes events to a Spring MVC {@link SseEmitter}; used only by the subscription's sender thread. */
    static final class SseEmitterSink implements EventSink {

        private final SseEmitter emitter;
        private final long retryMillis;
        private boolean first = true;

        SseEmitterSink(SseEmitter emitter, Duration retry) {
            this.emitter = emitter;
            this.retryMillis = retry.toMillis();
        }

        @Override
        public void send(String eventName, String data) throws IOException {
            SseEmitter.SseEventBuilder event = SseEmitter.event().name(eventName).data(data);
            if (first) {
                event.reconnectTime(retryMillis);
                first = false;
            }
            emitter.send(event);
        }

        @Override
        public void sendComment(String comment) throws IOException {
            emitter.send(SseEmitter.event().comment(comment));
        }

        @Override
        public void complete() {
            try {
                emitter.complete();
            } catch (RuntimeException ignored) {
                // Already completed by the container (timeout, disconnect).
            }
        }
    }
}
