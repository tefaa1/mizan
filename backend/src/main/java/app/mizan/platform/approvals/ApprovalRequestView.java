package app.mizan.platform.approvals;

import app.mizan.platform.money.Money;
import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * An approval request as handlers and the inbox see it.
 *
 * @param amount        null when the request has no amount
 * @param currentLevel  levels approved so far
 * @param version       optimistic concurrency version ({@code If-Match} of the decision endpoint)
 */
public record ApprovalRequestView(
        UUID id,
        UUID entityId,
        String subjectType,
        UUID subjectId,
        UUID makerId,
        Money amount,
        UUID policyId,
        Integer policyVersion,
        int requiredLevels,
        int currentLevel,
        ApprovalState state,
        String summary,
        JsonNode payload,
        Instant createdAt,
        Instant decidedAt,
        int version,
        UUID partyId,
        String category) {
}
