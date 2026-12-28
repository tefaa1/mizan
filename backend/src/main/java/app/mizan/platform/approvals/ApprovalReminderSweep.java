package app.mizan.platform.approvals;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Job payload of {@code platform.approval-reminders} (r2a 5.1).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record ApprovalReminderSweep(
        UUID tenantId,
        LocalDate businessDate) {
}
