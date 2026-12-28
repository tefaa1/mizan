package app.mizan.disputes.web;

import app.mizan.disputes.ClaimLineDecision;
import app.mizan.disputes.ExceptionState;
import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.RecoveryComponent;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A line of a claim (Claim detail, screen 15). Amounts are minor units of the claim's currency.
 *
 * @param exposureMinor         the exception's exposure
 * @param claimedMinor          amount claimed (the exception's claimable amount)
 * @param capped                true when the liability cap made the claimed amount smaller than the exposure ("caps
 *                              show", R1 tour step 10)
 * @param liabilityCapMinor     the cap, if the rule has one
 * @param decision              the provider's decision; null while awaited
 * @param recoveredMinor        recovered so far on the exception
 * @param rejectionAcceptedOn   set once the finance manager accepted a rejected or partial decision
 * @param released              null while the line holds its exception; REMOVED or WITHDRAWN otherwise
 * @param claimableMinor        the exception's claimable amount after its liability rule (added in the build phase)
 */
public record ClaimLineDto(
        int lineNo,
        UUID exceptionId,
        ExceptionType exceptionType,
        ExceptionState exceptionState,
        String awb,
        String evidenceKey,
        RecoveryComponent component,
        String feeType,
        LocalDate triggerDate,
        LocalDate deadlineDate,
        long exposureMinor,
        long claimedMinor,
        boolean capped,
        Long liabilityCapMinor,
        ClaimLineDecision decision,
        long acceptedMinor,
        long recoveredMinor,
        String reasonCode,
        LocalDate decidedOn,
        LocalDate rejectionAcceptedOn,
        UUID rejectionAcceptedBy,
        String released,
        long claimableMinor) {
}
