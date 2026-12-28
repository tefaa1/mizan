package app.mizan.tax.internal;

import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.time.ClockAdvanceListener;
import app.mizan.tax.SyncEtaDocuments;
import app.mizan.tax.TaxJobs;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Wakes the ETA sync when the demo clock moves (r2a 5.1, r2b 5): for each entity with an ACTIVE {@code ETA_MOCK}
 * connector, {@code enqueueOnce} of {@code eta-sync:{entityId}:RECEIVED} and {@code :SENT}. The daily 06:00
 * entity-local wall-clock trigger is the same call; in the demo the business clock is what moves.
 */
@Component
class EtaSyncScheduler implements ClockAdvanceListener {

    private final EtaConnectors connectors;
    private final JobQueue jobs;

    EtaSyncScheduler(EtaConnectors connectors, JobQueue jobs) {
        this.connectors = connectors;
        this.jobs = jobs;
    }

    @Override
    public void onAdvanced(UUID tenantId, LocalDate from, LocalDate to) {
        EntityScope.runWithAll(tenantId, () -> {
            for (EtaConnectors.Connector c : connectors.all()) {
                if (c.entityId() == null) {
                    continue;
                }
                for (String direction : new String[] {"RECEIVED", "SENT"}) {
                    jobs.enqueueOnce(TaxJobs.SYNC_ETA, "eta-sync:" + c.entityId() + ":" + direction,
                            new SyncEtaDocuments(c.entityId(), direction, null, null, null));
                }
            }
        });
    }
}
