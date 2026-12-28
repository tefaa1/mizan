package app.mizan.payables.web;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PayablesReport(
        String report,
        LocalDate asOf,
        String currency,
        List<Map<String, Object>> rows,
        Map<String, Object> totals) {
}
