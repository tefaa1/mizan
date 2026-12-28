package app.mizan.intake.ai;

import java.util.UUID;

/** Payload of the job {@value #TYPE}. */
public record DraftTemplate(UUID importFileId, UUID correlationId, UUID requestedBy) {

    public static final String TYPE = "intake.draft-template";
}
