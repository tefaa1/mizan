package app.mizan.profitability;

/** Job types handled by profitability (docs/spec/r2c.md 5). */
public final class ProfitabilityJobs {

    /** Payload {@code commerce.OrdersChanged}. */
    public static final String ORDERS_CHANGED = "profitability.orders-changed";
    /** Payload {@code ledger.EventsPosted}. */
    public static final String EVENTS_POSTED = "profitability.events-posted";
    /** Payload {@code intake.StatementPublished} (kind AD_SPEND). */
    public static final String PROCESS_AD_SPEND = "profitability.process-ad-spend";
    /** Payload {@code intake.StatementPosted}: a statement's charges became ACTUAL. */
    public static final String STATEMENT_POSTED = "profitability.statement-posted";
    /** Payload {@link RebuildMargins}. */
    public static final String REBUILD = "profitability.rebuild";

    private ProfitabilityJobs() {
    }
}
