package app.mizan.platform.security;

import app.mizan.platform.tenancy.TenantContext;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Makes the stateless session tokens revocable. A token carries the {@code app_user.session_version} it was issued with
 * ({@link SessionUser#sessionVersion()}); it is honoured only while its user exists, is active and still has that
 * version. Signing out and switching persona bump the version, so every copy of the old token stops working at once.
 * User administration must call {@link #revoke} as well when it deactivates a user or changes their roles: the
 * permissions inside a token are fixed when it is issued.
 *
 * <p>Successful checks are cached per user for {@code app.security.session-check-interval}. A revocation through this
 * class applies immediately on this instance (it evicts the entry); other instances notice within the interval.
 */
public class SessionVersions {

    private static final int CACHE_SWEEP_THRESHOLD = 10_000;

    private record Current(int version, long checkedAtNanos) {
    }

    private final JdbcClient jdbc;
    private final TransactionOperations readOnlyTransaction;
    private final long cacheNanos;
    private final ConcurrentMap<UUID, Current> cache = new ConcurrentHashMap<>();

    SessionVersions(JdbcClient jdbc, TransactionOperations readOnlyTransaction, Duration cacheFor) {
        this.jdbc = jdbc;
        this.readOnlyTransaction = readOnlyTransaction;
        this.cacheNanos = cacheFor.toNanos();
    }

    /** True while the session's user exists, is active and has not revoked the session's version. */
    public boolean isCurrent(SessionUser session) {
        long now = System.nanoTime();
        Current cached = cache.get(session.userId());
        if (cached != null && now - cached.checkedAtNanos() < cacheNanos) {
            return cached.version() == session.sessionVersion();
        }
        Optional<Integer> version = load(session.tenantId(), session.userId());
        if (version.isEmpty()) {
            cache.remove(session.userId());
            return false;
        }
        if (cache.size() >= CACHE_SWEEP_THRESHOLD) {
            cache.values().removeIf(entry -> now - entry.checkedAtNanos() >= cacheNanos);
        }
        cache.put(session.userId(), new Current(version.get(), now));
        return version.get() == session.sessionVersion();
    }

    /**
     * Revokes every session of the user issued so far. Joins the caller's transaction, which must be bound to the
     * user's tenant (row-level security); the cached check is dropped now and again when that transaction ends.
     *
     * @return false when the user does not exist in the bound tenant (so it has no valid session either)
     */
    public boolean revoke(UUID userId) {
        int updated = jdbc.sql("update app_user set session_version = session_version + 1 where id = :id")
                .param("id", userId)
                .update();
        cache.remove(userId);
        if (updated == 0) {
            return false;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    cache.remove(userId);
                }
            });
        }
        return true;
    }

    /** The user's current version; empty when the user is missing or inactive. */
    private Optional<Integer> load(UUID tenantId, UUID userId) {
        try {
            return TenantContext.callAs(tenantId, () -> readOnlyTransaction.execute(status -> jdbc
                    .sql("select session_version from app_user where id = :id and active")
                    .param("id", userId)
                    .query(Integer.class)
                    .optional()));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
