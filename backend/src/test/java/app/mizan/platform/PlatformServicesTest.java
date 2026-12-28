package app.mizan.platform;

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
import org.springframework.test.context.ActiveProfiles;

/**
 * {@code @PlatformWebTest} plus the test-only beans of {@link PlatformTestBeans} (an approval subject, endpoints with
 * {@code @Idempotent} and {@code @RequiresMode}, a webhook processor), with profile {@code mocks} active like the
 * compose demo (the in-process provider mocks under {@code /mock/**}). All platform service tests share this one
 * context; the OpenAPI contract is written from the plain context, without these test endpoints and mocks.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest(properties = {"app.jobs.enabled=false", "app.demo.purge.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("mocks")
@Import({TestcontainersConfiguration.class, TestEventTopics.class, PlatformTestBeans.class})
public @interface PlatformServicesTest {
}
