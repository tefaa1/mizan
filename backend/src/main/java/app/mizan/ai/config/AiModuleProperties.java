package app.mizan.ai.config;

import app.mizan.ai.AiUseCase;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The R3 keys under {@code app.ai} (r3.md 3.2). {@code app.ai.mode} and {@code app.ai.model} stay bound by the platform's
 * {@code AiProperties}.
 */
@ConfigurationProperties("app.ai")
public record AiModuleProperties(
        @DefaultValue("false") boolean record,
        @DefaultValue("") String recordDir,
        @DefaultValue("unknown") String recordCommit,
        @DefaultValue("300s") Duration requestTimeout,
        @DefaultValue("1") int maxRetries,
        @DefaultValue Circuit circuit,
        @DefaultValue Mock mock,
        @DefaultValue Features features,
        @DefaultValue Budget budget,
        Map<String, Price> prices) {

    public AiModuleProperties {
        prices = prices == null ? Map.of() : Map.copyOf(prices);
    }

    /** How long one gateway call can take: every attempt up to its timeout, plus the waits between them. */
    public Duration longestCall() {
        return requestTimeout.plusSeconds(10).multipliedBy(maxRetries + 1L);
    }

    public record Circuit(@DefaultValue("3") int consecutiveFailures, @DefaultValue("60s") Duration openFor) {
    }

    /** {@code prefer}: which fixture wins when both exist, {@code recorded} or {@code authored}. */
    public record Mock(@DefaultValue("recorded") String prefer, @DefaultValue Latency latencyMs) {
    }

    public record Latency(@DefaultValue("200") int min, @DefaultValue("900") int max) {
    }

    /** One record member per use case (not a map: {@code APP_AI_FEATURES_MATCH_SUGGEST} would bind a stray key). */
    public record Features(@DefaultValue TemplateDraft templateDraft, @DefaultValue MatchSuggest matchSuggest) {

        public boolean enabled(AiUseCase useCase) {
            return switch (useCase) {
                case TEMPLATE_DRAFT -> templateDraft.enabled();
                case MATCH_SUGGEST -> matchSuggest.enabled();
            };
        }

        public String effort(AiUseCase useCase) {
            return switch (useCase) {
                case TEMPLATE_DRAFT -> templateDraft.effort();
                case MATCH_SUGGEST -> matchSuggest.effort();
            };
        }
    }

    public record TemplateDraft(@DefaultValue("true") boolean enabled, @DefaultValue("high") String effort,
                                @DefaultValue("16000") int maxTokens, @DefaultValue("3") int maxAttemptsPerFile) {
    }

    public record MatchSuggest(@DefaultValue("false") boolean enabled, @DefaultValue("medium") String effort,
                               @DefaultValue("16000") int maxTokens, @DefaultValue("25") int batchMax,
                               @DefaultValue("12") int candidatesPerLine, @DefaultValue("16") int candidatesHardCap) {
    }

    /** USD per calendar month in UTC; only LIVE spend counts. */
    public record Budget(@DefaultValue("5.00") BigDecimal tenantMonthlyUsd,
                         @DefaultValue UseCaseBudget useCaseMonthlyUsd,
                         @DefaultValue("25.00") BigDecimal liveGlobalMonthlyUsd,
                         @DefaultValue("0.80") BigDecimal warnRatio) {

        public BigDecimal useCaseUsd(AiUseCase useCase) {
            return switch (useCase) {
                case TEMPLATE_DRAFT -> useCaseMonthlyUsd.templateDraft();
                case MATCH_SUGGEST -> useCaseMonthlyUsd.matchSuggest();
            };
        }
    }

    public record UseCaseBudget(@DefaultValue("3.00") BigDecimal templateDraft,
                                @DefaultValue("2.00") BigDecimal matchSuggest) {
    }

    /** USD per million tokens. */
    public record Price(BigDecimal input, BigDecimal output, BigDecimal cacheRead, BigDecimal cacheWrite5m) {
    }
}
