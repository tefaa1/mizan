package app.mizan.platform.demo;

import app.mizan.platform.security.ConditionalOnDemoMode;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Keeps the number of sandboxes bounded: deletes sandboxes idle for longer than {@code app.demo.sandbox.idle-ttl}
 * (default 24 h) and, beyond {@code app.demo.sandbox.max-count} (default 20, warm ones included), the least recently
 * active claimed ones. WARM sandboxes are never purged here (the pool owns them). Runs on a schedule and after every
 * pool run. Idle time is measured with database time against {@code tenant.last_active_at}, which the security filter
 * refreshes while a sandbox is in use. Deletes through the pool worker's role ({@link Sandboxes}), which also removes
 * the document blobs no remaining document references (blobs are shared by content, so a tenant delete leaves them).
 */
@Component
@ConditionalOnDemoMode
class SandboxReaper {

    private static final Logger log = LoggerFactory.getLogger(SandboxReaper.class);

    private final JdbcClient jdbc;
    private final Sandboxes sandboxes;
    private final SandboxRateLimiter rateLimiter;
    private final DemoProperties properties;

    SandboxReaper(JdbcClient jdbc, Sandboxes sandboxes, SandboxRateLimiter rateLimiter, DemoProperties properties) {
        this.jdbc = jdbc;
        this.sandboxes = sandboxes;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
    }

    @Scheduled(initialDelayString = "${app.demo.purge.initial-delay:1m}", fixedDelayString = "${app.demo.purge.interval:10m}")
    void purgeOnSchedule() {
        if (!properties.purge().enabled()) {
            return;
        }
        try {
            purge();
        } catch (RuntimeException e) {
            log.warn("Sandbox purge failed; it will run again on schedule", e);
        }
    }

    /**
     * One purge pass: idle sandboxes, the cap, then the document blobs only deleted sandboxes used (older than
     * {@code app.demo.purge.blob-grace}); returns the number of sandboxes deleted.
     */
    int purge() {
        int deleted = deleteIdle(properties.sandbox().idleTtl()) + enforceCap();
        int blobs = sandboxes.purgeOrphanBlobsQuietly(properties.purge().blobGrace());
        rateLimiter.evictRefilled();
        if (deleted > 0 || blobs > 0) {
            log.info("Sandbox purge deleted {} sandbox(es) and {} orphan document blob(s)", deleted, blobs);
        }
        return deleted;
    }

    /** Deletes every claimed or retired sandbox whose last activity is older than {@code idleFor}. */
    int deleteIdle(Duration idleFor) {
        List<UUID> idle = jdbc.sql("""
                        select id from tenant
                        where kind = 'SANDBOX' and pool_state is distinct from 'WARM'
                          and last_active_at < now() - make_interval(secs => :seconds)
                        order by last_active_at
                        """)
                .param("seconds", idleFor.toSeconds())
                .query(UUID.class)
                .list();
        return deleteAll(idle);
    }

    int enforceCap() {
        return enforceCap(properties.sandbox().maxCount(), properties.sandbox().capSparesActiveFor());
    }

    int enforceCap(int maxSandboxes) {
        return enforceCap(maxSandboxes, properties.sandbox().capSparesActiveFor());
    }

    /**
     * Keeps at most {@code maxSandboxes} sandboxes: WARM ones count but stay; of the others, retired ones go first,
     * then the least recently active. A claimed sandbox active within {@code sparesActiveFor} is never deleted here
     * (fix SEC-8): a visitor using the demo keeps it even when someone else's new sandboxes pass the cap; the cap is
     * then exceeded until it goes idle, and the per-client limits bound how far.
     */
    int enforceCap(int maxSandboxes, Duration sparesActiveFor) {
        List<UUID> surplus = jdbc.sql("""
                        with ranked as (
                            select id, pool_state, last_active_at,
                                   row_number() over (order by (pool_state = 'RETIRED') is not true desc,
                                                               last_active_at desc, created_at desc, id desc) as n
                            from tenant
                            where kind = 'SANDBOX' and pool_state is distinct from 'WARM')
                        select id from ranked
                        where n > greatest(0, :max - (select count(*) from tenant
                                                          where kind = 'SANDBOX' and pool_state = 'WARM'))
                          and (pool_state = 'RETIRED'
                               or last_active_at < now() - make_interval(secs => :spareSeconds))
                        order by n
                        """)
                .param("max", Math.max(0, maxSandboxes))
                .param("spareSeconds", Math.max(0, sparesActiveFor.toSeconds()))
                .query(UUID.class)
                .list();
        return deleteAll(surplus);
    }

    private int deleteAll(List<UUID> sandboxIds) {
        int deleted = 0;
        for (UUID sandboxId : sandboxIds) {
            if (sandboxes.deleteQuietly(sandboxId)) {
                deleted++;
            }
        }
        return deleted;
    }
}
