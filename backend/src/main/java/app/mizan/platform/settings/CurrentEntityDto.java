package app.mizan.platform.settings;

import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.LegalEntity;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /api/entities/current}: the request's entity (header {@code X-Mizan-Entity}, else the primary one), its
 * business calendar, the business date and the active approval matrix (settings screen 23).
 *
 * <p>The members after {@code approvalMatrix} repeat the entity's identity at the top level, the shape the app shell
 * reads (SPEC 5.1), plus the workspace's AI flag.
 *
 * @param entity             the legal entity in full
 * @param businessDate       the business date of the workspace (AppClock)
 * @param calendar           the entity's business calendar
 * @param approvalMatrix     the approval policies in force on the business date
 * @param id                 the entity's id ({@code entity.id})
 * @param code               the entity's code ({@code entity.code})
 * @param nameEn             English name ({@code entity.nameEn})
 * @param nameAr             Arabic name ({@code entity.nameAr})
 * @param functionalCurrency ISO 4217 code ({@code entity.functionalCurrency})
 * @param timeZone           IANA zone of the business date ({@code entity.timeZone})
 * @param mode               FINANCE_OPS or BOOKS ({@code entity.mode})
 * @param aiEnabled          the workspace's AI flag ({@code tenant.ai_enabled}, default false), read-only here; AI
 *                           features also need the AI switch on ({@code GET /api/meta/ai}), which R1 and R2 keep off
 *                           (ADR-014)
 */
public record CurrentEntityDto(LegalEntity entity, LocalDate businessDate, Calendar calendar,
        List<ApprovalPolicySummary> approvalMatrix, UUID id, String code, String nameEn, String nameAr,
        String functionalCurrency, String timeZone, EntityMode mode, boolean aiEnabled) {

    /** The view of {@code entity}, its top-level identity members taken from it. */
    public static CurrentEntityDto of(LegalEntity entity, LocalDate businessDate, Calendar calendar,
            List<ApprovalPolicySummary> approvalMatrix, boolean aiEnabled) {
        return new CurrentEntityDto(entity, businessDate, calendar, approvalMatrix, entity.id(), entity.code(),
                entity.nameEn(), entity.nameAr(), entity.functionalCurrency(), entity.timeZone(), entity.mode(),
                aiEnabled);
    }

    /** The entity's business calendar; weekend days are ISO (1 = Monday ... 7 = Sunday). */
    public record Calendar(UUID id, String code, String nameEn, String nameAr, List<Integer> weekendDays,
            List<Holiday> holidays, String verifyNote) {
    }

    public record Holiday(LocalDate date, String nameEn, String nameAr) {
    }

    /** One subject type's policy in force on the business date. */
    public record ApprovalPolicySummary(UUID policyId, String subjectType, int version, LocalDate effectiveFrom,
            LocalDate effectiveTo, String state, JsonNode rules) {
    }
}
