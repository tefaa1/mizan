package app.mizan.platform.security;

import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.MizanApplication;
import app.mizan.TestcontainersConfiguration;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * {@code app.auth.mode=prod} (ADR-015, SPEC 2.6): the persona logins, {@code /api/demo/*}, the sandbox pool and the
 * business-clock control are not registered (404), {@code GET /api/meta/auth} reports {@code prod}, and a prod
 * configuration that enables persona logins (by property or by a persona-login bean) fails to start.
 */
// A prod context refuses the DEV-ONLY data key (commerce PiiCipher), so it gets a TEST-ONLY key (not a secret).
@SpringBootTest(properties = {"app.auth.mode=prod", "app.jobs.enabled=false", "app.demo.purge.enabled=false",
        "app.connectors.data-key=" + AuthModeIT.TEST_ONLY_DATA_KEY})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AuthModeIT {

    /** TEST-ONLY AES key: the base64 of the readable text "test-only-mizan-key-not-for-use!". */
    static final String TEST_ONLY_DATA_KEY = "dGVzdC1vbmx5LW1pemFuLWtleS1ub3QtZm9yLXVzZSE=";

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Test
    void metaReportsProd() throws Exception {
        mvc.perform(get("/api/meta/auth"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"mode\":\"prod\"}", JsonCompareMode.STRICT));
    }

    @Test
    void personaLoginRoutesAreNotRegistered() throws Exception {
        mvc.perform(get("/api/auth/personas")).andExpect(status().isNotFound());
        mvc.perform(post("/api/auth/demo-login").with(xsrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"persona\": \"owner\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void demoRoutesAreNotRegisteredEvenForASignedInUser() throws Exception {
        UUID tenant = createTenant("REAL");
        UUID user = createUser(tenant, "owner", "Prod Owner");
        RequestPostProcessor owner = session(tenant, user,
                Arrays.stream(Permission.values()).map(Permission::wire).toArray(String[]::new));

        mvc.perform(get("/api/demo/clock").with(owner)).andExpect(status().isNotFound());
        mvc.perform(post("/api/demo/clock/advance").with(owner).with(xsrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"businessDays\": 1}")).andExpect(status().isNotFound());
        mvc.perform(post("/api/demo/reset").with(owner).with(xsrf())).andExpect(status().isNotFound());
        mvc.perform(get("/api/demo/files").with(owner)).andExpect(status().isNotFound());
        mvc.perform(get("/api/demo/files/anything.csv").with(owner)).andExpect(status().isNotFound());
        // the session itself still works in prod
        mvc.perform(get("/api/auth/me").with(owner)).andExpect(status().isOk());
    }

    @Test
    void theDemoBeansDoNotExist() throws Exception {
        assertThat(context.getBeanNamesForType(PersonaLogin.class)).isEmpty();
        for (String type : List.of("app.mizan.platform.demo.SandboxPool", "app.mizan.platform.demo.SandboxPoolJob",
                "app.mizan.platform.demo.SandboxPoolScheduler", "app.mizan.platform.demo.SandboxReaper",
                "app.mizan.platform.demo.Sandboxes", "app.mizan.platform.demo.DemoSessions",
                "app.mizan.platform.demo.PersonaLoginController", "app.mizan.platform.time.ClockAdvanceService",
                "app.mizan.platform.time.ClockController", "app.mizan.platform.documents.DemoFilesController")) {
            assertThat(context.getBeanNamesForType(Class.forName(type))).as(type).isEmpty();
        }
    }

    @Test
    void personasEnabledInProdFailsTheStartup() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(MizanApplication.class)
                .web(WebApplicationType.NONE)
                .run("--app.auth.mode=prod", "--app.auth.personas-enabled=true", "--app.jobs.enabled=false",
                        "--app.connectors.data-key=" + TEST_ONLY_DATA_KEY,
                        "--spring.datasource.url=jdbc:postgresql://127.0.0.1:1/unreachable",
                        "--spring.flyway.url=jdbc:postgresql://127.0.0.1:1/unreachable").close())
                .satisfies(failure -> assertThat(messages(failure))
                        .contains("app.auth.personas-enabled=true is not allowed with app.auth.mode=prod"));
    }

    @Test
    void aPersonaLoginBeanInProdFailsTheStartup() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(AuthModeGuard.class)
                .withBean("rogueLogin", PersonaLogin.class, () -> new PersonaLogin() {
                });

        runner.withPropertyValues("app.auth.mode=prod").run(started -> {
            assertThat(started).hasFailed();
            assertThat(messages(started.getStartupFailure())).contains("persona-login bean(s) [rogueLogin]");
        });
        runner.withPropertyValues("app.auth.mode=demo").run(started -> assertThat(started).hasNotFailed());
        runner.run(started -> assertThat(started).as("demo is the default").hasNotFailed());
    }

    @Test
    void theModeBindsCaseInsensitivelyAndRejectsUnknownValues() {
        assertThat(AuthModeConditions.resolve(new org.springframework.mock.env.MockEnvironment()
                .withProperty("app.auth.mode", "PROD")).mode()).isEqualTo(AuthMode.PROD);
        assertThatThrownBy(() -> AuthModeConditions.resolve(new org.springframework.mock.env.MockEnvironment()
                .withProperty("app.auth.mode", "staging")))
                .isInstanceOf(RuntimeException.class);
        assertThat(AuthProperties.defaults().personaLoginEnabled()).isTrue();
        assertThat(new AuthProperties(AuthMode.DEMO, false).personaLoginEnabled()).isFalse();
        assertThat(new AuthProperties(AuthMode.PROD, null).personaLoginEnabled()).isFalse();
    }

    static String messages(Throwable failure) {
        StringBuilder all = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) {
            all.append(t.getMessage()).append(" | ");
            if (t.getCause() == t) {
                break;
            }
        }
        return all.toString();
    }
}
