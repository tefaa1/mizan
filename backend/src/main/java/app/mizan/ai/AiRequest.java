package app.mizan.ai;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * One structured-output call.
 *
 * @param outputType      a closed record: records, enums, String, int, boolean and List only, never null
 * @param offlineBaseline deterministic Java answer for an input the mock has no fixture for; never a model
 */
public record AiRequest<T>(AiCallContext context, AiPrompt prompt, Class<T> outputType, AiEffort effort,
                           int maxTokens, Supplier<T> offlineBaseline) {

    public AiRequest {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(prompt, "prompt");
        Objects.requireNonNull(outputType, "outputType");
        Objects.requireNonNull(effort, "effort");
        Objects.requireNonNull(offlineBaseline, "offlineBaseline");
        if (maxTokens <= 0) {
            throw new IllegalArgumentException("maxTokens must be positive: " + maxTokens);
        }
    }
}
