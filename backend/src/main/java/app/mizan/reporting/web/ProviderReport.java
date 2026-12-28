package app.mizan.reporting.web;

import java.util.List;
import java.util.Map;

/**
 * {@code GET /api/reports/providers} (r2a RP1): the courier scorecard (ratios as {@code {k, n}}), the leakage report
 * (rows and {@code totals}) or the courier balance tie-out (rows and the AWB difference {@code lines}).
 *
 * @param rows   one map per provider (and month for SCORECARD and LEAKAGE), camelCase keys, amounts in minor units
 * @param totals LEAKAGE only: the sums of the amount columns
 * @param lines  BALANCE_TIEOUT only: the AWB differences of the shown statements, each with its {@code statementId}
 *               (each row also carries its own {@code differences}, {@code kind} = MISSING_IN_REPORT, MISSING_IN_BOOKS or
 *               AMOUNT)
 */
public record ProviderReport(
        String view,
        List<Map<String, Object>> rows,
        Map<String, Object> totals,
        List<Map<String, Object>> lines) {
}
