package app.mizan.profitability.internal;

import app.mizan.commerce.OrdersChanged;
import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementPosted;
import app.mizan.intake.StatementPublished;
import app.mizan.ledger.EventsPosted;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.profitability.ProfitabilityJobs;
import app.mizan.profitability.RebuildMargins;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** The profitability jobs (docs/spec/r2c.md 5). Each handler is idempotent: it recomputes from the sources. */
@Configuration(proxyBeanMethods = false)
class ProfitabilityJobHandlers {

    @Bean
    JobHandler profitabilityOrdersChanged(JsonMapper json, MarginService margins) {
        return handler(ProfitabilityJobs.ORDERS_CHANGED, payload -> {
            OrdersChanged job = json.treeToValue(payload, OrdersChanged.class);
            margins.ordersChanged(job.entityId(), job.orderIds());
        });
    }

    @Bean
    JobHandler profitabilityEventsPosted(JsonMapper json, MarginService margins, LandedCostEngine landed) {
        return handler(ProfitabilityJobs.EVENTS_POSTED, payload -> {
            EventsPosted job = json.treeToValue(payload, EventsPosted.class);
            margins.eventsPosted(job.entityId(), job.businessEventIds());
            landed.eventsPosted(job.entityId(), job.businessEventIds());
        });
    }

    @Bean
    JobHandler profitabilityProcessAdSpend(JsonMapper json, MarginService margins) {
        return handler(ProfitabilityJobs.PROCESS_AD_SPEND, payload -> {
            StatementPublished job = json.treeToValue(payload, StatementPublished.class);
            if (job.kind() == StatementKind.AD_SPEND) {
                margins.adSpendPublished(job.entityId(), job.statementId());
            }
        });
    }

    @Bean
    JobHandler profitabilityStatementPosted(JsonMapper json, MarginService margins) {
        return handler(ProfitabilityJobs.STATEMENT_POSTED, payload -> {
            StatementPosted job = json.treeToValue(payload, StatementPosted.class);
            margins.statementPosted(job.entityId(), job.statementId());
        });
    }

    @Bean
    JobHandler profitabilityRebuild(JsonMapper json, MarginService margins) {
        return handler(ProfitabilityJobs.REBUILD, payload -> {
            RebuildMargins job = json.treeToValue(payload, RebuildMargins.class);
            margins.rebuild(job.entityId(), job.from(), job.to());
        });
    }

    interface Body {
        void run(tools.jackson.databind.JsonNode payload) throws Exception;
    }

    static JobHandler handler(String type, Body body) {
        return new JobHandler() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public void handle(tools.jackson.databind.JsonNode payload) throws Exception {
                body.run(payload);
            }
        };
    }
}
