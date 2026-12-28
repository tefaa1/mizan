package app.mizan.platform.web;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code idempotency_key} rows, each change in a transaction of its own (committed before the handler runs, so a
 * concurrent duplicate sees the reservation). Row-level security confines it to the bound tenant.
 */
class IdempotencyStore {

    /** A stored key: {@code status} and {@code response} are null while the first request is still running. */
    record Entry(String fingerprint, Integer status, String response, Instant createdAt) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate newTransaction;

    IdempotencyStore(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Reserves the key for a request with this fingerprint; false when the key exists already. */
    boolean reserve(UUID tenantId, String scope, String key, String fingerprint) {
        return reserve(tenantId, scope, key, fingerprint, null);
    }

    /** As above; {@code userId} is the requesting user (the portal fence admits a portal user's own keys only). */
    boolean reserve(UUID tenantId, String scope, String key, String fingerprint, UUID userId) {
        Integer inserted = newTransaction.execute(status -> jdbc.sql("""
                        insert into idempotency_key (tenant_id, scope, key, fingerprint, user_id)
                        values (:tenantId, :scope, :key, :fingerprint, :userId)
                        on conflict (tenant_id, scope, key) do nothing
                        """)
                .param("tenantId", tenantId)
                .param("scope", scope)
                .param("key", key)
                .param("fingerprint", fingerprint)
                .param("userId", userId)
                .update());
        return inserted != null && inserted == 1;
    }

    Optional<Entry> find(UUID tenantId, String scope, String key) {
        return newTransaction.execute(status -> jdbc.sql("""
                        select fingerprint, response_status, response_body::text as response_body, created_at
                        from idempotency_key
                        where tenant_id = :tenantId and scope = :scope and key = :key
                        """)
                .param("tenantId", tenantId)
                .param("scope", scope)
                .param("key", key)
                .query((rs, n) -> {
                    int responseStatus = rs.getInt("response_status");
                    Integer statusValue = rs.wasNull() ? null : responseStatus;
                    return new Entry(rs.getString("fingerprint"), statusValue, rs.getString("response_body"),
                            rs.getObject("created_at", OffsetDateTime.class).toInstant());
                })
                .optional());
    }

    /** Stores the response of the request that reserved the key. */
    void complete(UUID tenantId, String scope, String key, String fingerprint, int responseStatus, String response) {
        newTransaction.executeWithoutResult(status -> jdbc.sql("""
                        update idempotency_key
                        set response_status = :responseStatus, response_body = cast(:response as jsonb)
                        where tenant_id = :tenantId and scope = :scope and key = :key and fingerprint = :fingerprint
                          and response_status is null
                        """)
                .param("responseStatus", responseStatus)
                .param("response", response)
                .param("tenantId", tenantId)
                .param("scope", scope)
                .param("key", key)
                .param("fingerprint", fingerprint)
                .update());
    }

    /** Drops a reservation without a response (the request failed, or it was abandoned), so the key can be retried. */
    void release(UUID tenantId, String scope, String key, String fingerprint) {
        newTransaction.executeWithoutResult(status -> jdbc.sql("""
                        delete from idempotency_key
                        where tenant_id = :tenantId and scope = :scope and key = :key and fingerprint = :fingerprint
                          and response_status is null
                        """)
                .param("tenantId", tenantId)
                .param("scope", scope)
                .param("key", key)
                .param("fingerprint", fingerprint)
                .update());
    }

    /** Deletes the stored responses of every tenant older than {@code retention}; runs without a tenant. */
    int purge(Duration retention) {
        Integer purged = jdbc.sql("select platform_purge_idempotency_keys(make_interval(secs => :seconds))")
                .param("seconds", (double) retention.toSeconds())
                .query(Integer.class)
                .single();
        return purged == null ? 0 : purged;
    }
}
