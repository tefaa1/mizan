package app.mizan.ai;

import java.util.Objects;
import java.util.UUID;

/**
 * What a call is for.
 *
 * @param entityId      the legal entity; may be null
 * @param scenarioKey   stable hash of the normalized input; the fixture key
 * @param promptVersion {@code <useCase>@<n>+sha:<8 hex>}, see {@link AiHashes#promptVersion}
 * @param turn          1, or 2 for a repair turn
 * @param subjectType   {@code IMPORT_FILE} or {@code BANK_LINE_BATCH}
 * @param subjectId     may be null
 */
public record AiCallContext(UUID tenantId, UUID entityId, AiUseCase useCase, String scenarioKey,
                            String promptVersion, UUID correlationId, int turn, UUID requestedBy,
                            String subjectType, UUID subjectId) {

    public AiCallContext {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(useCase, "useCase");
        Objects.requireNonNull(scenarioKey, "scenarioKey");
        Objects.requireNonNull(promptVersion, "promptVersion");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(requestedBy, "requestedBy");
        Objects.requireNonNull(subjectType, "subjectType");
        if (turn < 1 || turn > 2) {
            throw new IllegalArgumentException("turn must be 1 or 2: " + turn);
        }
    }
}
