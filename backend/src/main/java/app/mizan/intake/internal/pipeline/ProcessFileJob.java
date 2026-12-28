package app.mizan.intake.internal.pipeline;

import app.mizan.intake.IntakeJobs;
import app.mizan.intake.ProcessFile;
import app.mizan.platform.jobs.JobHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code intake.process-file}: one pipeline step per run (docs/spec/intake.md 8.2). */
@Component
public class ProcessFileJob implements JobHandler {

    private final IntakePipeline pipeline;
    private final JsonMapper json;

    public ProcessFileJob(IntakePipeline pipeline, JsonMapper json) {
        this.pipeline = pipeline;
        this.json = json;
    }

    @Override
    public String type() {
        return IntakeJobs.PROCESS_FILE;
    }

    @Override
    public void handle(JsonNode payload) {
        pipeline.processFile(json.treeToValue(payload, ProcessFile.class).importFileId());
    }
}
