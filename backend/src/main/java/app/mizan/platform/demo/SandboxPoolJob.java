package app.mizan.platform.demo;

import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.jobs.JobHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * {@code platform.sandbox-pool}: one run of the pool worker ({@link SandboxPool#maintain}). A system job (no tenant);
 * the work happens on the worker's own {@code mizan_cloner} connection, outside the job's transaction.
 */
@Component
@ConditionalOnDemoMode
class SandboxPoolJob implements JobHandler {

    private final SandboxPool pool;

    SandboxPoolJob(SandboxPool pool) {
        this.pool = pool;
    }

    @Override
    public String type() {
        return SandboxPool.POOL_JOB;
    }

    @Override
    public void handle(JsonNode payload) {
        pool.maintain();
    }
}
