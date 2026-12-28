package app.mizan.intake.web;

import app.mizan.intake.ImportFileState;
import java.util.Objects;
import java.util.UUID;

/**
 * Payload of the SSE topic {@value #TOPIC} (SPEC 2.9, 5.4): {@code {fileId, state, step, progress}}, event type
 * {@value #EVENT_TYPE}, published after commit at every pipeline step of a file. Subscribers need {@code intake:read}.
 *
 * @param fileId   the import file
 * @param state    its state after the step
 * @param step     the step that ran
 * @param progress 0-100 within the file's pipeline
 */
public record IngestionProgress(UUID fileId, ImportFileState state, Step step, int progress) {

    public static final String TOPIC = "ingestion";
    public static final String EVENT_TYPE = "file";

    /**
     * The SSE event name the hub sends: {@code ingestion.file} ({@code topic.type}, like {@code clock.changed}), so a
     * client can filter on the {@code ingestion.} prefix.
     */
    public static final String EVENT_NAME = TOPIC + "." + EVENT_TYPE;

    /** Pipeline steps, in order. */
    public enum Step {
        UPLOAD,
        SCAN,
        TEMPLATE_LOOKUP,
        PARSE,
        ORACLE,
        PUBLISH
    }

    public IngestionProgress {
        Objects.requireNonNull(fileId, "fileId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(step, "step");
        if (progress < 0 || progress > 100) {
            throw new IllegalArgumentException("progress is 0-100, was " + progress);
        }
    }
}
