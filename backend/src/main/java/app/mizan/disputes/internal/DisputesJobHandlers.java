package app.mizan.disputes.internal;

import app.mizan.disputes.Detect;
import app.mizan.disputes.DisputesJobs;
import app.mizan.disputes.RaiseExceptions;
import app.mizan.intake.StatementPublished;
import app.mizan.platform.entity.GoLiveState;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.time.ClockAdvanceListener;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The three job handlers and the clock listener of the module (docs/spec/disputes.md section 11). Handlers run with
 * the job's tenant and all of its entities bound.
 */
@Configuration(proxyBeanMethods = false)
class DisputesJobHandlers {

    private static final Logger log = LoggerFactory.getLogger(DisputesJobHandlers.class);

    /** Wakes the detectors for the business date (deduplicated per date). */
    static void enqueueDetect(JobQueue jobs, LocalDate asOf) {
        Detect detect = new Detect(asOf);
        jobs.enqueueOnce(DisputesJobs.DETECT, detect.dedupeKey(), detect);
    }

    /**
     * Raises the drafts, then wakes the detectors for the business date when something new was raised on an entity
     * whose go-live has POSTED (D-TOUR-1 in disputes.md 17): the detectors read the ledger's opening CASH_AT_COURIER
     * items, which exist only then, and a statement that raised exceptions is the moment a remittance has been read.
     * Before go-live (the seed build, which runs the detectors itself once every statement is in) nothing is
     * enqueued, so a half-imported statement history never raises a DELIVERED_NOT_REMITTED by mistake.
     */
    @Bean
    JobHandler disputesRaiseExceptionsJob(ExceptionsService exceptions, JsonMapper json, JobQueue jobs,
            LegalEntities entities, AppClock clock) {
        return new JobHandler() {
            @Override
            public String type() {
                return DisputesJobs.RAISE_EXCEPTIONS;
            }

            @Override
            public void handle(JsonNode payload) {
                RaiseExceptions raise = json.treeToValue(payload, RaiseExceptions.class);
                ExceptionsService.RaiseResult result = exceptions.raise(raise.drafts());
                log.info("disputes.raise-exceptions: {} raised, {} duplicates", result.raised().size(),
                        result.duplicates());
                boolean live = !result.raised().isEmpty() && raise.drafts().stream()
                        .map(draft -> draft.entityId()).filter(Objects::nonNull).distinct()
                        .anyMatch(entityId -> entities.find(entityId)
                                .map(entity -> entity.goLiveState() == GoLiveState.POSTED).orElse(false));
                if (live) {
                    enqueueDetect(jobs, clock.today());
                }
            }
        };
    }

    @Bean
    JobHandler disputesProcessResponseJob(ClaimsService claims, JsonMapper json) {
        return new JobHandler() {
            @Override
            public String type() {
                return DisputesJobs.PROCESS_RESPONSE;
            }

            @Override
            public void handle(JsonNode payload) {
                UUID statementId = payload.hasNonNull("statementId")
                        ? UUID.fromString(payload.get("statementId").asString())
                        : json.treeToValue(payload, StatementPublished.class).statementId();
                int decided = claims.applyResponse(statementId);
                log.info("disputes.process-response: {} lines decided from statement {}", decided, statementId);
            }
        };
    }

    @Bean
    JobHandler disputesDetectJob(Detectors detectors, JsonMapper json) {
        return new JobHandler() {
            @Override
            public String type() {
                return DisputesJobs.DETECT;
            }

            @Override
            public void handle(JsonNode payload) {
                Detect detect = json.treeToValue(payload, Detect.class);
                Detectors.Result result = detectors.detect(detect.asOf());
                log.info("disputes.detect as of {}: {}", detect.asOf(), result);
            }
        };
    }

    @Bean
    ClockAdvanceListener disputesClockListener(JobQueue jobs) {
        return (tenantId, from, to) -> enqueueDetect(jobs, to);
    }
}
