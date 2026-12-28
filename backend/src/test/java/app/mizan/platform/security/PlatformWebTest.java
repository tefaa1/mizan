package app.mizan.platform.security;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.events.TestEventTopics;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/**
 * Full application with MockMvc (security filter chain included) against the shared Testcontainers Postgres, connected
 * as the unprivileged {@code mizan_app} role so row-level security is enforced. Configured exactly like
 * {@code @PlatformDataTest}, so all of these tests share one Spring context (and the rules for not changing it). The job
 * runner and the scheduled sandbox purge are off; tests call the purge directly.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest(properties = {"app.jobs.enabled=false", "app.demo.purge.enabled=false"})
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, TestEventTopics.class})
public @interface PlatformWebTest {
}
