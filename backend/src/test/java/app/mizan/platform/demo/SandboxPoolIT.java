package app.mizan.platform.demo;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.jobs.JobProperties;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.security.PlatformWebTest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The warm pool (SPEC 3.5): the pool worker keeps {@code warm-size} WARM clones of the seed, a login only claims one
 * (SKIP LOCKED: concurrent logins never share a sandbox), retired sandboxes are deleted by the worker, and a new
 * instance replaces the WARM clones made before it started.
 */
@PlatformWebTest
class SandboxPoolIT {

    @Autowired
    SandboxPool pool;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcClient appJdbc;

    @Autowired
    DemoProperties properties;

    private final JdbcClient superuser = TestcontainersConfiguration.ownerJdbc();

    @Test
    void theWorkerKeepsTheConfiguredNumberOfWarmSandboxes() {
        pool.maintain();
        assertThat(warmIds()).hasSize(properties.pool().warmSize());

        UUID claimed = pool.claim("accountant");
        pool.maintain();

        assertThat(poolState(claimed)).isEqualTo("CLAIMED");
        assertThat(warmIds()).hasSize(properties.pool().warmSize()).doesNotContain(claimed);
        assertThat(superuser.sql("select seed_tenant_id from tenant where id = :id").param("id", claimed)
                .query(UUID.class).single()).isEqualTo(properties.seedTenantId());
    }

    @Test
    void concurrentLoginsNeverShareASandbox() throws Exception {
        pool.maintain();
        int logins = properties.pool().warmSize() + 2;
        ExecutorService threads = Executors.newFixedThreadPool(logins);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<UUID>> claims = new ArrayList<>();
            for (int i = 0; i < logins; i++) {
                Callable<UUID> claim = () -> {
                    start.await();
                    return pool.claim("owner");
                };
                claims.add(threads.submit(claim));
            }
            start.countDown();
            List<UUID> claimed = new ArrayList<>();
            for (Future<UUID> claim : claims) {
                claimed.add(claim.get());
            }

            assertThat(new HashSet<>(claimed)).hasSize(logins);
            assertThat(claimed).allSatisfy(id -> assertThat(poolState(id)).isEqualTo("CLAIMED"));
        } finally {
            threads.shutdownNow();
        }
    }

    @Test
    void onlySandboxesWhereThePersonaCanSignInAreClaimed() {
        pool.maintain();

        assertThat(appJdbc.sql("select platform_claim_sandbox('no-such-persona')").query(UUID.class).optional())
                .isEmpty();
        assertThat(warmIds()).hasSize(properties.pool().warmSize());
    }

    @Test
    void retiredSandboxesAreDeletedByTheWorker() {
        UUID sandbox = pool.claim("owner");
        superuser.sql("update tenant set pool_state = 'RETIRED' where id = :id").param("id", sandbox).update();

        pool.maintain();

        assertThat(superuser.sql("select count(*) from tenant where id = :id").param("id", sandbox)
                .query(Long.class).single()).isZero();
    }

    @Test
    void aNewInstanceReplacesTheWarmSandboxesClonedBeforeItStarted() throws Exception {
        pool.maintain();
        List<UUID> before = warmIds();
        SandboxPool restarted = new SandboxPool(appJdbc, context.getBean(SandboxCloner.class),
                context.getBean(Sandboxes.class), context.getBean(SandboxReaper.class),
                context.getBean(DemoDirectory.class), context.getBean(JobQueue.class),
                context.getBeanProvider(SeedTemplateBuilder.class), properties, context.getBean(JobProperties.class));
        try {
            restarted.maintain();

            List<UUID> after = warmIds();
            assertThat(after).hasSize(properties.pool().warmSize()).doesNotContainAnyElementsOf(before);
            assertThat(superuser.sql("select count(*) from tenant where id in (:ids)").param("ids", before)
                    .query(Long.class).single()).isZero();

            restarted.maintain();
            assertThat(warmIds()).containsExactlyInAnyOrderElementsOf(after);
        } finally {
            restarted.destroy();
        }
    }

    private List<UUID> warmIds() {
        return superuser.sql("select id from tenant where kind = 'SANDBOX' and pool_state = 'WARM'")
                .query(UUID.class).list();
    }

    private String poolState(UUID tenantId) {
        return superuser.sql("select pool_state from tenant where id = :id").param("id", tenantId)
                .query(String.class).single();
    }
}
