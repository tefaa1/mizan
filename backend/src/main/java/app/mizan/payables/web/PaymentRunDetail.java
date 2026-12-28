package app.mizan.payables.web;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PaymentRunDetail(
        UUID id,
        String number,
        String state,
        UUID moneyAccountId,
        String currency,
        LocalDate proposedOn,
        LocalDate valueDate,
        int horizonBusinessDays,
        LocalDate horizonDate,
        long floorMinor,
        long projectedBalanceMinor,
        long totalMinor,
        long transferTotalMinor,
        long chequeTotalMinor,
        int paymentCount,
        JsonNode proposal,
        List<PaymentSummary> payments,
        JsonNode files,
        UUID preparedBy,
        UUID approvalRequestId,
        OffsetDateTime approvedAt,
        UUID releasedBy,
        LocalDate releasedOn,
        UUID currentFileDocumentId,
        String currentFileSha256,
        int version) {
}
