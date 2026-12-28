package app.mizan.banking.web;

import app.mizan.banking.MatchActorKind;
import app.mizan.banking.MatchGroupState;
import app.mizan.banking.MatchStrategyKind;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * A match group with its bank lines, allocations and the caller's possible actions ({@code GET /api/match-groups/{id}},
 * also the answer of every match-group command). The response carries {@code ETag: "<version>"}.
 *
 * @param amountMinor          signed sum of the bank lines (+ = money in)
 * @param allocatedMinor       signed sum of the allocations
 * @param differenceMinor      amountMinor - allocatedMinor, posted to differenceAccountKey
 * @param toleranceMinor       contract tolerance that applied
 * @param ruleVersion          matching configuration that proposed it (RULE, AI), null for HUMAN
 * @param searchComplete       false when the candidate cap or time budget cut the search
 * @param evidence             why it was proposed (strategy inputs, business-day distances, scores)
 * @param approvalRequestId    the MATCH approval request to decide (null while ambiguous)
 * @param approvalVersion      that request's version, the If-Match of its decision (null when none is pending)
 * @param items              every member as stored (BANK_LINE and OPEN_ITEM sides), for clients that read the raw
 *                           group
 * @param aiCorrelationId     AI proposals: the trace of the run that suggested it, else null
 * @param aiEvidence          AI proposals: match type, verbatim quotes and Java's explanation, else null
 */
public record MatchGroupDto(
        UUID id,
        UUID moneyAccountId,
        MatchGroupState state,
        MatchActorKind actorKind,
        MatchStrategyKind strategy,
        String ruleVersion,
        boolean ambiguous,
        boolean searchComplete,
        String currency,
        long amountMinor,
        long allocatedMinor,
        long differenceMinor,
        String differenceAccountKey,
        long toleranceMinor,
        LocalDate valueDate,
        List<MatchBankLineDto> bankLines,
        List<MatchAllocationDto> allocations,
        List<MatchAlternativeDto> alternatives,
        JsonNode evidence,
        String note,
        UUID proposedBy,
        Instant proposedAt,
        UUID approvalRequestId,
        Integer approvalVersion,
        UUID approvedBy,
        Instant approvedAt,
        UUID rejectedBy,
        Instant rejectedAt,
        String rejectionReason,
        UUID reversedBy,
        Instant reversedAt,
        String reversalReason,
        UUID claimedBy,
        Instant claimExpiresAt,
        int version,
        MatchGroupActionsDto actions,
        List<MatchItemDto> items,
        UUID aiCorrelationId,
        JsonNode aiEvidence) {
}
