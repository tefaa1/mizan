package app.mizan.platform.security;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Keeps {@code tenant.last_active_at} fresh while a tenant is in use, writing at most once per interval per tenant (the
 * sandbox purge reads it). The write doubles as an existence check: a session whose tenant has been deleted (a reset or
 * purged sandbox) is reported so the caller can end it.
 */
public class TenantActivityTracker {

    private static final Logger log = LoggerFactory.getLogger(TenantActivityTracker.class);

    private final JdbcClient jdbc;
    private final Duration interval;
    private final InstantSource clock;
    private final Map<UUID, Instant> lastWrite = new ConcurrentHashMap<>();

    TenantActivityTracker(JdbcClient jdbc, Duration interval, InstantSource clock) {
        this.jdbc = jdbc;
        this.interval = interval;
        this.clock = clock;
    }

    /**
     * Records activity for the tenant.
     *
     * @return false when the tenant no longer exists; true otherwise (also when the write itself failed: activity is
     *         best effort, row-level security still isolates the data)
     */
    public boolean touch(UUID tenantId) {
        Instant now = clock.instant();
        Instant previous = lastWrite.get(tenantId);
        if (previous != null && previous.plus(interval).isAfter(now)) {
            return true;
        }
        try {
            // the app role cannot write the tenant table itself (V3): this SECURITY DEFINER function stamps "now" and
            // says whether the tenant exists; it runs outside any transaction
            Boolean exists = jdbc.sql("select platform_touch_tenant(:id)")
                    .param("id", tenantId)
                    .query(Boolean.class)
                    .single();
            if (!Boolean.TRUE.equals(exists)) {
                lastWrite.remove(tenantId);
                return false;
            }
            lastWrite.put(tenantId, now);
            return true;
        } catch (DataAccessException e) {
            log.warn("Could not record activity for tenant {}", tenantId, e);
            return true;
        }
    }

    /** Called after a tenant is deleted, so its remaining sessions are rejected on their next request. */
    public void forget(UUID tenantId) {
        lastWrite.remove(tenantId);
    }
}
