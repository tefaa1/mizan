package app.mizan.settlement.web;

import java.time.Instant;
import java.util.UUID;

/**
 * Result of a footing decision.
 *
 * @param statementState    the statement state the decision requested (intake applies it through its job)
 * @param postedLineCount   lines moved HELD -> POSTED (0 for AWAIT_REISSUE)
 */
public record FootingDecisionResponse(
        UUID statementId,
        FootingDecision decision,
        String statementState,
        int postedLineCount,
        UUID decidedBy,
        Instant decidedAt) {
}
