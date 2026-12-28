package app.mizan.platform.demo;

import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.security.TenantActivityTracker;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Deletes sandbox tenants through the pool worker's connection ({@link SandboxCloner}, role {@code mizan_cloner}):
 * the application role can neither copy nor delete tenants (V6). New sandboxes come only from the warm pool
 * ({@link SandboxPool}).
 */
@Component
@ConditionalOnDemoMode
class Sandboxes {

    private static final Logger log = LoggerFactory.getLogger(Sandboxes.class);

    private final SandboxCloner cloner;
    private final TenantActivityTracker activity;
    private final EventHub events;

    Sandboxes(SandboxCloner cloner, TenantActivityTracker activity, EventHub events) {
        this.cloner = cloner;
        this.activity = activity;
        this.events = events;
    }

    /**
     * Deletes a sandbox and everything it owns (cascade). Missing tenants are ignored; SEED and REAL ones refused. Its
     * sessions die with it (the security filter rejects sessions of missing tenants) and its event streams are ended.
     */
    void delete(UUID sandboxId) {
        cloner.delete(sandboxId);
        activity.forget(sandboxId);
        events.closeTenant(sandboxId);
    }

    /** {@link #delete} that logs instead of throwing; the pool worker and the purge retry whatever is left behind. */
    boolean deleteQuietly(UUID sandboxId) {
        try {
            delete(sandboxId);
            return true;
        } catch (DataAccessException e) {
            log.warn("Could not delete sandbox {}; the purge will retry", sandboxId, e);
            return false;
        }
    }

    /**
     * Deletes the document blobs only deleted sandboxes used (blobs are shared by content across tenants, so deleting
     * a tenant cannot delete them); logs instead of throwing and returns how many went.
     */
    int purgeOrphanBlobsQuietly(Duration olderThan) {
        try {
            return cloner.purgeOrphanBlobs(olderThan);
        } catch (DataAccessException e) {
            log.warn("Could not purge orphan document blobs; the purge will retry", e);
            return 0;
        }
    }
}
