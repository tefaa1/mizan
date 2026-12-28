package app.mizan.intake.ai;

import java.time.Duration;
import java.util.Optional;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.platform.jobs.JobHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code intake.draft-template}: one AI draft of a file. */
@Component
@ConditionalOnAiEnabled
public class DraftTemplateJob implements JobHandler {

    private final TemplateDraftService service;
    private final JsonMapper json;

    public DraftTemplateJob(TemplateDraftService service, JsonMapper json) {
        this.service = service;
        this.json = json;
    }

    @Override
    public String type() {
        return DraftTemplate.TYPE;
    }

    @Override
    public Optional<Duration> lease() {
        return Optional.of(service.lease());
    }

    @Override
    public void handle(JsonNode payload) {
        service.run(json.treeToValue(payload, DraftTemplate.class));
    }
}
