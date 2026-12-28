package app.mizan.banking.ai;

import java.time.Duration;
import java.util.Optional;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.banking.BankingJobs;
import app.mizan.platform.jobs.JobHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code banking.suggest-matches}: one suggestion batch. */
@Component
@ConditionalOnAiEnabled
class SuggestMatchesJobHandler implements JobHandler {

    private final JsonMapper json;
    private final MatchSuggestionService suggestions;

    SuggestMatchesJobHandler(JsonMapper json, MatchSuggestionService suggestions) {
        this.json = json;
        this.suggestions = suggestions;
    }

    @Override
    public String type() {
        return BankingJobs.SUGGEST_MATCHES;
    }

    @Override
    public Optional<Duration> lease() {
        return Optional.of(suggestions.lease());
    }

    @Override
    public void handle(JsonNode payload) {
        suggestions.run(json.treeToValue(payload, MatchSuggestionService.Job.class));
    }
}
