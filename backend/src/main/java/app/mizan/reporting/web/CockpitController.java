package app.mizan.reporting.web;

import app.mizan.platform.entity.EntityContext;
import app.mizan.reporting.Cockpit;
import app.mizan.reporting.internal.ReportQueries;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The finance cockpit (screen 2). */
@RestController
@Tag(name = ReportingApiDocs.TAG, description = ReportingApiDocs.TAG_DESCRIPTION)
public class CockpitController {

    private final ReportQueries queries;
    private final EntityContext entities;

    CockpitController(ReportQueries queries, EntityContext entities) {
        this.queries = queries;
        this.entities = entities;
    }

    @GetMapping("/api/cockpit")
    @PreAuthorize("hasAuthority('reports:read')")
    @Operation(summary = "The finance cockpit of the current entity as of the business date",
            description = """
                    Tiles (stable keys): cash-at-banks, cash-at-couriers, in-transit, unexplained-cod-gap, \
                    claims-expiring, pending-approvals, recovered-this-month. One SQL round trip. \
                    unexplained-cod-gap equals the unexplained band of GET /api/reports/waterfall without a period; \
                    cash-at-couriers equals the totalMinor of GET /api/reports/cash-at-courier-aging.""")
    public Cockpit cockpit() {
        return queries.cockpit(entities.requireEntityId(), null);
    }
}
