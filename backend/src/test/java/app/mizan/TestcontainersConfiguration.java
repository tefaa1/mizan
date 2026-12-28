package app.mizan;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One Postgres container per JVM, shared by every test context (contexts with different configurations reuse it;
 * Flyway migrates it once).
 *
 * <p>Deliberately no {@code @ServiceConnection}: that would connect the application as the container superuser, which
 * bypasses Row Level Security. Instead the application connects as {@code mizan_app} (created by Flyway V1 with
 * {@link #APP_DB_PASSWORD}), the sandbox pool worker as {@code mizan_cloner} (LOGIN from V6 with
 * {@link #CLONER_DB_PASSWORD}), and only Flyway uses the superuser, exactly like production.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    public static final String APP_DB_USER = "mizan_app";
    public static final String APP_DB_PASSWORD = "mizan_app_test";
    public static final String CLONER_DB_USER = "mizan_cloner";
    public static final String CLONER_DB_PASSWORD = "mizan_cloner_test";

    private static final class Container {
        @SuppressWarnings("resource")
        static final PostgreSQLContainer POSTGRES = start();

        private static PostgreSQLContainer start() {
            PostgreSQLContainer container = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"))
                    .withCommand("postgres", "-c", "fsync=off", "-c", "max_connections=200");
            container.start();
            return container;
        }
    }

    /** The shared container, started on first use. */
    public static PostgreSQLContainer postgres() {
        return Container.POSTGRES;
    }

    /**
     * Pooled connections for the fixtures. A {@code DriverManagerDataSource} opened one TCP connection per statement;
     * a full verify runs hundreds of thousands of fixture statements, and on Windows the closed sockets in TIME_WAIT
     * exhausted the ephemeral ports ("BindException: Address already in use: getsockopt" in ReportingIT). Statements
     * never relied on a fresh session: fixtures set only transaction-local settings ({@code set_config(..., true)}).
     */
    private static final class Pools {
        static final HikariDataSource OWNER = pool("mizan-test-owner", postgres().getUsername(), postgres().getPassword());
    }

    private static final class ClonerPool {
        static final HikariDataSource CLONER = pool("mizan-test-cloner", CLONER_DB_USER, CLONER_DB_PASSWORD);
    }

    private static HikariDataSource pool(String name, String user, String password) {
        HikariConfig config = new HikariConfig();
        config.setPoolName(name);
        config.setJdbcUrl(postgres().getJdbcUrl());
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(10);
        config.setMinimumIdle(0);
        // created lazily, but never fail at construction (the cloner role exists only after the first migration)
        config.setInitializationFailTimeout(-1);
        return new HikariDataSource(config);
    }

    /** Connections as the migration owner (a superuser: bypasses RLS). For test fixtures and assertions only. */
    public static DataSource ownerDataSource() {
        return Pools.OWNER;
    }

    public static JdbcClient ownerJdbc() {
        return JdbcClient.create(ownerDataSource());
    }

    /**
     * Connections as {@code mizan_cloner}, the sandbox pool worker's role (the only one that may clone or delete
     * tenants). Valid once a test context has migrated the database.
     */
    public static JdbcClient clonerJdbc() {
        return JdbcClient.create(ClonerPool.CLONER);
    }

    @Bean
    DynamicPropertyRegistrar mizanDatabaseProperties() {
        return registry -> {
            registry.add("spring.datasource.url", () -> postgres().getJdbcUrl());
            registry.add("spring.datasource.username", () -> APP_DB_USER);
            registry.add("spring.datasource.password", () -> APP_DB_PASSWORD);
            registry.add("spring.flyway.user", () -> postgres().getUsername());
            registry.add("spring.flyway.password", () -> postgres().getPassword());
            registry.add("spring.flyway.placeholders.app_db_password", () -> APP_DB_PASSWORD);
            registry.add("spring.flyway.placeholders.cloner_db_password", () -> CLONER_DB_PASSWORD);
            registry.add("app.demo.cloner.url", () -> postgres().getJdbcUrl());
            registry.add("app.demo.cloner.username", () -> CLONER_DB_USER);
            registry.add("app.demo.cloner.password", () -> CLONER_DB_PASSWORD);
            // sandboxes are cloned on demand in tests (no job runner): give a big seed time to clone
            registry.add("app.demo.pool.claim-timeout", () -> "60s");
        };
    }
}
