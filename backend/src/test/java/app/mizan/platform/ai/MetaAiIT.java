package app.mizan.platform.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.security.PlatformWebTest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The AI switch (ADR-014, SPEC 2.6a): {@code GET /api/meta/ai} is public and answers exactly {@code {"mode":"off"}}
 * with the default configuration, no AI provider bean exists, and any other mode without an {@link AiStatusProvider}
 * fails the startup; with a provider, the endpoint reports the provider's status.
 */
@PlatformWebTest
class MetaAiIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Test
    void theSwitchIsOffAndPublic() throws Exception {
        mvc.perform(get("/api/meta/ai"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"mode\":\"off\"}", JsonCompareMode.STRICT));
        mvc.perform(get("/api/meta/auth"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"mode\":\"demo\"}", JsonCompareMode.STRICT));
        assertThat(context.getBeanNamesForType(AiStatusProvider.class)).isEmpty();
        assertThat(context.getBean(AiProperties.class).mode()).isEqualTo(AiMode.OFF);
    }

    @Test
    void everyModeButOffNeedsAProvider() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(AiConfiguration.class)
                .withBean(AiModeGuard.class)
                .withBean(AiStatusService.class);

        for (String mode : new String[] {"auto", "live", "mock", "MOCK"}) {
            runner.withPropertyValues("app.ai.mode=" + mode).run(started -> {
                assertThat(started).as(mode).hasFailed();
                assertThat(messages(started.getStartupFailure())).contains("no AiStatusProvider bean");
            });
        }
        runner.run(started -> {
            assertThat(started).hasNotFailed();
            assertThat(started.getBean(AiStatusService.class).status()).isEqualTo(AiStatus.off());
        });
        runner.withPropertyValues("app.ai.mode=off").run(started -> assertThat(started).hasNotFailed());
    }

    @Test
    void withAProviderTheStatusIsTheProvidersAndOffStillWins() {
        AiStatus mock = new AiStatus(AiMode.MOCK, "fixture-model", Map.of("exceptionTriage", "medium"), "fx-1");
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(AiConfiguration.class)
                .withBean(AiModeGuard.class)
                .withBean(AiStatusService.class)
                .withBean(AiStatusProvider.class, () -> () -> mock);

        runner.withPropertyValues("app.ai.mode=mock").run(started -> {
            assertThat(started).hasNotFailed();
            assertThat(started.getBean(AiStatusService.class).status()).isEqualTo(mock);
        });
        runner.withPropertyValues("app.ai.mode=off").run(started ->
                assertThat(started.getBean(AiStatusService.class).status()).isEqualTo(AiStatus.off()));
    }

    static String messages(Throwable failure) {
        StringBuilder all = new StringBuilder();
        for (Throwable t = failure; t != null && all.length() < 20_000; t = t.getCause()) {
            all.append(t.getMessage()).append(" | ");
        }
        return all.toString();
    }
}
