package app.mizan.intake;

import java.util.Objects;
import java.util.UUID;

/**
 * Payload of {@code intake.process-file} (SPEC 4.2): run the pipeline of one import file from its current state.
 * Enqueued with {@code enqueueOnce(PROCESS_FILE, importFileId.toString(), payload)} on upload and when a template
 * activation releases a NEEDS_MAPPING file.
 *
 * @param importFileId the import file
 */
public record ProcessFile(UUID importFileId) {

    public ProcessFile {
        Objects.requireNonNull(importFileId, "importFileId");
    }
}
