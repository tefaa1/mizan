package app.mizan.platform.demo;

import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.events.TestEventTopics;
import app.mizan.platform.security.DemoBrowser;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * SPEC 3.5: request threads never clone. The application role (every request thread's connection) gets "permission
 * denied" for cloning and deleting tenants; the pool worker's role can do nothing else; an empty pool is refilled on
 * the pool's own thread while the login waits; while the seed is being built, logins answer 503
 * {@code demo_warming_up} with Retry-After and readiness is DOWN.
 */
@SpringBootTest(properties = {"app.jobs.enabled=false", "app.demo.purge.enabled=false"})
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, TestEventTopics.class, RequestThreadsCannotCloneIT.Config.class})
class RequestThreadsCannotCloneIT {

    private static final UUID SEED = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String PERMISSION_DENIED = "42501";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient appJdbc;

    @Autowired
    SandboxPool pool;

    private final JdbcClient cloner = TestcontainersConfiguration.clonerJdbc();
    private final JdbcClient superuser = TestcontainersConfiguration.ownerJdbc();

    @BeforeEach
    void seedReady() {
        TestSeedBuilder.READY.set(true);
        RecordingCloner.CLONING_THREADS.clear();
    }

    @AfterEach
    void seedReadyAgain() {
        TestSeedBuilder.READY.set(true);
    }

    @Test
    void theApplicationRoleCannotCloneOrDeleteTenants() {
        UUID target = UUID.randomUUID();
        UUID someSandbox = superuser.sql("select id from tenant where kind = 'SANDBOX' limit 1")
                .query(UUID.class).optional().orElse(target);

        List<Throwable> failures = List.of(
                catchThrowable(() -> appJdbc.sql("select platform_clone_tenant(:seed, :target, 'Stolen')")
                        .param("seed", SEED).param("target", target).query().listOfRows()),
                catchThrowable(() -> appJdbc.sql("select platform_pool_add_sandbox(:seed, :target, 'Stolen')")
                        .param("seed", SEED).param("target", target).query().listOfRows()),
                catchThrowable(() -> appJdbc.sql("select platform_delete_tenant(:id)")
                        .param("id", someSandbox).query().listOfRows()),
                catchThrowable(() -> appJdbc.sql("select platform_pool_retire_warm()").query().listOfRows()),
                catchThrowable(() -> appJdbc.sql("select platform_purge_orphan_blobs(interval '1 hour')")
                        .query().listOfRows()));

        assertThat(failures).allSatisfy(failure -> assertThat(sqlState(failure)).isEqualTo(PERMISSION_DENIED));
        assertThat(superuser.sql("select count(*) from tenant where id = :id").param("id", target)
                .query(Long.class).single()).isZero();
    }

    @Test
    void thePoolWorkersRoleCanOnlyCloneAndDelete() {
        List<Throwable> failures = List.of(
                catchThrowable(() -> cloner.sql("select count(*) from app_user").query(Long.class).single()),
                catchThrowable(() -> cloner.sql("select count(*) from legal_entity").query(Long.class).single()),
                catchThrowable(() -> cloner.sql("select platform_claim_sandbox('owner')").query().listOfRows()),
                catchThrowable(() -> cloner.sql("select count(*) from document_blob").query(Long.class).single()),
                catchThrowable(() -> cloner.sql("update tenant set name = 'x' where id = :id").param("id", SEED)
                        .update()));

        assertThat(sqlState(failures.get(0))).isEqualTo(PERMISSION_DENIED);
        assertThat(sqlState(failures.get(1))).isEqualTo(PERMISSION_DENIED);
        assertThat(sqlState(failures.get(2))).isEqualTo(PERMISSION_DENIED);
        assertThat(sqlState(failures.get(3))).isEqualTo(PERMISSION_DENIED);
        assertThat(sqlState(failures.get(4))).isEqualTo(PERMISSION_DENIED);
    }

    @Test
    void anEmptyPoolIsRefilledOnThePoolThreadWhileTheLoginWaits() {
        for (UUID warm : cloner.sql("select id from tenant where kind = 'SANDBOX' and pool_state = 'WARM'")
                .query(UUID.class).list()) {
            cloner.sql("select platform_delete_tenant(:id)").param("id", warm).query().listOfRows();
        }
        String requestThread = Thread.currentThread().getName();

        MvcResult login = new DemoBrowser(mvc).loginAs("owner");

        assertThat(login.getResponse().getStatus()).isEqualTo(200);
        awaitCloning();
        assertThat(RecordingCloner.CLONING_THREADS).isNotEmpty()
                .allSatisfy(thread -> assertThat(thread).isEqualTo("sandbox-pool").isNotEqualTo(requestThread));
    }

    @Test
    void whileTheSeedIsBeingBuiltLoginsAre503AndReadinessIsDown() throws Exception {
        pool.maintain();
        RecordingCloner.CLONING_THREADS.clear();
        TestSeedBuilder.READY.set(false);

        MvcResult login = new DemoBrowser(mvc).loginAs("owner");
        MvcResult readiness = mvc.perform(get("/actuator/health/readiness")).andReturn();

        assertThat(login.getResponse().getStatus()).isEqualTo(503);
        assertThat((String) json(login, "$.code")).isEqualTo("demo_warming_up");
        assertThat(login.getResponse().getHeader("Retry-After")).isEqualTo("5");
        assertThat(readiness.getResponse().getStatus()).isEqualTo(503);
        assertThat(RecordingCloner.CLONING_THREADS).isEmpty();

        TestSeedBuilder.READY.set(true);
        assertThat(mvc.perform(get("/actuator/health/readiness")).andReturn().getResponse().getStatus())
                .isEqualTo(200);
    }

    @Test
    void aRejectedLoginDoesNotSpendTheClientsSandboxAllowance() {
        TestSeedBuilder.READY.set(false);
        DemoBrowser browser = new DemoBrowser(mvc);

        for (int i = 0; i < 10; i++) {
            assertThat(browser.loginAs("owner").getResponse().getStatus()).isEqualTo(503);
        }
        TestSeedBuilder.READY.set(true);

        assertThat(browser.loginAs("owner").getResponse().getStatus()).isEqualTo(200);
    }

    /** Waits for the pool thread to start cloning (the login may have got a sandbox another context cloned). */
    private static void awaitCloning() {
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(30).toNanos();
        while (RecordingCloner.CLONING_THREADS.isEmpty() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** A seed template builder whose readiness the tests switch, and a cloner that records its calling threads. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Config {

        @Bean
        TestSeedBuilder testSeedBuilder() {
            return new TestSeedBuilder();
        }

        @Bean
        @Primary
        RecordingCloner recordingCloner(DemoProperties properties, Environment environment) {
            return new RecordingCloner(properties.cloner(), environment.getProperty("spring.datasource.url"));
        }
    }

    static class TestSeedBuilder implements SeedTemplateBuilder {

        static final AtomicBoolean READY = new AtomicBoolean(true);

        @Override
        public boolean isReady() {
            return READY.get();
        }
    }

    static class RecordingCloner extends SandboxCloner {

        static final Queue<String> CLONING_THREADS = new ConcurrentLinkedQueue<>();

        RecordingCloner(DemoProperties.Cloner properties, String defaultUrl) {
            super(properties, defaultUrl);
        }

        @Override
        void addWarmSandbox(UUID seedId, UUID target, String name) {
            CLONING_THREADS.add(Thread.currentThread().getName());
            super.addWarmSandbox(seedId, target, name);
        }
    }
}
