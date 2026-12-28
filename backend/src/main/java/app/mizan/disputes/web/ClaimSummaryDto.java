package app.mizan.disputes.web;

import app.mizan.disputes.ClaimState;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A row of the claims list. Amounts are minor units of {@code currency}.
 *
 * @param claimableMinor total claimed on the lines the claim holds
 * @param acceptedMinor  total the provider accepted
 * @param recoveredMinor total allocated from the claim's recoveries
 * @param responseDueOn  when the provider's response is due (escalation after it)
 * @param version        optimistic concurrency version ({@code If-Match: "<version>"})
 */
public record ClaimSummaryDto(
        UUID id,
        String number,
        UUID providerPartyId,
        String providerCode,
        ClaimState state,
        String currency,
        LocalDate periodStart,
        LocalDate periodEnd,
        int lineCount,
        long claimableMinor,
        long acceptedMinor,
        long recoveredMinor,
        LocalDate createdOn,
        LocalDate submittedOn,
        LocalDate acknowledgedOn,
        LocalDate responseDueOn,
        int version) {
}
