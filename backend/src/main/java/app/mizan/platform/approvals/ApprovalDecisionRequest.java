package app.mizan.platform.approvals;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

/**
 * A decision on the next level (SPEC 3.1; r2a 6.3): {@code RETURN} sends it back for information; {@code evidence} is
 * required on a VERIFY level ({@code {callBackNumber, calledAt, contactName?, note?}}).
 */
public record ApprovalDecisionRequest(@NotNull ApprovalDecision decision, @Size(max = 2000) String reason,
        JsonNode evidence) {
}
