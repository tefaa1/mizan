package app.mizan.treasury.internal;

import app.mizan.platform.jobs.JobHandler;
import app.mizan.treasury.EvaluateAccuracy;
import app.mizan.treasury.RunForecast;
import app.mizan.treasury.TreasuryJobs;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** Handlers of {@code treasury.run-forecast} and {@code treasury.evaluate-accuracy} (r2c 5.5, 5.6). */
@Configuration
class TreasuryJobHandlers {

    @Bean
    JobHandler treasuryRunForecastHandler(ForecastService forecasts, JsonMapper json) {
        return new JobHandler() {
            @Override
            public String type() {
                return TreasuryJobs.RUN_FORECAST;
            }

            @Override
            public void handle(tools.jackson.databind.JsonNode payload) {
                forecasts.runJob(json.treeToValue(payload, RunForecast.class).forecastRunId());
            }
        };
    }

    @Bean
    JobHandler treasuryEvaluateAccuracyHandler(ForecastService forecasts, JsonMapper json) {
        return new JobHandler() {
            @Override
            public String type() {
                return TreasuryJobs.EVALUATE_ACCURACY;
            }

            @Override
            public void handle(tools.jackson.databind.JsonNode payload) {
                forecasts.evaluateAccuracy(json.treeToValue(payload, EvaluateAccuracy.class).entityId());
            }
        };
    }
}
