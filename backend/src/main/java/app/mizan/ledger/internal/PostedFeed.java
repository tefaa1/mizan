package app.mizan.ledger.internal;

import app.mizan.ledger.LedgerTopic;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.tenancy.TenantContext;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Announces postings on {@link LedgerTopic} after their transaction commits, coalesced per entity: the first event goes
 * out at once, later ones are added up and sent when the pacing interval is over, so the last posting is always
 * announced.
 */
@Component
class PostedFeed {

    private static final Logger log = LoggerFactory.getLogger(PostedFeed.class);

    interface Publisher {
        void publish(UUID tenantId, LedgerTopic.Posted event);
    }

    private record Key(UUID tenantId, UUID entityId) {
    }

    private static final class State {
        private int pending;
        private boolean waiting;
    }

    private final Publisher publisher;
    private final Duration pacing;
    private final Map<Key, State> states = new ConcurrentHashMap<>();

    @Autowired
    PostedFeed(EventHub hub, @Value("${app.demo.sse-pacing-ms:1000}") long pacingMs) {
        this((tenant, event) -> TenantContext.runAs(tenant,
                () -> hub.publish(LedgerTopic.NAME, LedgerTopic.POSTED, event)), Duration.ofMillis(pacingMs));
    }

    PostedFeed(Publisher publisher, Duration pacing) {
        this.publisher = publisher;
        this.pacing = pacing;
    }

    /** Announces after commit when a transaction is active, else at once. */
    void posted(UUID tenantId, UUID entityId, int journals) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            add(new Key(tenantId, entityId), journals);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                add(new Key(tenantId, entityId), journals);
            }
        });
    }

    /** The first event of an interval starts a virtual thread that publishes now and again after each busy interval. */
    private void add(Key key, int journals) {
        State state = states.computeIfAbsent(key, k -> new State());
        synchronized (state) {
            state.pending += journals;
            if (state.waiting) {
                return;
            }
            state.waiting = true;
        }
        Thread.ofVirtual().name("ledger-posted-feed").start(() -> drain(key, state));
    }

    private void drain(Key key, State state) {
        while (true) {
            int journals;
            synchronized (state) {
                journals = state.pending;
                state.pending = 0;
                if (journals == 0) {
                    state.waiting = false;
                    return;
                }
            }
            try {
                publisher.publish(key.tenantId(), new LedgerTopic.Posted(key.entityId(), journals));
            } catch (RuntimeException e) {
                log.warn("Could not announce the postings of entity {}: {}", key.entityId(), e.toString());
            }
            try {
                Thread.sleep(pacing);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
