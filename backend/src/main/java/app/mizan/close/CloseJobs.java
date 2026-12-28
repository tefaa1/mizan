package app.mizan.close;

/** Job types handled or enqueued by close (docs/spec/r2b.md 5). */
public final class CloseJobs {

    /** Handled by close: payload {@link RunChecks}. */
    public static final String RUN_CHECKS = "close.run-checks";

    /** Handled by close: payload {@code intake.StatementPublished} of a STOCK_SNAPSHOT statement. */
    public static final String PROCESS_STOCK_SNAPSHOT = "close.process-stock-snapshot";

    /** Handled by settlement: payload {@code settlement.AccrueExpectedFees}. */
    public static final String SETTLEMENT_ACCRUE_EXPECTED_FEES = "settlement.accrue-expected-fees";

    /** Handled by banking: payload {@code banking.ReconcilePeriod}. */
    public static final String BANKING_RECONCILE_PERIOD = "banking.reconcile-period";

    private CloseJobs() {
    }
}
