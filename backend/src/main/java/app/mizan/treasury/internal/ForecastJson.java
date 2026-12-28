package app.mizan.treasury.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The JSON documents of {@code treasury.forecast_run} (r2c 3.6): the engine writes them, the database validates the
 * weeks (MZ031) and the API returns them unchanged. Every {@code ...Minor} is an integer in the run's currency.
 */
public final class ForecastJson {

    private ForecastJson() {
    }

    @Schema(name = "ForecastBand")
    public record Band(long p10Minor, long p50Minor, long p90Minor) {
    }

    @Schema(name = "ForecastProviderInflow")
    public record ProviderInflow(UUID providerPartyId, String providerCode, String category, long p10Minor,
            long p50Minor, long p90Minor, long meanMinor) {
    }

    @Schema(name = "ForecastInflows")
    public record Inflows(long p10Minor, long p50Minor, long p90Minor, long meanMinor,
            List<ProviderInflow> byProvider) {
    }

    @Schema(name = "ForecastOutflowCategory")
    public record OutflowCategory(String category, long amountMinor, int count) {
    }

    @Schema(name = "ForecastOutflows")
    public record Outflows(long totalMinor, List<OutflowCategory> byCategory) {
    }

    @Schema(name = "ForecastWeek")
    public record Week(int week, LocalDate start, LocalDate end, Inflows inflows, Outflows outflows, Band net,
            Band closing) {
    }

    /**
     * One forecast line: an open item (inflow, p10/p50/p90 cash dates; {@code overdue} when no lag sample is longer
     * than its age) or a scheduled outflow ({@code source} EXPECTATION or ESTIMATE, one date).
     */
    @Schema(name = "ForecastItem")
    public record Item(String source, String key, String category, UUID providerPartyId, String providerCode,
            long amountMinor, Integer ageBd, LocalDate p10Date, LocalDate p50Date, LocalDate p90Date, Integer p50Week,
            boolean overdue, String reference) {
    }

    @Schema(name = "ForecastAccuracyWeek")
    public record AccuracyWeek(String runWeekStart, int week, long actualMinor, long p10Minor, long p50Minor,
            long p90Minor, long absErrorMinor, boolean withinBand) {
    }

    @Schema(name = "ForecastAccuracy")
    public record Accuracy(LocalDate scoredThrough, List<AccuracyWeek> weeks, Integer wapeBp, Integer coverageBp,
            int weeksScored, String label) {
    }
}
