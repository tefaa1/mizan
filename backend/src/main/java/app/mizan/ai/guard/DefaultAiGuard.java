package app.mizan.ai.guard;

import app.mizan.ai.AiAvailability;
import app.mizan.ai.AiGuard;
import app.mizan.ai.AiMode;
import app.mizan.ai.AiUseCase;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.ai.config.AiModuleProperties;
import app.mizan.ai.config.AiRuntime;
import app.mizan.platform.ai.TenantAiSwitch;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Tenant switch, then feature switch, then budgets (r3.md 3.8). */
@Component
@ConditionalOnAiEnabled
class DefaultAiGuard implements AiGuard {

    private final TenantAiSwitch tenantSwitch;
    private final AiModuleProperties properties;
    private final AiRuntime runtime;
    private final BudgetLedger budgets;

    DefaultAiGuard(TenantAiSwitch tenantSwitch, AiModuleProperties properties, AiRuntime runtime,
            BudgetLedger budgets) {
        this.tenantSwitch = tenantSwitch;
        this.properties = properties;
        this.runtime = runtime;
        this.budgets = budgets;
    }

    @Override
    public void requireAvailable(AiUseCase useCase) {
        AiAvailability availability = availability(useCase);
        if (availability.available()) {
            return;
        }
        if (AiAvailability.DISABLED.equals(availability.reason())) {
            throw new DomainException(AiAvailability.DISABLED,
                    "AI is switched off for this " + ("tenant".equals(availability.switchName()) ? "workspace"
                            : "feature") + ". The manual path stays available.",
                    HttpStatus.CONFLICT, Map.of("switch", availability.switchName()));
        }
        BudgetLedger.Snapshot spend = budgets.snapshot(TenantContext.require());
        BudgetLedger.Scope scope = spend.exhausted(useCase);
        Map<String, Object> members = new LinkedHashMap<>();
        if (scope != null) {
            members.put("scope", scope.name());
            members.put("limitUsdMicros", scope.limitUsdMicros());
            members.put("spentUsdMicros", scope.spentUsdMicros());
        }
        members.put("resetsOn", spend.resetsOn().toString());
        throw new DomainException(AiAvailability.BUDGET_EXHAUSTED,
                "The AI budget for this month is used up. The manual path stays available.", HttpStatus.CONFLICT, members);
    }

    @Override
    public Duration longestCall() {
        return properties.longestCall();
    }

    @Override
    public AiAvailability availability(AiUseCase useCase) {
        UUID tenantId = TenantContext.require();
        if (!tenantSwitch.enabled(tenantId)) {
            return new AiAvailability(false, AiAvailability.DISABLED, "tenant");
        }
        if (!properties.features().enabled(useCase)) {
            return new AiAvailability(false, AiAvailability.DISABLED, "feature");
        }
        // budgets count LIVE spend, so a replay never waits for one
        if (runtime.mode() == AiMode.LIVE && budgets.snapshot(tenantId).exhausted(useCase) != null) {
            return new AiAvailability(false, AiAvailability.BUDGET_EXHAUSTED, null);
        }
        return AiAvailability.AVAILABLE;
    }
}
