package app.mizan.reporting.web;

import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.security.CurrentUser;
import app.mizan.reporting.internal.DailyFlashes;
import app.mizan.reporting.internal.FinancialStatements;
import app.mizan.reporting.internal.ProviderReports;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Financial statements, the daily flash and the provider reports (r2b 6.5, r2a 6.6).
 */
@RestController
@Tag(name = "Reporting", description = "Reports of the current legal entity")
public class R2ReportsController {

    private final FinancialStatements statements;
    private final DailyFlashes flashes;
    private final ProviderReports providers;
    private final EntityContext entities;
    private final CurrentUser user;

    R2ReportsController(FinancialStatements statements, DailyFlashes flashes, ProviderReports providers,
            EntityContext entities, CurrentUser user) {
        this.statements = statements;
        this.flashes = flashes;
        this.providers = providers;
        this.entities = entities;
        this.user = user;
    }

    @GetMapping("/api/reports/financial-statements")
    @PreAuthorize("hasAuthority('reports:read')")
    @Operation(summary = "Profit and loss, balance sheet or cash flow",
            description = """
                    Books mode only (404 books_mode_required). statement=PL with fromPeriodId, toPeriodId and compare \
                    (PRIOR_PERIOD, PRIOR_YEAR, NONE); statement=BS with periodId and compare; statement=CF with \
                    fromPeriodId and toPeriodId. Periods default to the regular period of the business date. lang \
                    (en, ar, bilingual) is echoed for the print view; names come in both languages. BS adds balanced \
                    and openingBalanceClearingMinor, CF unreconciledMinor. 422 statement_required, invalid_range.""")
    public FinancialStatement financialStatements(
            @RequestParam(name = "statement", required = false) String statement,
            @RequestParam(name = "fromPeriodId", required = false) UUID fromPeriodId,
            @RequestParam(name = "toPeriodId", required = false) UUID toPeriodId,
            @RequestParam(name = "periodId", required = false) UUID periodId,
            @RequestParam(name = "compare", required = false) String compare,
            @RequestParam(name = "lang", required = false) String lang) {
        return statements.statement(entities.requireEntityId(), statement, fromPeriodId, toPeriodId, periodId, compare,
                lang);
    }

    @GetMapping("/api/reports/daily-flash")
    @PreAuthorize("hasAuthority('reports:read')")
    @Operation(summary = "The daily flash of the day before",
            description = "date defaults to the business date; the tiles show the day before (reportDate).")
    public DailyFlash dailyFlash(
            @RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return flashes.flash(entities.requireEntityId(), date, user.isAuthenticated() ? user.userId() : null);
    }

    @GetMapping("/api/reports/providers")
    @PreAuthorize("hasAuthority('reports:read')")
    @Operation(summary = "Courier scorecard, leakage or balance tie-out",
            description = """
                    view=SCORECARD (rows per provider and month, ratios as {k, n}, P50/P90 lag in business days), \
                    LEAKAGE (rows and totals) or BALANCE_TIEOUT (rows and AWB difference lines; default: the latest \
                    BALANCE_REPORT per provider). from and to are months (yyyy-mm). 422 view_required.""")
    public ProviderReport providers(
            @RequestParam(name = "view", required = false) String view,
            @RequestParam(name = "providerPartyId", required = false) UUID providerPartyId,
            @RequestParam(name = "from", required = false) @Pattern(regexp = "^[0-9]{4}-[0-9]{2}$") String from,
            @RequestParam(name = "to", required = false) @Pattern(regexp = "^[0-9]{4}-[0-9]{2}$") String to,
            @RequestParam(name = "statementId", required = false) UUID statementId) {
        return providers.report(entities.requireEntityId(), view, providerPartyId, from, to, statementId);
    }
}
