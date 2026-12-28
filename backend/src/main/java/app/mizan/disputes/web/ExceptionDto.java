package app.mizan.disputes.web;

import app.mizan.disputes.ExceptionState;
import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.RecoveryComponent;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * An exception as the Exceptions screen (14) shows it. Amounts are minor units of {@code currency}.
 *
 * @param providerCode           the provider's party code, e.g. {@code NILE}
 * @param statementLineIds       intake statement lines cited as evidence
 * @param residualMinor          exposure not yet recovered or written off
 * @param liabilityRule          rule applied to the claimable amount: FULL_EXPOSURE, DECLARED_VALUE_CAPPED, ...
 * @param liabilityCapMinor      the rule's cap, if it has one
 * @param capped                 true when the cap reduced the claimable amount below the exposure
 * @param businessDaysToDeadline business days from today to the deadline on the exception's calendar (negative when
 *                               past); the expiring queue lists OPEN and IN_CLAIM exceptions with 0..N
 * @param claimId                the claim currently holding the exception, if any
 * @param claimNumber            that claim's number
 * @param expiredOn              set once the exception expired, also while a write-off follows
 * @param writeOffRequestedMinor amount of the pending or approved write-off
 * @param writeOffApprovalId     the WRITE_OFF approval request, if any
 * @param summaryEn              one-line description (from the evidence, else generated)
 * @param summaryAr              the same in Arabic
 * @param version                optimistic concurrency version: send it back as {@code If-Match: "<version>"}
 */
public record ExceptionDto(
        UUID id,
        ExceptionType type,
        ExceptionState state,
        UUID providerPartyId,
        String providerCode,
        UUID shipmentId,
        String awb,
        UUID statementId,
        List<UUID> statementLineIds,
        String evidenceKey,
        RecoveryComponent component,
        String feeType,
        String currency,
        long exposureMinor,
        long claimableMinor,
        long recoveredMinor,
        long writtenOffMinor,
        long residualMinor,
        String liabilityRule,
        Long liabilityCapMinor,
        boolean capped,
        LocalDate triggerDate,
        LocalDate deadlineDate,
        int businessDaysToDeadline,
        UUID claimId,
        String claimNumber,
        LocalDate raisedOn,
        String dismissalReason,
        LocalDate dismissedOn,
        LocalDate expiredOn,
        Long writeOffRequestedMinor,
        UUID writeOffApprovalId,
        String summaryEn,
        String summaryAr,
        int version) {
}
