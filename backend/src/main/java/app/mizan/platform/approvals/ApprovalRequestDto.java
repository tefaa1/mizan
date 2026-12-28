package app.mizan.platform.approvals;

import app.mizan.platform.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * An approval request as the approvals inbox shows it ({@code GET /api/approval-requests}).
 *
 * @param makerName     display name of the maker
 * @param version       optimistic-concurrency version: send it back in {@code If-Match} with a decision
 * @param nextLevel     the level that decides next; null unless PENDING
 * @param decidableByMe true when the caller may decide the next level: not the maker, no earlier decision on this
 *                      request, and a valid grant with the level's permission for the entity and amount
 * @param decisions     decisions so far, by level
 */
public record ApprovalRequestDto(UUID id, UUID entityId, String subjectType, UUID subjectId, UUID makerId,
        String makerName, Money amount, UUID policyId, Integer policyVersion, int requiredLevels, int currentLevel,
        ApprovalState state, String summary, JsonNode payload, Instant createdAt, Instant decidedAt, int version,
        NextLevel nextLevel, boolean decidableByMe, List<DecisionDto> decisions, UUID partyId, String category,
        LocalDate escalatedOn, int remindersSent) {

    /** The next level to decide and the permission it needs. */
    public record NextLevel(int level, String permission, Long maxAmountMinor, String kind, List<String> evidence,
            boolean stepUp) {
    }

    /** A decision on one level. */
    public record DecisionDto(int level, UUID decidedBy, String decidedByName, ApprovalDecision decision, String reason,
            Instant decidedAt, JsonNode evidence) {
    }
}
