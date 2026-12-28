package app.mizan.postingrules;

import app.mizan.ledger.LedgerJobs;
import java.util.Set;

/**
 * The event types whose posting enqueues {@code profitability.events-posted} (r2c 5). The list lives in
 * {@link LedgerJobs#PROFITABILITY_EVENT_TYPES} because the posting worker that enqueues the job is the ledger's
 * (postingrules depends on the ledger, not the other way round).
 */
public final class ProfitabilityFeed {

    public static final Set<String> EVENT_TYPES = LedgerJobs.PROFITABILITY_EVENT_TYPES;

    private ProfitabilityFeed() {
    }
}
