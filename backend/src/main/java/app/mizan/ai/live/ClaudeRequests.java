package app.mizan.ai.live;

import app.mizan.ai.AiEffort;
import app.mizan.ai.AiPrompt;
import app.mizan.ai.AiRequest;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral;
import com.anthropic.models.beta.messages.BetaContentBlockParam;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaTextBlockParam;
import com.anthropic.models.beta.messages.BetaThinkingConfigAdaptive;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.anthropic.models.beta.messages.StructuredMessageCreateParams;
import java.util.ArrayList;
import java.util.List;

/** Builds the one request shape of R3: a single structured output with adaptive thinking and explicit effort. */
final class ClaudeRequests {

    private ClaudeRequests() {
    }

    static <T> StructuredMessageCreateParams<T> structured(String model, AiRequest<T> request) {
        return MessageCreateParams.builder()
                .model(model)
                .maxTokens(request.maxTokens())
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                .fallbacksDefault()
                .thinking(BetaThinkingConfigAdaptive.builder().build())
                .systemOfBetaTextBlockParams(systemBlocks(request.prompt()))
                .addUserMessageOfContentBlockParams(List.of(BetaContentBlockParam.ofText(
                        BetaTextBlockParam.builder().text(request.prompt().userContent()).build())))
                .outputConfig(request.outputType(), effort(request.effort()))
                .build();
    }

    /** System and static blocks; only the last one carries the cache breakpoint. */
    static List<BetaTextBlockParam> systemBlocks(AiPrompt prompt) {
        List<String> texts = new ArrayList<>();
        texts.add(prompt.system());
        texts.addAll(prompt.staticBlocks());
        List<BetaTextBlockParam> blocks = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            BetaTextBlockParam.Builder block = BetaTextBlockParam.builder().text(texts.get(i));
            if (i == texts.size() - 1) {
                block.cacheControl(BetaCacheControlEphemeral.builder().build());
            }
            blocks.add(block.build());
        }
        return blocks;
    }

    private static BetaOutputConfig.Effort effort(AiEffort effort) {
        return switch (effort) {
            case LOW -> BetaOutputConfig.Effort.LOW;
            case MEDIUM -> BetaOutputConfig.Effort.MEDIUM;
            case HIGH -> BetaOutputConfig.Effort.HIGH;
        };
    }
}
