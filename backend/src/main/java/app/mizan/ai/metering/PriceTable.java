package app.mizan.ai.metering;

import app.mizan.ai.AiUsage;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.ai.config.AiModuleProperties;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Estimated cost in USD micros (r3.md 3.6). Thinking tokens are part of output and never counted twice. */
@Component
@ConditionalOnAiEnabled
public class PriceTable {

    private static final Logger log = LoggerFactory.getLogger(PriceTable.class);

    private final Map<String, AiModuleProperties.Price> prices;

    public PriceTable(AiModuleProperties properties) {
        this.prices = properties.prices();
    }

    /** The cost of a usage at a model's prices; null for an unknown model or an unknown usage. */
    public Long costUsdMicros(String model, AiUsage usage) {
        if (usage == null || usage.inputTokens() == null || usage.outputTokens() == null) {
            return null;
        }
        AiModuleProperties.Price price = model == null ? null : prices.get(model);
        if (price == null) {
            log.warn("No price for model {}: the call's cost is unknown", model);
            return null;
        }
        // USD per million tokens is USD micros per token
        return times(usage.inputTokens(), price.input())
                .add(times(usage.outputTokens(), price.output()))
                .add(times(usage.cacheReadTokens(), price.cacheRead()))
                .add(times(usage.cacheWriteTokens(), price.cacheWrite5m()))
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    /** What a usage costs at most: every token at the highest configured price of its kind. For the budgets only. */
    public Long ceilingUsdMicros(AiUsage usage) {
        if (usage == null || usage.inputTokens() == null || usage.outputTokens() == null) {
            return null;
        }
        return times(usage.inputTokens(), highest(AiModuleProperties.Price::input))
                .add(times(usage.outputTokens(), highest(AiModuleProperties.Price::output)))
                .add(times(usage.cacheReadTokens(), highest(AiModuleProperties.Price::cacheRead)))
                .add(times(usage.cacheWriteTokens(), highest(AiModuleProperties.Price::cacheWrite5m)))
                .setScale(0, RoundingMode.UP).longValueExact();
    }

    private BigDecimal highest(Function<AiModuleProperties.Price, BigDecimal> kind) {
        return prices.values().stream().map(kind).filter(Objects::nonNull).max(Comparator.naturalOrder())
                .orElse(BigDecimal.ZERO);
    }

    private static BigDecimal times(Long tokens, BigDecimal price) {
        return tokens == null || price == null ? BigDecimal.ZERO : price.multiply(BigDecimal.valueOf(tokens));
    }
}
