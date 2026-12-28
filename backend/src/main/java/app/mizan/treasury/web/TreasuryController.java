package app.mizan.treasury.web;

import app.mizan.platform.entity.EntityContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Treasury (r2c 6.2 E1, E2).
 */
@RestController
@Tag(name = "Treasury", description = "Cash position and the 13-week cash forecast")
public class TreasuryController {

    private final TreasuryReads reads;
    private final EntityContext entityContext;

    TreasuryController(TreasuryReads reads, EntityContext entityContext) {
        this.reads = reads;
        this.entityContext = entityContext;
    }

    @GetMapping("/api/treasury/cash-position")
    @PreAuthorize("hasAuthority('treasury:read')")
    @Operation(summary = "Cash position of the entity",
            description = "One row per money account (book balance from the ledger, last statement closing, unmatched "
                    + "lines) and the group cash panel: every entity in the session's scope converted to the primary "
                    + "entity's currency at the latest SPOT rate on or before the business date, no eliminations. "
                    + "asOf (optional) dates the account rows; the group panel always uses the business date.")
    @Parameter(name = EntityContext.HEADER, in = ParameterIn.HEADER, schema = @Schema(type = "string", format = "uuid"))
    public CashPosition cashPosition(
            @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return reads.cashPosition(entityContext.requireEntityId(), asOf);
    }

    @GetMapping("/api/treasury/forecast")
    @PreAuthorize("hasAuthority('treasury:read')")
    @Operation(summary = "The 13-week cash forecast, a stored snapshot, or a scenario",
            description = "runId (optional): a stored run of the entity, default the latest COMPLETED SNAPSHOT (404 "
                    + "forecast_not_found when none). delayProviderPartyId + delayBusinessDays (1..20, both or neither; "
                    + "400 invalid_scenario otherwise or for a provider without a contract): the PROVIDER_DELAY "
                    + "scenario, computed live twice (base and varied, same seed) and never stored. asOf and scenario "
                    + "are reserved (ignored).")
    @Parameter(name = EntityContext.HEADER, in = ParameterIn.HEADER, schema = @Schema(type = "string", format = "uuid"))
    public Forecast forecast(
            @RequestParam(name = "runId", required = false) UUID runId,
            @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(name = "scenario", required = false) String scenario,
            @RequestParam(name = "delayProviderPartyId", required = false) UUID delayProviderPartyId,
            @RequestParam(name = "delayBusinessDays", required = false) Integer delayBusinessDays) {
        return reads.forecast(entityContext.requireEntityId(), runId, delayProviderPartyId, delayBusinessDays);
    }
}
