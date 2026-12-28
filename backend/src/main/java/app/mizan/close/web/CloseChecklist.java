package app.mizan.close.web;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md), typed by lane CLS (r2b 6.4).
 */
public record CloseChecklist(
        Period period,
        List<CloseTaskDto> tasks,
        Readiness readiness,
        LatePostings latePostings) {

    /** The period header. */
    public record Period(UUID id, String code, LocalDate start, LocalDate end, String status, int version,
            boolean isLatestClosed, int closeCount, Instant closedAt) {
    }

    /** Whether soft close and close may proceed, with the tasks that block them. */
    public record Readiness(Gate softClose, Gate close) {
    }

    public record Gate(boolean ready, List<Blocker> blockers) {
    }

    /** {@code taskKey} is a task key, or {@code period.earlier_period_not_closed}. */
    public record Blocker(String taskKey, String state, String lastCheckStatus) {
    }

    public record LatePostings(long count, long amountMinor) {
    }
}
