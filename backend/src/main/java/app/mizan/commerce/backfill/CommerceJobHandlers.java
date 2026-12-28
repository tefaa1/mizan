package app.mizan.commerce.backfill;

import app.mizan.commerce.CommerceJobs;
import app.mizan.commerce.CommerceSeedHooks;
import app.mizan.platform.jobs.JobHandler;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.JsonNode;

/** The handlers of commerce's internal jobs ({@link CommerceJobs}): payload {@code {"entityId": uuid}}. */
@Configuration(proxyBeanMethods = false)
class CommerceJobHandlers {

    @Bean
    JobHandler commerceBackfillJob(CommerceSeedHooks hooks) {
        return new EntityJob(CommerceJobs.BACKFILL, hooks, true);
    }

    @Bean
    JobHandler commerceSweepJob(CommerceSeedHooks hooks) {
        return new EntityJob(CommerceJobs.SWEEP_SHIPMENTS, hooks, false);
    }

    private record EntityJob(String type, CommerceSeedHooks hooks, boolean backfill) implements JobHandler {

        @Override
        public void handle(JsonNode payload) {
            UUID entityId = UUID.fromString(payload.path("entityId").asString());
            if (backfill) {
                hooks.backfillFromSources(entityId);
            } else {
                hooks.sweepShipments(entityId);
            }
        }
    }
}
