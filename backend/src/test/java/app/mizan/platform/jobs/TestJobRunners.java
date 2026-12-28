package app.mizan.platform.jobs;

import java.time.Duration;
import java.util.List;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs due jobs of chosen handlers on the calling thread, for tests of other platform packages (the job runner is off
 * in tests). Only the given handlers' types are claimed, so jobs of other tests stay untouched.
 */
public final class TestJobRunners {

    private TestJobRunners() {
    }

    /** Claims and runs the due jobs of the handlers' types (retries back off by one millisecond); returns the count. */
    public static int runDue(ApplicationContext context, JobHandler... handlers) {
        JobProperties properties = new JobProperties(true, Duration.ofMillis(20), 50, 1, Duration.ofMinutes(5),
                Duration.ofMillis(1), Duration.ofMillis(1), Duration.ofDays(7), Duration.ofSeconds(5));
        JobRunner runner = new JobRunner(context.getBean(JobStore.class),
                new TransactionTemplate(context.getBean(PlatformTransactionManager.class)), () -> List.of(handlers),
                properties, context.getBean(JsonMapper.class), "test-" + Thread.currentThread().getName());
        return runner.runDue();
    }
}
