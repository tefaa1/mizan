package app.mizan.ai;

import java.util.UUID;

/** The facts of one call. {@code costUsdMicros} is null when unknown; {@code badge} is the honest UI label. */
public record AiCallMeta(UUID callId, UUID correlationId, AiMode mode, AiProvenance provenance,
                         String requestedModel, String answeredModel, boolean fallback, AiEffort effort,
                         AiUsage usage, long latencyMs, String stopReason, String refusalCategory,
                         AiOutcome outcome, String detail, Long costUsdMicros, String badge) {
}
