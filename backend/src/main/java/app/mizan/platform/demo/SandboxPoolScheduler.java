package app.mizan.platform.demo;

import app.mizan.platform.security.ConditionalOnDemoMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Queues the pool job every {@code app.demo.pool.interval} (default 15 s), so WARM sandboxes are topped up in the
 * background. Only with the job runner and the pool enabled; otherwise sandboxes are cloned on demand by the pool's
 * own thread ({@link SandboxPool#requestRefill}).
 */
@Component
@ConditionalOnDemoMode
@ConditionalOnBooleanProperty(name = {"app.jobs.enabled", "app.demo.pool.enabled"}, matchIfMissing = true)
class SandboxPoolScheduler {

    private static final Logger log = LoggerFactory.getLogger(SandboxPoolScheduler.class);

    private final SandboxPool pool;

    SandboxPoolScheduler(SandboxPool pool) {
        this.pool = pool;
    }

    @Scheduled(initialDelayString = "${app.demo.pool.initial-delay:2s}", fixedDelayString = "${app.demo.pool.interval:15s}")
    void tick() {
        try {
            pool.requestRefill();
        } catch (RuntimeException e) {
            log.warn("Could not queue the sandbox pool job; retrying on schedule", e);
        }
    }
}
