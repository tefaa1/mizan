package app.mizan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The deployment path of compose: migrations run through the migration-only entry point as {@code mizan_owner}, an
 * ordinary role (no superuser) with just CREATEROLE (it creates {@code mizan_app} and gives {@code mizan_cloner} its
 * LOGIN) and BYPASSRLS (the sandbox functions), created the way {@code db/init/01-mizan-owner.sql} does. Uses a
 * Postgres of its own: roles are cluster-wide, and the shared test container's roles were created by a superuser.
 */
class NonSuperuserMigrationIT {

    private static final String OWNER_PASSWORD = "owner_it_" + UUID.randomUUID();
    private static final String APP_PASSWORD = "app_it_" + UUID.randomUUID();
    private static final String CLONER_PASSWORD = "cloner_it_" + UUID.randomUUID();

    @Test
    void theMigrationOnlyEntryPointMigratesAsAnOwnerWithoutSuperuserRights() {
        try (PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"))) {
            postgres.start();
            JdbcClient superuser = jdbc(postgres, postgres.getUsername(), postgres.getPassword());
            superuser.sql("create role mizan_owner with login nosuperuser nocreatedb createrole bypassrls password '"
                    + OWNER_PASSWORD + "'").update();
            superuser.sql("alter database \"" + postgres.getDatabaseName() + "\" owner to mizan_owner").update();

            String[] args = {
                    DatabaseMigrations.FLAG,
                    "--spring.datasource.url=" + postgres.getJdbcUrl(),
                    "--spring.datasource.username=mizan_app",
                    "--spring.datasource.password=" + APP_PASSWORD,
                    "--spring.flyway.user=mizan_owner",
                    "--spring.flyway.password=" + OWNER_PASSWORD,
                    "--spring.flyway.placeholders.app_db_password=" + APP_PASSWORD,
                    "--spring.flyway.placeholders.cloner_db_password=" + CLONER_PASSWORD};

            assertThat(DatabaseMigrations.runForExitCode(args)).isZero();
            assertThat(DatabaseMigrations.runForExitCode(args)).as("a second run has nothing to do").isZero();

            assertThat(superuser.sql("select count(*) from flyway_schema_history where not success")
                    .query(Long.class).single()).isZero();
            List<String> versions = superuser.sql("select version from flyway_schema_history where version is not null")
                    .query(String.class).list();
            assertThat(versions).contains("1", "5", "6", "7");
            assertThat(superuser.sql("select rolsuper, rolbypassrls from pg_roles where rolname = 'mizan_owner'")
                    .query().singleRow()).containsEntry("rolsuper", false).containsEntry("rolbypassrls", true);
            for (String role : List.of("mizan_app", "mizan_cloner")) {
                Map<String, Object> attributes = superuser.sql("""
                                select rolsuper, rolbypassrls, rolcreaterole, rolcreatedb, rolcanlogin
                                from pg_roles where rolname = :role
                                """).param("role", role).query().singleRow();
                assertThat(attributes).as(role).containsEntry("rolsuper", false).containsEntry("rolbypassrls", false)
                        .containsEntry("rolcreaterole", false).containsEntry("rolcreatedb", false)
                        .containsEntry("rolcanlogin", true);
            }

            // the application role connects, and row-level security hides the seed from it without a bound tenant
            JdbcClient application = jdbc(postgres, "mizan_app", APP_PASSWORD);
            assertThat(superuser.sql("select count(*) from app_user").query(Long.class).single()).isPositive();
            assertThat(application.sql("select count(*) from app_user").query(Long.class).single()).isZero();
            // it can no longer clone or delete tenants: only the pool worker's role can
            assertThatThrownBy(() -> application.sql("select platform_delete_tenant(:id)")
                    .param("id", UUID.randomUUID()).query().listOfRows())
                    .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));

            // the pool worker's role connects with its own password, reads the tenant list and nothing else
            JdbcClient cloner = jdbc(postgres, "mizan_cloner", CLONER_PASSWORD);
            assertThat(cloner.sql("select count(*) from tenant").query(Long.class).single()).isPositive();
            cloner.sql("select platform_delete_tenant(:id)").param("id", UUID.randomUUID()).query().listOfRows();
            assertThatThrownBy(() -> cloner.sql("select count(*) from app_user").query(Long.class).single())
                    .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        }
    }

    private static JdbcClient jdbc(PostgreSQLContainer postgres, String user, String password) {
        return JdbcClient.create(new DriverManagerDataSource(postgres.getJdbcUrl(), user, password));
    }

    private static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }
}
