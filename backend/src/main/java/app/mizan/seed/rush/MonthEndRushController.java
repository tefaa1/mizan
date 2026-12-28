package app.mizan.seed.rush;

import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.security.Permissions;
import app.mizan.platform.security.SessionUser;
import app.mizan.platform.web.DomainException;
import app.mizan.seed.generator.GeneratorConfig.RushProfile;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** {@code POST /api/demo/month-end-rush} (r3.md 9.3). Demo mode only: in prod the route does not exist (ADR-015). */
@RestController
@ConditionalOnDemoMode
@RequestMapping("/api/demo")
@Tag(name = "Demo", description = "Demo sandbox controls")
class MonthEndRushController {

    /** The accepted rush. {@code files}: the bank files the job uploads. */
    record RushAccepted(UUID runId, String profile, int orders, int files) {
    }

    private final RushStore store;
    private final JobQueue jobs;

    MonthEndRushController(RushStore store, JobQueue jobs) {
        this.store = store;
        this.jobs = jobs;
    }

    @PostMapping("/month-end-rush")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @PreAuthorize("hasAuthority('" + Permissions.DEMO_RESET + "')")
    @Transactional
    @Operation(summary = "Start the month-end rush",
            description = """
                    Replays 600 new orders and a bank statement through the public paths of this sandbox, in parallel, \
                    and measures the lags and the invariants. Progress arrives on the event topic rush. One rush per \
                    sandbox: 409 not_a_sandbox, rush_running, or rush_already_run with the summary of the finished run.""")
    public RushAccepted start() {
        UUID tenant = SessionUser.require().tenantId();
        if (!store.isSandbox(tenant)) {
            throw DomainException.conflict("not_a_sandbox", "The month-end rush runs in demo sandboxes only.");
        }
        RushStore.RushState state = store.state();
        if (state.state() == RushStore.State.RUNNING) {
            throw running();
        }
        if (state.state() == RushStore.State.COMPLETED) {
            throw new DomainException("rush_already_run", "The rush already ran in this sandbox. Reset the demo to run "
                    + "it again.", HttpStatus.CONFLICT, Map.of("summary", state.summary()));
        }
        UUID runId = UUID.randomUUID();
        jobs.enqueueOnce(RushStore.JOB, tenant.toString(), Map.of("runId", runId.toString()))
                .orElseThrow(MonthEndRushController::running);
        return new RushAccepted(runId, RushProfile.TOUR.name().toLowerCase(java.util.Locale.ROOT),
                RushProfile.TOUR.orders(), 1);
    }

    private static DomainException running() {
        return DomainException.conflict("rush_running", "The month-end rush is already running in this sandbox.");
    }
}
