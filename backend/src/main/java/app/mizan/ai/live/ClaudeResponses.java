package app.mizan.ai.live;

import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiProvenance;
import app.mizan.ai.AiUsage;
import app.mizan.ai.metering.Answer;
import app.mizan.ai.metering.PriceTable;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaUsage;
import com.anthropic.models.beta.messages.StructuredMessage;
import java.util.List;

/** Maps an answer. The stop reason is read before any content. */
final class ClaudeResponses {

    private ClaudeResponses() {
    }

    static <T> Answer<T> map(StructuredMessage<T> message, PriceTable prices) {
        BetaUsage usage = message.usage();
        AiUsage tokens = new AiUsage(usage.inputTokens(), usage.outputTokens(),
                usage.outputTokensDetails().map(details -> details.thinkingTokens()).orElse(null),
                usage.cacheReadInputTokens().orElse(null), usage.cacheCreationInputTokens().orElse(null));
        String model = message.model().asString();
        List<BetaUsage.Iteration> iterations = usage.iterations().orElse(List.of());
        boolean fallback = iterations.stream().anyMatch(BetaUsage.Iteration::isFallbackMessage);
        Cost cost = cost(iterations, model, tokens, prices);
        BetaStopReason stop = message.stopReason().orElse(null);
        String stopReason = stop == null ? null : stop.asString();

        T value = null;
        AiOutcome outcome;
        String detail = null;
        String category = null;
        if (BetaStopReason.REFUSAL.equals(stop)) {
            outcome = AiOutcome.REFUSED;
            category = message.stopDetails().flatMap(details -> details.category()).map(c -> c.asString()).orElse(null);
        } else if (BetaStopReason.MAX_TOKENS.equals(stop)) {
            outcome = AiOutcome.MAX_TOKENS;
        } else {
            try {
                value = message.content().stream().flatMap(block -> block.text().stream()).map(text -> text.text())
                        .findFirst().orElse(null);
            } catch (RuntimeException e) {
                value = null;
            }
            outcome = value == null ? AiOutcome.ERROR : AiOutcome.OK;
            detail = value == null ? "unparseable_output" : null;
        }
        return new Answer<>(value, outcome, detail, AiProvenance.LIVE, model, fallback, stopReason, category, tokens,
                cost.known(), cost.budget(), null);
    }

    /** @param known null when an iteration's model has no price; {@code budget} then takes the highest price for it */
    private record Cost(Long known, long budget) {
    }

    /** Every iteration at its own model's prices; the whole cost is unknown when one of them is. */
    private static Cost cost(List<BetaUsage.Iteration> iterations, String model, AiUsage usage, PriceTable prices) {
        if (iterations.isEmpty()) {
            Long cost = prices.costUsdMicros(model, usage);
            return new Cost(cost, cost == null ? prices.ceilingUsdMicros(usage) : cost);
        }
        long budget = 0;
        boolean known = true;
        for (BetaUsage.Iteration iteration : iterations) {
            AiUsage tokens = new AiUsage(iteration.inputTokens(), iteration.outputTokens(), null,
                    iteration.cacheReadInputTokens(), iteration.cacheCreationInputTokens());
            Long cost = prices.costUsdMicros(iteration.model().map(m -> m.asString()).orElse(model), tokens);
            known &= cost != null;
            budget += cost == null ? prices.ceilingUsdMicros(tokens) : cost;
        }
        return new Cost(known ? budget : null, budget);
    }
}
