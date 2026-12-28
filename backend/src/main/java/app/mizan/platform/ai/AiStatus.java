package app.mizan.platform.ai;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The body of {@code GET /api/meta/ai}. With the switch off it is exactly {@code {"mode":"off"}}: the other members are
 * null and left out. Members from {@code tenantEnabled} on appear only for a signed-in back-office user.
 *
 * @param mode              the effective mode ({@code auto} resolves to {@code live} or {@code mock} in the gateway's
 *                          report; {@code off} when the switch is off)
 * @param model             the model the gateway calls in live mode, e.g. {@code claude-opus-5-5}; null when off
 * @param effortDefaults    the effort level per AI feature, e.g. {@code {"templateDraft": "high"}}; null when off
 * @param fixtureSetVersion the version of the bundled fixtures; null when off
 * @param tenantEnabled     the workspace's switch
 * @param features          per AI feature ({@code templateDraft}, {@code matchSuggest})
 * @param budget            LIVE spend against the monthly budgets
 * @param usage             the month's calls
 * @param mockPrefer        in mock mode which fixture wins, {@code recorded} or {@code authored}
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AiStatus(AiMode mode, String model, Map<String, String> effortDefaults, String fixtureSetVersion,
        Boolean tenantEnabled, Map<String, Feature> features, Budget budget, Usage usage, String mockPrefer) {

    /** @param batchMax the largest batch of one request; only for features that take a batch */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Feature(boolean enabled, String effort, Integer batchMax) {
    }

    /** @param month {@code yyyy-MM}, UTC; {@code state}: {@code OK}, {@code WARN} or {@code EXHAUSTED} */
    public record Budget(String month, String state, BudgetScope tenant, Map<String, BudgetScope> useCases) {
    }

    public record BudgetScope(long limitUsdMicros, long spentUsdMicros, String state) {
    }

    public record Usage(String month, long liveCalls, long replayCalls) {
    }

    private static final AiStatus OFF = new AiStatus(AiMode.OFF, null, null, null);

    public AiStatus {
        Objects.requireNonNull(mode, "mode");
        effortDefaults = effortDefaults == null ? null
                : Collections.unmodifiableMap(new LinkedHashMap<>(effortDefaults));
    }

    /** The public status. */
    public AiStatus(AiMode mode, String model, Map<String, String> effortDefaults, String fixtureSetVersion) {
        this(mode, model, effortDefaults, fixtureSetVersion, null, null, null, null, null);
    }

    /** This status with the members of a signed-in user. */
    public AiStatus signedIn(boolean tenantEnabled, Map<String, Feature> features, Budget budget, Usage usage,
            String mockPrefer) {
        return new AiStatus(mode, model, effortDefaults, fixtureSetVersion, tenantEnabled, features, budget, usage,
                mockPrefer);
    }

    /** The status with the switch off: {@code {"mode":"off"}}. */
    public static AiStatus off() {
        return OFF;
    }
}
