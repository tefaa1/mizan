package app.mizan;

import java.util.Arrays;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Migration-only mode ({@value #FLAG}): applies the Flyway migrations as the migration owner ({@code spring.flyway.*},
 * the same configuration the application uses) and exits, without a web server or any application bean.
 *
 * <p>The API container runs it in a short-lived JVM before the server starts (see {@code backend/docker-entrypoint.sh}),
 * and then starts the server with Flyway disabled and without the owner's credentials in its environment. The
 * long-running, network-facing process therefore only ever holds the credentials of {@code mizan_app}, which has no
 * DDL rights and cannot bypass row-level security.
 */
public final class DatabaseMigrations {

    public static final String FLAG = "--mizan.migrate-only";

    private static final Logger log = LoggerFactory.getLogger(DatabaseMigrations.class);

    private DatabaseMigrations() {
    }

    public static boolean requested(String... args) {
        return Arrays.asList(args).contains(FLAG);
    }

    /** {@link #run} for a {@code main} method: 0 when the migrations are applied, 1 when they failed (already logged). */
    public static int runForExitCode(String... args) {
        try {
            run(args);
            return 0;
        } catch (RuntimeException e) {
            log.error("Database migrations failed; not starting the API", e);
            return 1;
        }
    }

    /** Migrates the database and returns once the migrations are applied; throws when they fail. */
    public static void run(String... args) {
        SpringApplication application = new SpringApplication(MigrationContext.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        String[] arguments = Stream.concat(Arrays.stream(args), Stream.of("--spring.flyway.enabled=true"))
                .toArray(String[]::new);
        try (ConfigurableApplicationContext context = application.run(arguments)) {
            MigrationInfo current = context.getBean(Flyway.class).info().current();
            log.info("Database migrations applied; schema version {}", current == null ? "none" : current.getVersion());
        }
    }

    /** Only the data source and Flyway: no component scan, so none of the application's beans start. */
    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, FlywayAutoConfiguration.class})
    static class MigrationContext {
    }
}
