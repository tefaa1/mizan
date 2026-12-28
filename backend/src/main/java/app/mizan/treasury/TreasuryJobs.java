package app.mizan.treasury;

/** Job types of treasury (r2c 5). */
public final class TreasuryJobs {

    /** Payload {@link RunForecast}. */
    public static final String RUN_FORECAST = "treasury.run-forecast";
    /** Payload {@link EvaluateAccuracy}. */
    public static final String EVALUATE_ACCURACY = "treasury.evaluate-accuracy";

    private TreasuryJobs() {
    }
}
