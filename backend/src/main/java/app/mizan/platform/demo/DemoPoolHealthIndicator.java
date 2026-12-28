package app.mizan.platform.demo;

import app.mizan.platform.security.AuthProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Readiness of the demo ({@code demoPool} in the readiness group): DOWN while the seed is still being built
 * ({@link SeedTemplateBuilder}) and, with the background pool running, until at least one WARM sandbox is ready, so a
 * load balancer sends no visitor to an instance that would answer 503 {@code demo_warming_up}. In
 * {@code app.auth.mode=prod} there is no pool (ADR-015) and the indicator is UP.
 */
@Component("demoPoolHealthIndicator")
class DemoPoolHealthIndicator implements HealthIndicator {

    private final ObjectProvider<SandboxPool> pool;
    private final String mode;

    @Autowired
    DemoPoolHealthIndicator(ObjectProvider<SandboxPool> pool, AuthProperties auth) {
        this.pool = pool;
        this.mode = auth.mode().setting();
    }

    /** For tests: the indicator of a given pool. */
    DemoPoolHealthIndicator(SandboxPool pool) {
        this.pool = new SinglePool(pool);
        this.mode = "demo";
    }

    @Override
    public Health health() {
        SandboxPool sandboxes = pool.getIfAvailable();
        if (sandboxes == null) {
            return Health.up().withDetail("pool", "off").withDetail("authMode", mode).build();
        }
        if (!sandboxes.seedReady()) {
            return Health.down().withDetail("seed", "building").build();
        }
        return sandboxes.ready() ? Health.up().build() : Health.down().withDetail("warmSandboxes", 0).build();
    }

    /** An {@link ObjectProvider} of one given pool. */
    private record SinglePool(SandboxPool pool) implements ObjectProvider<SandboxPool> {

        @Override
        public SandboxPool getObject() {
            return pool;
        }

        @Override
        public SandboxPool getObject(Object... args) {
            return pool;
        }

        @Override
        public SandboxPool getIfAvailable() {
            return pool;
        }

        @Override
        public SandboxPool getIfUnique() {
            return pool;
        }
    }
}
