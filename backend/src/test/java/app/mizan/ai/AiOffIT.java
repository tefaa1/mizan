package app.mizan.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.TestSandbox;
import app.mizan.platform.ai.AiStatusProvider;
import app.mizan.platform.events.EventTopic;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.TestTenants;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** With {@code app.ai.mode=off} (the default) there is no AI bean, no AI route and exactly {@code {"mode":"off"}}. */
@PlatformDataTest
class AiOffIT {

    @Autowired
    ApplicationContext context;

    @Autowired
    MockMvc mvc;

    @Test
    void noBeanAndNoRouteExists() {
        for (Class<?> type : new Class<?>[] {AiGateway.class, TraceSink.class, AiCalls.class, AiGuard.class,
                AiStatusProvider.class}) {
            assertThat(context.getBeanNamesForType(type)).as(type.getSimpleName()).isEmpty();
        }
        assertThat(Arrays.stream(context.getBeanDefinitionNames()).map(context::getType)
                .filter(type -> type != null && type.getPackageName().matches("app\\.mizan\\.(ai|intake\\.ai|banking\\.ai)(\\..*)?")))
                .isEmpty();
        assertThat(context.getBeansOfType(EventTopic.class).values()).extracting(EventTopic::name)
                .doesNotContain("ai-trace");
        assertThat(context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class)
                .getHandlerMethods().keySet().toString())
                .doesNotContain("/api/ai/").doesNotContain("template-draft").doesNotContain("suggest-matches");
    }

    @Test
    void theStatusIsOffWithAndWithoutASessionAndTheRoutesAnswer404() throws Exception {
        TestSandbox sandbox = TestSandbox.create(mvc);
        var admin = sandbox.as(TestSandbox.ADMIN, "admin:settings", "ai:read");

        mvc.perform(get("/api/meta/ai")).andExpect(content().json("{\"mode\":\"off\"}", JsonCompareMode.STRICT));
        mvc.perform(get("/api/meta/ai").with(admin))
                .andExpect(content().json("{\"mode\":\"off\"}", JsonCompareMode.STRICT));
        mvc.perform(get("/api/ai/calls").with(admin)).andExpect(status().isNotFound());
        mvc.perform(put("/api/ai/settings").with(admin).with(TestTenants.xsrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"tenantEnabled\":true}"))
                .andExpect(status().isNotFound());
    }
}
