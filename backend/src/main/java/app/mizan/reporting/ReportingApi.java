package app.mizan.reporting;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Read-only figures of the reporting module for other code in the same process (the seed builder's story checks,
 * {@code SeedStoryIT}). Each call runs in its own read-only transaction (or joins the caller's) and needs a bound tenant
 * whose entity scope contains {@code entityId} (jobs and the seed builder: {@code EntityScope.runWithAll}).
 */
public interface ReportingApi {

    /** The cockpit of an entity as of a business date (null = the tenant's business date). */
    Cockpit cockpit(UUID entityId, LocalDate asOf);

    /**
     * The COD waterfall of an entity for a document-date window: {@code from} null = since the beginning (the to-date
     * waterfall, whose unexplained band is the cockpit's gap), {@code to} null = the tenant's business date.
     */
    WaterfallReport waterfall(UUID entityId, LocalDate from, LocalDate to);

    /** Open Cash-at-courier items by business-day age as of a business date (null = the business date). */
    CashAtCourierAging cashAtCourierAging(UUID entityId, LocalDate asOf);

    /** The rows of {@code reporting.v_waterfall_check} of an entity: total minus the sum of the bands per window. */
    List<WaterfallCheck> waterfallChecks(UUID entityId);
}
