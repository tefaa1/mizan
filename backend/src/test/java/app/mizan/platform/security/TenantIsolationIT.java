package app.mizan.platform.security;

import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.security.DemoBrowser.uuid;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.TestcontainersConfiguration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The tenant boundary as the application sees it: it connects as the unprivileged app role, so row-level security is
 * enforced, and each session's requests run in that session's tenant only.
 */
@PlatformWebTest
class TenantIsolationIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Test
    void theApplicationConnectsAsTheUnprivilegedAppRole() {
        Map<String, Object> role = jdbc.sql("""
                        select rolname, rolsuper, rolbypassrls from pg_roles where rolname = current_user
                        """)
                .query().singleRow();

        assertThat(role).containsEntry("rolname", TestcontainersConfiguration.APP_DB_USER)
                .containsEntry("rolsuper", false)
                .containsEntry("rolbypassrls", false);
    }

    @Test
    void withoutABoundTenantTheAppRoleSeesNoTenantData() {
        assertThat(jdbc.sql("select count(*) from app_user").query(Long.class).single()).isZero();
        assertThat(TestcontainersConfiguration.ownerJdbc().sql("select count(*) from app_user")
                .query(Long.class).single())
                .isPositive();
    }

    @Test
    void eachSessionWorksInItsOwnSandboxOnly() {
        DemoBrowser first = new DemoBrowser(mvc);
        UUID firstUser = uuid(first.loginAs("owner"), "$.user.id");
        DemoBrowser second = new DemoBrowser(mvc);
        UUID secondUser = uuid(second.loginAs("owner"), "$.user.id");

        MvcResult firstAudit = first.get("/api/audit?action=auth.login");
        MvcResult secondAudit = second.get("/api/audit?action=auth.login");

        assertThat(firstUser).isNotEqualTo(secondUser);
        assertThat((List<String>) json(firstAudit, "$.items[*].actorUserId")).containsExactly(firstUser.toString());
        assertThat((List<String>) json(secondAudit, "$.items[*].actorUserId")).containsExactly(secondUser.toString());
    }
}
