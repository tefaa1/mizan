package app.mizan.tax.web;

import java.time.LocalDate;
import java.util.UUID;

/**
 * 202 answer of a sync request (r2a T2 {@code SyncAccepted}); {@code jobId} is null and {@code status}
 * {@code ALREADY_QUEUED} when a sync of the entity and direction was already waiting or running.
 *
 * <p>Contract record of the R2 contracts phase: members after {@code status} were added by lane TAX.
 */
public record EInvoiceSyncAccepted(
        UUID jobId,
        String status,
        String direction,
        LocalDate fromDate,
        LocalDate toDate) {
}
