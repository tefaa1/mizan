package app.mizan.banking;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** A match group with its members ({@code banking.v_match_group} + {@code banking.v_match_item}). */
public record MatchGroupView(
        UUID id,
        UUID entityId,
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
        List<MatchItemView> items,
        JsonNode alternatives,
        JsonNode evidence,
        String note,
        UUID proposedBy,
        Instant proposedAt,
        UUID approvalRequestId,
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
        int version) {

    public MatchGroupView {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
