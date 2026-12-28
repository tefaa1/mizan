package app.mizan.intake.internal.pipeline;

import app.mizan.intake.internal.pipeline.IntakeStore.FileRow;
import app.mizan.intake.internal.pipeline.IntakeStore.TemplateRow;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.platform.jobs.JobHandler;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * {@code intake.resume-waiting-files} (internal, docs/spec/intake.md 8.10 step 4): after an activation, every
 * NEEDS_MAPPING file of the template's fingerprint, in every entity of the tenant, moves to TEMPLATE_FOUND and is
 * processed again.
 */
@Component
public class ResumeWaitingFilesJob implements JobHandler {

    private final IntakePipeline pipeline;
    private final IntakeStore store;

    public ResumeWaitingFilesJob(IntakePipeline pipeline, IntakeStore store) {
        this.pipeline = pipeline;
        this.store = store;
    }

    @Override
    public String type() {
        return IntakePipeline.RESUME_WAITING_FILES;
    }

    @Override
    public void handle(JsonNode payload) {
        UUID templateId = UUID.fromString(payload.get("templateId").asString());
        TemplateRow template = store.findTemplate(templateId).orElse(null);
        if (template == null || template.state() != TemplateState.ACTIVE) {
            return;
        }
        UUID activatedBy = template.activatedBy();
        for (UUID fileId : store.lockWaitingFiles(template.fingerprint())) {
            FileRow file = store.findFile(fileId).orElseThrow();
            pipeline.templateFound(file, template, activatedBy, pipeline.clock().instant());
        }
    }
}
