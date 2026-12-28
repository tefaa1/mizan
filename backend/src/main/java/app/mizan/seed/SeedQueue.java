package app.mizan.seed;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Waits for the SEED tenant's jobs ({@code work_item}, the platform's cross-tenant queue) to drain: the background job
 * runner executes them exactly as it does for any tenant, the seed builder only watches. A job that ends DEAD fails the
 * build at once (with its type and error), because a dead job would leave the template half processed.
 */
@Component
class SeedQueue {

    private final JdbcClient jdbc;
    private final Duration timeout;
    private volatile Instant since = Instant.EPOCH;
    private volatile int drains;
    private volatile UUID tenant = SeedIds.TENANT;

    SeedQueue(JdbcClient jdbc, @Value("${app.seed.drain-timeout:15m}") Duration timeout) {
        this.jdbc = jdbc;
        this.timeout = timeout;
    }

    /** Only jobs created from this instant on count as DEAD failures (a rebuild ignores older dead jobs). */
    void since(Instant instant) {
        this.since = instant;
    }

    /** The tenant being built (the month-end clone after the going-live seed). */
    void tenant(UUID tenantId) {
        this.tenant = tenantId;
    }

    int drains() {
        return drains;
    }

    /** True when the SEED tenant has no READY or RUNNING job. */
    boolean isDrained() {
        return pending() == 0;
    }

    /** Blocks until the SEED tenant has no READY or RUNNING job; throws on a DEAD job or after the timeout. */
    void drain() {
        drains++;
        long deadline = System.nanoTime() + timeout.toNanos();
        long sleep = 5;
        while (true) {
            requireNoDeadJobs();
            if (pending() == 0) {
                return;
            }
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("The seed's job queue did not drain within " + timeout + ": "
                        + jdbc.sql("""
                                select string_agg(type || ' ' || status || coalesce(' ' || last_error, ''), '; ')
                                from (select * from work_item where tenant_id = :t and status in ('READY', 'RUNNING')
                                      limit 10) w
                                """).param("t", tenant).query(String.class).optional().orElse(""));
            }
            try {
                Thread.sleep(sleep);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while the seed's queue drained", e);
            }
            sleep = Math.min(100, sleep * 2);
        }
    }

    void requireNoDeadJobs() {
        List<String> dead = jdbc.sql("""
                        select type || ': ' || coalesce(last_error, '?') from work_item
                        where tenant_id = :t and status = 'DEAD' and created_at >= :since
                        order by created_at limit 5
                        """).param("t", tenant).param("since", Timestamp.from(since))
                .query(String.class).list();
        if (!dead.isEmpty()) {
            throw new IllegalStateException("A seed job is DEAD: " + String.join(" | ", dead));
        }
    }

    private long pending() {
        return jdbc.sql("""
                        select count(*) from work_item where tenant_id = :t and status in ('READY', 'RUNNING')
                        """).param("t", tenant).query(Long.class).single();
    }
}
