package app.mizan.platform.time;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Reacts to the demo clock moving forward (detectors on the business date, overdue checks). Implementations are
 * Spring beans of any module; the platform calls every one of them from the job {@code platform.clock-advanced}, in one
 * transaction, with the tenant and all of its entities bound. Delivery is at-least-once: if any listener fails, the job
 * is retried and every listener runs again, so listeners must be idempotent (or enqueue their own idempotent job).
 */
public interface ClockAdvanceListener {

    /** The tenant's business date moved from {@code from} to {@code to} (to is after from). */
    void onAdvanced(UUID tenantId, LocalDate from, LocalDate to);
}
