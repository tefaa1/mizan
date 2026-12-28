package app.mizan.treasury.internal;

import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.time.ClockAdvanceListener;
import app.mizan.treasury.EvaluateAccuracy;
import app.mizan.treasury.TreasuryJobs;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * r2c 5.7: when {@code (from, to]} contains a Sunday, one SNAPSHOT per entity as of the last Sunday in that range
 * (unique per date, so a repeated advance adds nothing); always a (deduplicated) accuracy evaluation.
 */
@Component
class TreasuryClockListener implements ClockAdvanceListener {

    private final ForecastService forecasts;
    private final JobQueue jobs;

    TreasuryClockListener(ForecastService forecasts, JobQueue jobs) {
        this.forecasts = forecasts;
        this.jobs = jobs;
    }

    /** The last Sunday in {@code (from, to]}, or null. */
    static LocalDate lastSunday(LocalDate from, LocalDate to) {
        LocalDate sunday = to.minusDays(to.getDayOfWeek().getValue() % 7);
        return sunday.isAfter(from) ? sunday : null;
    }

    @Override
    public void onAdvanced(UUID tenantId, LocalDate from, LocalDate to) {
        LocalDate sunday = lastSunday(from, to);
        for (UUID entity : EntityScope.current()) {
            if (sunday != null) {
                forecasts.queueSnapshot(entity, sunday);
            }
            jobs.enqueueOnce(TreasuryJobs.EVALUATE_ACCURACY, entity.toString(), new EvaluateAccuracy(entity));
        }
    }
}
