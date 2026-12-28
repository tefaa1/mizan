package app.mizan.seed;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;

/**
 * The whole application with the job runner on and the seed builder enabled, against its own Postgres container
 * ({@link SeedTestcontainers}), so the built SEED tenant never leaks into the shared container of the other tests. The
 * seed is built once per container: a later context finds the READY row and skips the build. The warm pool and the purge are off:
 * the tests clone explicitly. The context closes after each class ({@link DirtiesContext}): EntityScope keeps one static
 * entity loader per live context and uses the newest, so a lingering seed context would answer for the shared
 * container's tenants.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"app.jobs.enabled=true", "app.seed.build-on-startup=true", "app.demo.pool.enabled=false",
        "app.demo.purge.enabled=false", "app.jobs.backoff-base=200ms", "app.jobs.backoff-max=5s"})
@ContextConfiguration(initializers = SeedTestcontainers.Properties.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public @interface SeedTest {
}
