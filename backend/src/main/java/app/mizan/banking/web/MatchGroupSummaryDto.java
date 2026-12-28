package app.mizan.banking.web;

import app.mizan.banking.MatchActorKind;
import app.mizan.banking.MatchGroupState;
import app.mizan.banking.MatchStrategyKind;
import java.time.Instant;
import java.util.UUID;

/** The live match group of a bank line, as the workbench list shows it (lease included). */
public record MatchGroupSummaryDto(
        UUID id,
        MatchGroupState state,
        MatchActorKind actorKind,
        MatchStrategyKind strategy,
        boolean ambiguous,
        long differenceMinor,
        UUID proposedBy,
        UUID claimedBy,
        Instant claimExpiresAt,
        int version) {
}
