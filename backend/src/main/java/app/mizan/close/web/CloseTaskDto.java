package app.mizan.close.web;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md), typed by lane CLS (r2b 6.4).
 */
public record CloseTaskDto(
        UUID id,
        String taskKey,
        String kind,
        String checkKey,
        String procedure,
        String nameEn,
        String nameAr,
        int ordinal,
        boolean required,
        String severity,
        LocalDate dueOn,
        String ownerRole,
        String state,
        LastCheck lastCheck,
        UUID waiverApprovalId,
        String note,
        int version,
        JsonNode data,
        Waiver waiver,
        UUID completedBy,
        Instant completedAt,
        String blockedReason) {

    /** The latest run of a CHECK task (null before the first run). */
    public record LastCheck(String status, Long violations, List<Evidence> evidence, Instant checkedAt,
            UUID checkedBy) {
    }

    /** {@code kind}: BANK_LINE, STATEMENT, OPEN_ITEM, BUSINESS_EVENT, JOURNAL, ACCOUNT, FINDING, FEE_INVOICE, APPROVAL. */
    public record Evidence(String kind, String id, String label, Long amountMinor) {
    }

    /** {@code state} is the CLOSE_WAIVER request's state. */
    public record Waiver(UUID approvalRequestId, String reason, String state) {
    }
}
