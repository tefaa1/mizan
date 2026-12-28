package app.mizan.close.web;

import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md), typed by lane CLS (r2b 6.4).
 */
public record ProcedureResult(
        String procedure,
        UUID taskId,
        String taskState,
        JsonNode summary,
        List<String> eventKeys,
        boolean alreadyPosted,
        UUID approvalRequestId,
        List<CheckRun> checks) {

    /** One check of a CHECKS run. */
    public record CheckRun(String checkKey, String status, long violations, List<CloseTaskDto.Evidence> evidence) {
    }
}
