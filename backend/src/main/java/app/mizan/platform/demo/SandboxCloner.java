package app.mizan.platform.demo;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The sandbox pool worker's own connection, as {@code mizan_cloner}: the only role with EXECUTE on
 * {@code platform_clone_tenant}, {@code platform_pool_add_sandbox} and {@code platform_delete_tenant}, and with no
 * access to any tenant's business rows. Every call is a single autocommitted statement. A private pool of at most three
 * connections (one holds the pool's advisory lock during a pass), opened on first use (the role gets its LOGIN from
 * migration V6, which may run after this bean is made); deliberately not a {@code DataSource} bean, so nothing else can
 * pick it up by type.
 */
class SandboxCloner implements DisposableBean {

    /** The advisory lock key of pool passes (SPEC 2.10: one pool runner at a time, across instances). */
    static final String LOCK_KEY_SQL = "hashtextextended('platform.sandbox-pool', 0)";

    private static final Logger log = LoggerFactory.getLogger(SandboxCloner.class);

    private final HikariDataSource dataSource;
    private final JdbcClient jdbc;

    SandboxCloner(DemoProperties.Cloner properties, String defaultUrl) {
        HikariDataSource pool = new HikariDataSource();
        pool.setPoolName("mizan-cloner");
        pool.setJdbcUrl(properties.url() == null || properties.url().isBlank() ? defaultUrl : properties.url());
        pool.setUsername(properties.username());
        pool.setPassword(properties.password());
        pool.setMaximumPoolSize(3);
        pool.setMinimumIdle(0);
        pool.setAutoCommit(true);
        pool.setInitializationFailTimeout(-1);
        this.dataSource = pool;
        this.jdbc = JdbcClient.create(pool);
    }

    /**
     * Runs a pool pass while holding the pool's session-level advisory lock on a connection of its own, so only one
     * runner works at a time (another instance, or another application context on the same database in tests). Waits
     * up to a minute for a running pass to end.
     */
    <T> T underPoolLock(Supplier<T> pass) {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("set lock_timeout = '60s'");
            statement.execute("select pg_advisory_lock(" + LOCK_KEY_SQL + ")");
            try {
                return pass.get();
            } finally {
                try {
                    statement.execute("select pg_advisory_unlock(" + LOCK_KEY_SQL + ")");
                    statement.execute("reset lock_timeout");
                } catch (SQLException e) {
                    // the lock is session-level: closing the broken connection releases it
                    log.warn("Could not release the sandbox pool lock cleanly", e);
                    connection.abort(Runnable::run);
                }
            }
        } catch (SQLException e) {
            throw new DataAccessResourceFailureException("Could not take the sandbox pool lock", e);
        }
    }

    /** Clones the seed into the new WARM sandbox {@code target} (V6 {@code platform_pool_add_sandbox}). */
    void addWarmSandbox(UUID seedId, UUID target, String name) {
        jdbc.sql("select platform_pool_add_sandbox(:seed, :target, :name)")
                .param("seed", seedId)
                .param("target", target)
                .param("name", name)
                .query((RowCallbackHandler) row -> {
                });
        refreshStatistics();
    }

    /** Clones {@code seedId} into {@code target} without putting it into the pool (the seed builder's month-end tenant). */
    void cloneTenant(UUID seedId, UUID target, String name) {
        jdbc.sql("select platform_clone_tenant(:seed, :target, :name)")
                .param("seed", seedId)
                .param("target", target)
                .param("name", name)
                .query((RowCallbackHandler) row -> {
                });
        refreshStatistics();
    }

    /** The planner has never seen the new tenant's rows (V164): without this its first reports run for minutes. */
    private void refreshStatistics() {
        jdbc.sql("select platform_refresh_clone_statistics()").query((RowCallbackHandler) row -> {
        });
    }

    /** Freezes a built sandbox as the SEED tenant of a scenario (V164 {@code platform_promote_to_seed}). */
    void promoteToSeed(UUID target, String scenario) {
        jdbc.sql("select platform_promote_to_seed(:target, :scenario)")
                .param("target", target)
                .param("scenario", scenario)
                .query((RowCallbackHandler) row -> {
                });
    }

    /** Retires every WARM sandbox not being claimed right now (V6 {@code platform_pool_retire_warm}). */
    List<UUID> retireWarm() {
        return jdbc.sql("select platform_pool_retire_warm()")
                .query(UUID.class)
                .list();
    }

    /** Deletes a sandbox and everything it owns; missing tenants are ignored, others than SANDBOX refused (V1). */
    void delete(UUID sandboxId) {
        jdbc.sql("select platform_delete_tenant(:id)")
                .param("id", sandboxId)
                .query((RowCallbackHandler) row -> {
                });
    }

    /**
     * Deletes the document blobs no document references any more (left behind by deleted sandboxes) if last stored
     * more than {@code olderThan} ago (V6 {@code platform_purge_orphan_blobs}, at least ten minutes); returns how many.
     */
    int purgeOrphanBlobs(Duration olderThan) {
        Integer purged = jdbc.sql("select platform_purge_orphan_blobs(make_interval(secs => :seconds))")
                .param("seconds", olderThan.toSeconds())
                .query(Integer.class)
                .single();
        return purged == null ? 0 : purged;
    }

    /** Sandbox ids in a pool state ({@code WARM}, {@code CLAIMED}, {@code RETIRED}), oldest first. */
    List<UUID> sandboxes(String poolState) {
        return jdbc.sql("""
                        select id from tenant where kind = 'SANDBOX' and pool_state = :state order by created_at, id
                        """)
                .param("state", poolState)
                .query(UUID.class)
                .list();
    }

    @Override
    public void destroy() {
        dataSource.close();
    }
}
