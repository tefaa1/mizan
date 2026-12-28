package app.mizan.platform.events;

import app.mizan.platform.ids.Ids;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One client stream. Publishers only enqueue (never block on a slow client); a dedicated virtual thread drains the
 * queue into the {@link EventSink}, sends the heartbeat, and is the only thread that touches the sink, so events reach
 * the client in publish order. The stream closes when the client goes away, when it times out (at the latest when its
 * session expires), when its session ends (sign-out, persona switch, deleted sandbox), when the hub stops or when the
 * client falls more than {@code queueCapacity} events behind (it then reconnects and gets a fresh snapshot).
 */
public final class Subscription {

    private static final Logger log = LoggerFactory.getLogger(Subscription.class);
    private static final Object CLOSE = new Object();

    record OutboundEvent(String name, String data) {
    }

    private final UUID id = Ids.newId();
    private final UUID tenantId;
    private final UUID userId;
    private final Set<String> topics;
    private final EventSink sink;
    private final Duration heartbeatInterval;
    private final BlockingQueue<Object> queue;
    private final Consumer<Subscription> onClose;
    private final boolean hasDeadline;
    private final long deadlineNanos;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile List<OutboundEvent> initialEvents = List.of();

    /**
     * @param userId   the signed-in user of a client stream; {@code null} for a server-side subscription
     * @param lifetime the stream ends this long after it was opened; {@code null} for no limit
     */
    Subscription(UUID tenantId, UUID userId, Set<String> topics, EventSink sink, Duration heartbeatInterval,
            int queueCapacity, Duration lifetime, Consumer<Subscription> onClose) {
        this.tenantId = tenantId;
        this.userId = userId;
        this.topics = Set.copyOf(topics);
        this.sink = sink;
        this.heartbeatInterval = heartbeatInterval;
        this.queue = new ArrayBlockingQueue<>(queueCapacity);
        this.onClose = onClose;
        this.hasDeadline = lifetime != null;
        this.deadlineNanos = lifetime == null ? 0 : System.nanoTime() + lifetime.toNanos();
    }

    public UUID id() {
        return id;
    }

    public UUID tenantId() {
        return tenantId;
    }

    /** The user of a client stream; {@code null} for a server-side subscription. */
    public UUID userId() {
        return userId;
    }

    public Set<String> topics() {
        return topics;
    }

    public boolean isOpen() {
        return !closed.get();
    }

    /** Closes the stream; idempotent and safe from any thread. */
    public void close() {
        if (closed.compareAndSet(false, true)) {
            onClose.accept(this);
            do {
                queue.clear();
            } while (!queue.offer(CLOSE));
        }
    }

    boolean accepts(String topic) {
        return topics.contains(topic);
    }

    /** Events sent before any queued event: the snapshots and the {@code ready} marker. */
    void setInitialEvents(List<OutboundEvent> events) {
        this.initialEvents = List.copyOf(events);
    }

    /** Non-blocking; returns false if the subscription is closed or had to be closed because it overflowed. */
    boolean offer(OutboundEvent event) {
        if (closed.get()) {
            return false;
        }
        if (!queue.offer(event)) {
            log.warn("Closing event stream {} of tenant {}: client is more than {} events behind", id, tenantId,
                    queue.size());
            close();
            return false;
        }
        return true;
    }

    /** The sender loop; runs on the subscription's own virtual thread until the stream ends. */
    void drain() {
        long heartbeatNanos = heartbeatInterval.toNanos();
        long nextHeartbeat = System.nanoTime() + heartbeatNanos;
        boolean clientGone = false;
        try {
            for (OutboundEvent event : initialEvents) {
                sink.send(event.name(), event.data());
            }
            while (!closed.get()) {
                long now = System.nanoTime();
                if (hasDeadline && now - deadlineNanos >= 0) {
                    // the session behind the stream expired (or the stream reached its maximum age): the client
                    // reconnects, with a fresh session if it still has one
                    break;
                }
                long waitNanos = nextHeartbeat - now;
                if (hasDeadline) {
                    waitNanos = Math.min(waitNanos, deadlineNanos - now);
                }
                Object item = waitNanos > 0 ? queue.poll(waitNanos, TimeUnit.NANOSECONDS) : null;
                if (item == CLOSE || closed.get()) {
                    break;
                }
                if (item instanceof OutboundEvent event) {
                    sink.send(event.name(), event.data());
                }
                if (System.nanoTime() - nextHeartbeat >= 0) {
                    sink.sendComment("keepalive");
                    nextHeartbeat = System.nanoTime() + heartbeatNanos;
                }
            }
        } catch (IOException | RuntimeException e) {
            // The client disconnected or the container already completed the response.
            clientGone = true;
            log.debug("Event stream {} ended: {}", id, e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            close();
            if (!clientGone) {
                sink.complete();
            }
        }
    }
}
