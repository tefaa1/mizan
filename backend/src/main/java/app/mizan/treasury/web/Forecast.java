package app.mizan.treasury.web;

import app.mizan.treasury.internal.ForecastJson;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * E2 {@code ForecastDto} (r2c 6.2): the stored run ({@code run}; its main members are repeated flat, as the contracts
 * phase published them), the entity's runs, and the scenario comparison (live, nothing stored) when asked.
 */
public record Forecast(
        UUID runId,
        String kind,
        LocalDate asOf,
        String currency,
        String state,
        List<ForecastJson.Week> weeks,
        List<ForecastJson.Item> items,
        ForecastJson.Accuracy accuracy,
        Scenario scenario,
        Run run,
        List<RunSummary> runs) {

    /** The stored run; {@code items} = the first 500 by amount. */
    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastRun")
    public record Run(UUID id, String kind, LocalDate asOf, String state, String currency, Instant completedAt,
            String snapshotSha256, JsonNode inputs, List<ForecastJson.Week> weeks, List<ForecastJson.Item> items,
            boolean itemsTruncated, ForecastJson.Accuracy accuracy) {
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastRunSummary")
    public record RunSummary(UUID id, String kind, LocalDate asOf, String state, Long inflowP50TotalMinor,
            Long outflowTotalMinor, Long closingP50Week13Minor, Long overdueMinor, Integer wapeBp, Integer coverageBp,
            Integer weeksScored, String label) {
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastScenarioWeeks")
    public record ScenarioWeeks(List<ForecastJson.Week> weeks) {
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastScenario")
    public record Scenario(String type, UUID providerPartyId, String providerCode, int delayBusinessDays,
            LocalDate asOf, ScenarioWeeks base, ScenarioWeeks varied, long seed) {
    }
}
