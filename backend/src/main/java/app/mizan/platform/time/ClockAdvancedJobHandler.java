package app.mizan.platform.time;

import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.tenancy.TenantContext;
import java.time.LocalDate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Runs {@code platform.clock-advanced {from, to}}: calls every {@link ClockAdvanceListener} bean, in order, inside the
 * job's transaction with the tenant and all of its entities bound.
 */
@Component
class ClockAdvancedJobHandler implements JobHandler {

    private final ObjectProvider<ClockAdvanceListener> listeners;

    ClockAdvancedJobHandler(ObjectProvider<ClockAdvanceListener> listeners) {
        this.listeners = listeners;
    }

    @Override
    public String type() {
        return ClockAdvanceService.ADVANCED_JOB;
    }

    @Override
    public void handle(JsonNode payload) {
        var tenantId = TenantContext.require();
        LocalDate from = LocalDate.parse(payload.required("from").asString());
        LocalDate to = LocalDate.parse(payload.required("to").asString());
        listeners.orderedStream().forEach(listener -> listener.onAdvanced(tenantId, from, to));
    }
}
