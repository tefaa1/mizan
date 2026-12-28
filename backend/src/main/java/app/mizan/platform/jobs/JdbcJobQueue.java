package app.mizan.platform.jobs;

import app.mizan.platform.tenancy.TenantContext;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.Assert;
import tools.jackson.databind.json.JsonMapper;

/** {@link JobQueue} on {@link JobStore}; wakes the local runner after commit when a job is due now. */
class JdbcJobQueue implements JobQueue {

    private final JobStore store;
    private final JsonMapper json;
    private final Runnable dueJobSignal;

    JdbcJobQueue(JobStore store, JsonMapper json, Runnable dueJobSignal) {
        this.store = store;
        this.json = json;
        this.dueJobSignal = dueJobSignal;
    }

    @Override
    public UUID enqueue(String type, Object payload, Instant runAt, int maxAttempts) {
        Assert.hasText(type, "type is required");
        Assert.isTrue(maxAttempts >= 1, "maxAttempts must be >= 1");
        UUID jobId = store.insert(TenantContext.current().orElse(null), type, payloadJson(payload), runAt, maxAttempts);
        if (runAt == null || !runAt.isAfter(Instant.now())) {
            signalAfterCommit();
        }
        return jobId;
    }

    @Override
    public Optional<UUID> enqueueOnce(String type, String dedupeKey, Object payload) {
        Assert.hasText(type, "type is required");
        Assert.hasText(dedupeKey, "dedupeKey is required");
        UUID tenantId = TenantContext.current().orElse(null);
        Optional<UUID> jobId = store.insertOnce(tenantId, type, scopedDedupeKey(tenantId, dedupeKey),
                payloadJson(payload), DEFAULT_MAX_ATTEMPTS);
        jobId.ifPresent(id -> signalAfterCommit());
        return jobId;
    }

    @Override
    public boolean hasPending(String type, String dedupeKeyPrefix) {
        return store.hasPending(type, scopedDedupeKey(TenantContext.current().orElse(null), dedupeKeyPrefix));
    }

    /**
     * The stored key: the tenant (or {@code system}) and the caller's key. The unique index spans all tenants, so two
     * tenants' identical keys must not collide.
     */
    static String scopedDedupeKey(UUID tenantId, String dedupeKey) {
        return (tenantId == null ? "system" : tenantId.toString()) + "|" + dedupeKey;
    }

    private String payloadJson(Object payload) {
        return json.writeValueAsString(payload == null ? Map.of() : payload);
    }

    private void signalAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dueJobSignal.run();
                }
            });
        } else {
            dueJobSignal.run();
        }
    }
}
