package app.mizan.postingrules.web;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PostingRulesetDetail(
        UUID id,
        String code,
        int versionNo,
        String kind,
        String purpose,
        String state,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        JsonNode definition,
        String definitionSha256,
        UUID basedOnId,
        JsonNode simulation,
        String simulatedDefinitionSha256,
        UUID simulatedPeriodId,
        OffsetDateTime simulatedAt,
        String proposalReason,
        UUID proposedBy,
        OffsetDateTime proposedAt,
        UUID approvalRequestId,
        int version,
        JsonNode simulationResult) {
}
