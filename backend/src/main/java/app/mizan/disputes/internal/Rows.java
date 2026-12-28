package app.mizan.disputes.internal;

import app.mizan.disputes.ClaimLineDecision;
import app.mizan.disputes.ClaimState;
import app.mizan.disputes.ExceptionState;
import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.RecoveryComponent;
import app.mizan.disputes.RecoveryKind;
import app.mizan.disputes.RecoveryState;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** The rows of the five disputes tables as the services read them (docs/spec/disputes.md section 3). */
final class Rows {

    private Rows() {
    }

    /** {@code disputes.exception_item}. */
    record ExceptionRow(UUID id, UUID entityId, ExceptionType type, ExceptionState state, String evidenceKey,
            UUID providerPartyId, UUID shipmentId, String awb, UUID statementId, List<UUID> statementLineIds,
            RecoveryComponent component, String feeType, String currency, long exposureMinor, long exposureVatMinor,
            long claimableMinor, long recoveredMinor, long writtenOffMinor, JsonNode liabilityRule, UUID contractId,
            Integer contractVersion, UUID calendarId, int claimWindowBd, LocalDate triggerDate, LocalDate deadlineDate,
            LocalDate raisedOn, JsonNode evidence, String dismissalReason, UUID dismissedBy, LocalDate dismissedOn,
            LocalDate expiredOn, LocalDate recoveredOn, ExceptionState writeOffPriorState, Long writeOffRequestedMinor,
            String writeOffReason, UUID writeOffRequestedBy, LocalDate writeOffRequestedOn, UUID writeOffApprovalId,
            LocalDate writtenOffOn, int version) {

        /** What is neither recovered nor written off. */
        long residualMinor() {
            return exposureMinor - recoveredMinor - writtenOffMinor;
        }

        /** What a claim may still ask for. */
        long claimableLeftMinor() {
            return claimableMinor - recoveredMinor;
        }

        /** The AWB, else the evidence key: how summaries and e-mails name the exception. */
        String label() {
            return awb != null ? awb : evidenceKey;
        }
    }

    /** {@code disputes.claim}. */
    record ClaimRow(UUID id, UUID entityId, String number, UUID providerPartyId, ClaimState state, String currency,
            LocalDate periodStart, LocalDate periodEnd, LocalDate createdOn, LocalDate submittedOn,
            LocalDate acknowledgedOn, LocalDate respondedOn, LocalDate escalatedOn, LocalDate settledOn,
            LocalDate closedOn, LocalDate withdrawnOn, Integer responseTimeBd, LocalDate responseDueOn,
            String providerReference, String digits, String recipientEmail, UUID evidencePackDocumentId,
            UUID evidenceCsvDocumentId, UUID emailDocumentId, String note, String withdrawalReason, UUID createdBy,
            int version) {
    }

    /** {@code disputes.claim_line}. */
    record LineRow(UUID id, UUID claimId, UUID exceptionId, int lineNo, String released, LocalDate releasedOn,
            long claimedMinor, ClaimLineDecision decision, long acceptedMinor, String reasonCode, LocalDate decidedOn,
            String decisionSource, UUID responseStatementId, UUID responseLineId, UUID rejectionAcceptedBy,
            LocalDate rejectionAcceptedOn, String rejectionNote) {

        boolean held() {
            return released == null;
        }

        boolean decided() {
            return decision != null;
        }

        boolean refusalAccepted() {
            return rejectionAcceptedOn != null;
        }
    }

    /** {@code disputes.recovery}. */
    record RecoveryRow(UUID id, UUID entityId, UUID claimId, UUID providerPartyId, RecoveryKind kind,
            RecoveryState state, String documentNumber, LocalDate documentDate, String currency, long netMinor,
            long vatMinor, long amountMinor, long allocatedMinor, String receivableKey, UUID statementId,
            UUID statementLineId, UUID attachmentDocumentId, JsonNode proposedAllocations, UUID approvalRequestId,
            LocalDate recordedOn, UUID recordedBy, String note, int version) {
    }

    /** {@code disputes.recovery_allocation}. */
    record AllocationRow(UUID id, UUID recoveryId, UUID claimId, UUID exceptionId, long amountMinor, long vatMinor,
            LocalDate allocatedOn) {
    }
}
