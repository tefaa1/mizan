package app.mizan.banking.internal;

import app.mizan.banking.AutoMatchJob;
import app.mizan.banking.BankingJobs;
import app.mizan.platform.jobs.JobHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code banking.auto-match} (docs/spec/banking.md 6.2): one engine chunk over an account's UNMATCHED lines. */
@Component
class AutoMatchJobHandler implements JobHandler {

    private final JsonMapper json;
    private final MatchingService matching;

    AutoMatchJobHandler(JsonMapper json, MatchingService matching) {
        this.json = json;
        this.matching = matching;
    }

    @Override
    public String type() {
        return BankingJobs.AUTO_MATCH;
    }

    @Override
    public void handle(JsonNode payload) {
        AutoMatchJob job = json.treeToValue(payload, AutoMatchJob.class);
        matching.autoMatch(job.entityId(), job.moneyAccountId());
    }
}
