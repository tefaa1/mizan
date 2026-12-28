package app.mizan.seed;

import javax.sql.DataSource;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A Postgres container of its own for the seed tests (same image and settings as {@code TestcontainersConfiguration}):
 * the seed build fills the SEED tenant, which the other tests' shared container must keep in its migrated state.
 */
public class SeedTestcontainers {

    static final String APP_DB_PASSWORD = "mizan_app_seed_test";
    static final String CLONER_DB_USER = "mizan_cloner";
    static final String CLONER_DB_PASSWORD = "mizan_cloner_seed_test";

    private static final class Container {
        @SuppressWarnings("resource")
        static final PostgreSQLContainer POSTGRES = start();
    }

    /** A database of its own for the detector evaluation, whose world is not the demo's (r3.md 8.4). */
    private static final class DetectorContainer {
        @SuppressWarnings("resource")
        static final PostgreSQLContainer POSTGRES = start();
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer container = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"))
                .withCommand("postgres", "-c", "fsync=off", "-c", "max_connections=200");
        container.start();
        return container;
    }

    static PostgreSQLContainer postgres() {
        return Container.POSTGRES;
    }

    /** The migration owner (bypasses RLS): assertions only. */
    static JdbcClient owner() {
        return owner(postgres());
    }

    static JdbcClient detectorOwner() {
        return owner(DetectorContainer.POSTGRES);
    }

    private static JdbcClient owner(PostgreSQLContainer p) {
        DataSource ds = new DriverManagerDataSource(p.getJdbcUrl(), p.getUsername(), p.getPassword());
        return JdbcClient.create(ds);
    }

    /** The sandbox pool worker's role, the only one that may clone tenants. */
    static JdbcClient cloner() {
        return JdbcClient.create(new DriverManagerDataSource(postgres().getJdbcUrl(), CLONER_DB_USER,
                CLONER_DB_PASSWORD));
    }

    /**
     * Points the context at the container before it refreshes. A {@code DynamicPropertyRegistrar} bean is too late here:
     * with {@code RANDOM_PORT} Tomcat's filters create the DataSource first, on the default URL.
     */
    public static class Properties implements ApplicationContextInitializer<ConfigurableApplicationContext> {

        PostgreSQLContainer container() {
            return postgres();
        }

        @Override
        public void initialize(ConfigurableApplicationContext context) {
            PostgreSQLContainer p = container();
            TestPropertyValues.of(
                    "spring.datasource.url=" + p.getJdbcUrl(),
                    "spring.datasource.username=mizan_app",
                    "spring.datasource.password=" + APP_DB_PASSWORD,
                    "spring.flyway.user=" + p.getUsername(),
                    "spring.flyway.password=" + p.getPassword(),
                    "spring.flyway.placeholders.app_db_password=" + APP_DB_PASSWORD,
                    "spring.flyway.placeholders.cloner_db_password=" + CLONER_DB_PASSWORD,
                    "app.demo.cloner.url=" + p.getJdbcUrl(),
                    "app.demo.cloner.username=" + CLONER_DB_USER,
                    "app.demo.cloner.password=" + CLONER_DB_PASSWORD).applyTo(context);
        }
    }

    /** The same against the detector evaluation's own container. */
    public static final class DetectorProperties extends Properties {

        @Override
        PostgreSQLContainer container() {
            return DetectorContainer.POSTGRES;
        }
    }
}
