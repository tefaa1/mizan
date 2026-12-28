package app.mizan.commerce.backfill;

import app.mizan.commerce.CommerceJobs;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.time.ClockAdvanceListener;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * When the demo clock moves, sweeps every entity's final shipments that still wait for a courier sequence gap
 * (docs/spec/commerce.md 8.4): one {@code commerce.sweep-shipments} job per entity and new business date.
 */
@Component
class CommerceClockListener implements ClockAdvanceListener {

    private final JobQueue jobs;

    CommerceClockListener(JobQueue jobs) {
        this.jobs = jobs;
    }

    @Override
    public void onAdvanced(UUID tenantId, LocalDate from, LocalDate to) {
        for (UUID entityId : EntityScope.current()) {
            jobs.enqueueOnce(CommerceJobs.SWEEP_SHIPMENTS, entityId + ":" + to, CommerceJobs.payload(entityId));
        }
    }
}
