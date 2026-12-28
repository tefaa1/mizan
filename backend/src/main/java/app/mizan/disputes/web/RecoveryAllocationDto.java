package app.mizan.disputes.web;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Part of a recovery applied (or, for a pending lump sum, proposed) to one exception of the claim.
 *
 * @param amountMinor amount, VAT included, in minor units of the claim's currency
 * @param vatMinor    its VAT part (fee lines)
 * @param allocatedOn business date of the allocation; null for a proposal
 */
public record RecoveryAllocationDto(
        UUID exceptionId,
        String awb,
        long amountMinor,
        long vatMinor,
        LocalDate allocatedOn) {
}
