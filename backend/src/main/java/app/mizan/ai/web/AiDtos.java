package app.mizan.ai.web;

import app.mizan.ai.AiUsage;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** The bodies of {@code /api/ai/**} (r3.md 3.11). */
public final class AiDtos {

    private AiDtos() {
    }

    public record AiSettingsRequest(@NotNull Boolean tenantEnabled) {
    }

    /** {@code summary} is null in the trace form, {@code trace} in the list form. */
    public record AiCallsResponse(AiUsageSummary summary, List<AiCallDto> items, String nextCursor, AiTraceDto trace) {
    }

    /**
     * LIVE cost only. {@code unpricedCalls} may have been billed at a price that is not known; while there is one,
     * {@code billedUsdMicros} and the unit cost of its use case are null, never a sum that leaves it out. The unit costs
     * are also null until a live call was accepted in the month.
     */
    public record AiUsageSummary(String month, List<AiUsageRow> rows, Long billedUsdMicros, long unpricedCalls,
                                 long replayCalls, Long costPerAcceptedLayoutUsdMicros,
                                 Long costPerValidSuggestionUsdMicros) {
    }

    /** {@code costUsdMicros} of MOCK rows is what a recorded call once cost: a replay is never billed. */
    public record AiUsageRow(String useCase, String mode, long calls, long accepted, Long costUsdMicros) {
    }

    public record AiCallDto(UUID id, UUID correlationId, String useCase, int turn, String mode, String provenance,
                            String badge, String promptVersion, String fixtureSetVersion, String subjectType,
                            UUID subjectId, AiPerson requestedBy, String requestedModel, String answeredModel,
                            boolean fallback, String effort, AiUsage usage, long latencyMs, String stopReason,
                            String refusalCategory, String outcome, String detail, int proposals, int accepted,
                            Long costUsdMicros, boolean billed, Instant createdAt) {
    }

    public record AiPerson(UUID id, String name) {
    }

    /** {@code useCase}, {@code subject} and {@code requestedBy} are null for a run that never reached the gateway. */
    public record AiTraceDto(UUID correlationId, String useCase, AiSubject subject, AiPerson requestedBy,
                             List<AiTraceEventDto> events) {
    }

    public record AiSubject(String type, UUID id) {
    }

    public record AiTraceEventDto(int seq, Instant at, String kind, String actor, JsonNode payload) {
    }
}
