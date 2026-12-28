package app.mizan.platform.time;

import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.tenancy.TenantContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnDemoMode
@RequestMapping("/api/demo/clock")
@Tag(name = "Demo clock", description = "Business date of the workspace and the demo clock")
public class ClockController {

    private final TenantAppClock clock;
    private final ClockAdvanceService advanceService;

    ClockController(TenantAppClock clock, ClockAdvanceService advanceService) {
        this.clock = clock;
        this.advanceService = advanceService;
    }

    @GetMapping
    @Operation(summary = "Business date of the workspace, its time zone and the next business day")
    public ClockView clock() {
        TenantContext.require();
        return clock.view();
    }

    @PostMapping("/advance")
    @PreAuthorize("hasAuthority('demo:clock')")
    @Operation(summary = "Move the business date forward by 1 to 30 business days (sandbox workspaces only)")
    public ClockView advance(@Valid @RequestBody ClockAdvanceRequest request) {
        return advanceService.advance(request.businessDays());
    }
}
