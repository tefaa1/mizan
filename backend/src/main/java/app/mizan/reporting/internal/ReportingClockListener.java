package app.mizan.reporting.internal;

import app.mizan.platform.events.EventHub;
import app.mizan.platform.time.ClockAdvanceListener;
import app.mizan.reporting.ReportingTopics;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The cockpit's tiles depend on the business date (aging, claims expiring, recovered this month): after the demo clock
 * advances, subscribers of {@code cockpit} are told to refetch. Idempotent (a push only).
 */
@Component
class ReportingClockListener implements ClockAdvanceListener {

    private final EventHub events;

    ReportingClockListener(EventHub events) {
        this.events = events;
    }

    @Override
    public void onAdvanced(UUID tenantId, LocalDate from, LocalDate to) {
        events.publish(tenantId, ReportingTopics.COCKPIT, ReportingTopics.COCKPIT_CHANGED,
                Map.of("asOfDate", to.toString()));
    }
}
