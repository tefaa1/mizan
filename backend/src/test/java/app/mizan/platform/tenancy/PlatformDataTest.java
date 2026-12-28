package app.mizan.platform.tenancy;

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
 * Full application (real security filter chain, MockMvc) against the shared Testcontainers Postgres, with the
 * application connected as the unprivileged {@code mizan_app} role. All classes with this annotation (and
 * {@code @PlatformWebTest}, configured identically) share one Spring context; the background job runner and the
 * scheduled sandbox purge are off, tests drive them directly.
 *
 * <p>Because the context is shared, tests must not change it: authenticate with {@link TestTenants#session} and send
 * CSRF with {@link TestTenants#xsrf()}, never spring-security-test's {@code csrf()} (it swaps the context's CSRF token
 * repository for a session-based one, for good).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest(properties = {"app.jobs.enabled=false", "app.demo.purge.enabled=false"})
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, TestEventTopics.class})
public @interface PlatformDataTest {
}
