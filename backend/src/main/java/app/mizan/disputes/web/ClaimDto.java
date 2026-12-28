package app.mizan.disputes.web;

import app.mizan.disputes.ClaimState;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A claim with its lines and recoveries (Claim detail, screen 15). Every command on a claim answers with this, and the
 * response carries {@code ETag: "<version>"}. Amounts are minor units of {@code currency}.
 *
 * @param claimableMinor         total claimed on the lines the claim holds
 * @param acceptedMinor          total the provider accepted
 * @param recoveredMinor         total allocated from the claim's recoveries
 * @param responseDueOn          when the provider's response is due (escalation after it)
 * @param providerReference      the provider's ticket, e.g. {@code SWC-2026-1187}
 * @param digits                 digits of the evidence pack, frozen at submission
 * @param recipientEmail         where the claim e-mail was queued (simulated outbox)
 * @param evidencePackDocumentId the EVIDENCE_PACK document stored at submission
 * @param evidenceCsvDocumentId  the EVIDENCE_CSV document stored at submission (attached to the e-mail)
 * @param emailDocumentId        the queued EMAIL document
 * @param version                optimistic concurrency version ({@code If-Match: "<version>"})
 */
public record ClaimDto(
        UUID id,
        String number,
        UUID providerPartyId,
        String providerCode,
        String providerNameEn,
        String providerNameAr,
        ClaimState state,
        String currency,
        LocalDate periodStart,
        LocalDate periodEnd,
        long claimableMinor,
        long acceptedMinor,
        long recoveredMinor,
        LocalDate createdOn,
        LocalDate submittedOn,
        LocalDate acknowledgedOn,
        LocalDate respondedOn,
        LocalDate escalatedOn,
        LocalDate settledOn,
        LocalDate closedOn,
        LocalDate withdrawnOn,
        LocalDate responseDueOn,
        String providerReference,
        EvidenceDigits digits,
        String recipientEmail,
        UUID evidencePackDocumentId,
        UUID evidenceCsvDocumentId,
        UUID emailDocumentId,
        String note,
        String withdrawalReason,
        List<ClaimLineDto> lines,
        List<RecoveryDto> recoveries,
        int version) {
}
