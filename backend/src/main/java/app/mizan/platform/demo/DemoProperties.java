package app.mizan.platform.demo;

import java.time.Duration;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Demo settings ({@code app.demo.*}); all have defaults except the pool worker's database password.
 *
 * @param seedTenantId the SEED tenant every sandbox is cloned from (V2__platform_seed.sql)
 * @param sandbox      sandbox lifecycle limits
 * @param purge        the scheduled sandbox purge
 * @param pool         the warm pool of pre-cloned sandboxes
 * @param cloner       the pool worker's database connection ({@code mizan_cloner})
 */
@ConfigurationProperties("app.demo")
public record DemoProperties(
        @DefaultValue("00000000-0000-0000-0000-000000000001") UUID seedTenantId,
        @DefaultValue Sandbox sandbox,
        @DefaultValue Purge purge,
        @DefaultValue Pool pool,
        @DefaultValue Cloner cloner) {

    /**
     * @param idleTtl                sandboxes unused for longer than this are deleted
     * @param maxCount               at most this many sandboxes are kept, warm ones included; beyond it the least
     *                               recently active claimed ones go first
     * @param maxNewPerClientPerHour new sandboxes (logins without a session, resets) one client IP may take per hour
     * @param maxLivePerClient       live sandboxes one client IP may hold; claiming one more retires its oldest
     * @param capSparesActiveFor     the cap never deletes a claimed sandbox active more recently than this, so one
     *                               client creating sandboxes cannot evict visitors who are using theirs (the cap may
     *                               then be exceeded until they go idle)
     */
    public record Sandbox(
            @DefaultValue("24h") Duration idleTtl,
            @DefaultValue("20") int maxCount,
            @DefaultValue("10") int maxNewPerClientPerHour,
            @DefaultValue("4") int maxLivePerClient,
            @DefaultValue("15m") Duration capSparesActiveFor) {
    }

    /**
     * @param enabled      run the purge on a schedule
     * @param initialDelay delay before the first run after startup
     * @param interval     pause between two runs
     * @param blobGrace    document blobs no document references are deleted once last stored longer ago than this
     *                     (at least ten minutes, V6 {@code platform_purge_orphan_blobs})
     */
    public record Purge(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("1m") Duration initialDelay,
            @DefaultValue("10m") Duration interval,
            @DefaultValue("1h") Duration blobGrace) {
    }

    /**
     * @param enabled      keep sandboxes warm in the background (job {@code platform.sandbox-pool} on a schedule);
     *                     when off, or when the job runner is off, a login that finds the pool empty asks for one
     *                     sandbox on the pool worker's own thread
     * @param warmSize     how many WARM sandboxes the pool keeps ready
     * @param interval     pause between two scheduled pool runs
     * @param claimTimeout how long a login waits for a warm sandbox before answering 503 {@code demo_warming_up}
     */
    public record Pool(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("3") int warmSize,
            @DefaultValue("15s") Duration interval,
            @DefaultValue("5s") Duration claimTimeout) {

        public Pool {
            if (warmSize < 1) {
                throw new IllegalArgumentException("app.demo.pool.warm-size must be >= 1");
            }
        }
    }

    /**
     * The connection of the pool worker, the only role that may clone or delete tenants (V6). Never used by request
     * threads' own database work.
     *
     * @param url      JDBC URL; defaults to the API's
     * @param username {@code mizan_cloner}
     * @param password from {@code MIZAN_CLONER_DB_PASSWORD}; the default in application.yaml is a dev-only placeholder
     */
    public record Cloner(String url, @DefaultValue("mizan_cloner") String username, String password) {
    }
}
