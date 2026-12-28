package app.mizan.ai.status;

import app.mizan.ai.AiMode;
import app.mizan.ai.AiUseCase;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.ai.config.AiModuleProperties;
import app.mizan.ai.config.AiRuntime;
import app.mizan.ai.fixtures.FixtureStore;
import app.mizan.ai.guard.BudgetLedger;
import app.mizan.platform.ai.AiStatus;
import app.mizan.platform.ai.AiStatusProvider;
import app.mizan.platform.ai.TenantAiSwitch;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Reports the AI status for {@code GET /api/meta/ai} (r3.md 3.2). */
@Component
@ConditionalOnAiEnabled
class AiModeResolver implements AiStatusProvider {


    private final AiModuleProperties properties;
    private final AiRuntime runtime;
    private final FixtureStore fixtures;
    private final BudgetLedger budgets;
    private final TenantAiSwitch tenantSwitch;

    AiModeResolver(AiModuleProperties properties, AiRuntime runtime, FixtureStore fixtures,
            BudgetLedger budgets, TenantAiSwitch tenantSwitch) {
        this.properties = properties;
        this.runtime = runtime;
        this.fixtures = fixtures;
        this.budgets = budgets;
        this.tenantSwitch = tenantSwitch;
    }

    @Override
    public AiStatus status() {
        Map<String, String> efforts = new LinkedHashMap<>();
        for (AiUseCase useCase : AiUseCase.values()) {
            efforts.put(key(useCase), properties.features().effort(useCase));
        }
        return new AiStatus(runtime.mode() == AiMode.LIVE ? app.mizan.platform.ai.AiMode.LIVE
                : app.mizan.platform.ai.AiMode.MOCK, runtime.model(), efforts, fixtures.setVersion());
    }

    @Override
    public AiStatus status(UUID tenantId) {
        Map<String, AiStatus.Feature> features = new LinkedHashMap<>();
        for (AiUseCase useCase : AiUseCase.values()) {
            features.put(key(useCase), new AiStatus.Feature(properties.features().enabled(useCase),
                    properties.features().effort(useCase),
                    useCase == AiUseCase.MATCH_SUGGEST ? properties.features().matchSuggest().batchMax() : null));
        }
        BudgetLedger.Snapshot spend = budgets.snapshot(tenantId);
        boolean live = runtime.mode() == AiMode.LIVE;
        Map<String, AiStatus.BudgetScope> useCases = new LinkedHashMap<>();
        for (AiUseCase useCase : AiUseCase.values()) {
            useCases.put(key(useCase), scope(spend.useCases().get(useCase), live));
        }
        return status().signedIn(tenantSwitch.enabled(tenantId), features,
                new AiStatus.Budget(spend.month(), live ? spend.worst().name() : BudgetLedger.State.OK.name(),
                        scope(spend.tenant(), live), useCases),
                new AiStatus.Usage(spend.month(), spend.liveCalls(), spend.replayCalls()),
                runtime.mode() == AiMode.MOCK ? properties.mock().prefer() : null);
    }

    private static AiStatus.BudgetScope scope(BudgetLedger.Scope scope, boolean live) {
        return new AiStatus.BudgetScope(scope.limitUsdMicros(), scope.spentUsdMicros(),
                live ? scope.state().name() : BudgetLedger.State.OK.name());
    }

    /** {@code template-draft} as {@code templateDraft}. */
    static String key(AiUseCase useCase) {
        int dash = useCase.id().indexOf('-');
        return useCase.id().substring(0, dash) + Character.toUpperCase(useCase.id().charAt(dash + 1))
                + useCase.id().substring(dash + 2);
    }
}
