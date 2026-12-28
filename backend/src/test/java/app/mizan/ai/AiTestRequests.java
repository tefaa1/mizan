package app.mizan.ai;

import java.util.List;
import java.util.UUID;

/** A request of a tiny use case, for the gateway's own tests. */
public final class AiTestRequests {

    public enum Sign { AS_IS, NEGATE, NONE }

    public record Output(Sign sign, String column, int row, List<String> names) {
    }

    public static final Output BASELINE = new Output(Sign.NONE, "", 0, List.of());

    private AiTestRequests() {
    }

    public static AiRequest<Output> request(UUID tenant, UUID entity, UUID user, UUID correlation, String userContent) {
        AiPrompt prompt = new AiPrompt("system text", List.of("vocabulary", "examples"), userContent);
        return new AiRequest<>(new AiCallContext(tenant, entity, AiUseCase.TEMPLATE_DRAFT,
                AiHashes.scenarioKey(userContent), AiHashes.promptVersion(AiUseCase.TEMPLATE_DRAFT, 1, "system text",
                "vocabulary", "examples"), correlation, 1, user, "IMPORT_FILE", null), prompt, Output.class,
                AiEffort.HIGH, 16000, () -> BASELINE);
    }

    public static AiRequest<Output> request(String userContent) {
        return request(UUID.randomUUID(), null, UUID.randomUUID(), UUID.randomUUID(), userContent);
    }
}
