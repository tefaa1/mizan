package app.mizan.ai.metering;

import app.mizan.ai.AiAvailability;
import app.mizan.ai.AiCallContext;
import app.mizan.ai.AiCallMeta;
import app.mizan.ai.AiGateway;
import app.mizan.ai.AiGuard;
import app.mizan.ai.AiHashes;
import app.mizan.ai.AiMode;
import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiProvenance;
import app.mizan.ai.AiRequest;
import app.mizan.ai.AiResult;
import app.mizan.ai.AiTraceKind;
import app.mizan.ai.MaskTokens;
import app.mizan.ai.PiiDetector;
import app.mizan.ai.trace.JdbcTraceSink;
import app.mizan.platform.ids.Ids;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What both adapters share: the guard and the personal-data scan before any answer, the trace, and exactly one metered
 * {@code ai_call} row per call.
 */
public abstract class MeteredGateway implements AiGateway {

    private static final Logger log = LoggerFactory.getLogger(MeteredGateway.class);

    /** The beans every gateway needs. */
    public record Support(AiGuard guard, JdbcTraceSink trace, AiCallRepository calls, String requestedModel,
                          String fixtureSetVersion) {
    }

    private final AiMode mode;
    private final Support support;
    private final PiiDetector detector = new PiiDetector();

    protected MeteredGateway(AiMode mode, Support support) {
        this.mode = mode;
        this.support = support;
    }

    /** Asks the model or the fixtures; failures are answers, not exceptions. */
    protected abstract <T> Answer<T> answer(AiRequest<T> request);

    @Override
    public final <T> AiResult<T> call(AiRequest<T> request) {
        Objects.requireNonNull(request, "request");
        AiCallContext context = request.context();
        long started = System.nanoTime();
        String blocked = blocked(request);
        Answer<T> answer;
        if (blocked != null) {
            answer = Answer.none(AiOutcome.FALLBACK_PATH, blocked, noAnswer());
        } else {
            Map<String, Object> built = new LinkedHashMap<>();
            built.put("promptVersion", context.promptVersion());
            built.put("cachedPrefixSha256", AiHashes.prefixSha256(request.prompt()));
            built.put("userContentSha256", AiHashes.sha256(request.prompt().userContent()));
            built.put("effort", request.effort().name().toLowerCase(Locale.ROOT));
            built.put("maxTokens", request.maxTokens());
            emit(context, null, AiTraceKind.PROMPT_BUILT, "SYSTEM", built);
            emit(context, null, AiTraceKind.MODEL_TURN_STARTED, "SYSTEM",
                    Map.of("turn", context.turn(), "mode", mode.name()));
            try {
                answer = answer(request);
            } catch (RuntimeException e) {
                log.warn("AI call failed: {}", e.getClass().getSimpleName());
                answer = Answer.none(AiOutcome.ERROR, "adapter_error", noAnswer());
            }
        }
        String effort = request.effort().name().toLowerCase(Locale.ROOT);
        String model = answer.answeredModel() == null ? support.requestedModel() : answer.answeredModel();
        AiCallMeta meta = new AiCallMeta(Ids.newId(), context.correlationId(), mode, answer.provenance(),
                support.requestedModel(), answer.answeredModel(), answer.fallback(), request.effort(), answer.usage(),
                (System.nanoTime() - started) / 1_000_000, answer.stopReason(), answer.refusalCategory(),
                answer.outcome(), answer.detail(), answer.costUsdMicros(),
                AiBadges.of(answer.provenance().name().toLowerCase(Locale.ROOT), answer.outcome().name(), model, effort,
                        answer.recordedOn()));
        support.calls().insert(context, meta, mode == AiMode.MOCK ? support.fixtureSetVersion() : null,
                answer.budgetUsdMicros());
        traceAnswer(context, meta, answer);
        return new AiResult<>(answer.value(), meta);
    }

    /** Why no call may happen, or null. Findings are logged by kind only, never by value. */
    private String blocked(AiRequest<?> request) {
        AiAvailability availability = support.guard().availability(request.context().useCase());
        if (!availability.available()) {
            return availability.reason();
        }
        var findings = detector.scan(MaskTokens.strip(request.prompt().userContent()), request.prompt().references());
        if (!findings.isEmpty()) {
            log.warn("AI call refused: the masked input still holds personal data ({})",
                    findings.stream().map(f -> f.kind().name()).distinct().toList());
            return "pii_detected";
        }
        return null;
    }

    private void traceAnswer(AiCallContext context, AiCallMeta meta, Answer<?> answer) {
        switch (answer.outcome()) {
            case FALLBACK_PATH -> emit(context, meta, AiTraceKind.FALLBACK_PATH, "SYSTEM",
                    Map.of("reason", String.valueOf(answer.detail())));
            case REFUSED -> {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("turn", context.turn());
                payload.put("category", answer.refusalCategory());
                emit(context, meta, AiTraceKind.REFUSAL, "AI", payload);
            }
            default -> {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("turn", context.turn());
                payload.put("final", answer.value());
                payload.put("answeredModel", answer.answeredModel());
                payload.put("fallback", answer.fallback());
                payload.put("stopReason", answer.stopReason());
                payload.put("provenance", answer.provenance().name().toLowerCase(Locale.ROOT));
                if (answer.outcome() != AiOutcome.OK) {
                    payload.put("outcome", answer.outcome().name());
                    payload.put("detail", answer.detail());
                }
                // a baseline is a rule, and must never read as model output
                emit(context, meta, AiTraceKind.MODEL_OUTPUT,
                        answer.provenance() == AiProvenance.BASELINE ? "RULE" : "AI", payload);
            }
        }
    }

    private void emit(AiCallContext context, AiCallMeta meta, AiTraceKind kind, String actor,
            Map<String, Object> payload) {
        support.trace().write(context.correlationId(), context.entityId(), meta == null ? null : meta.callId(), kind,
                actor, payload);
    }

    private AiProvenance noAnswer() {
        return mode == AiMode.LIVE ? AiProvenance.LIVE : AiProvenance.BASELINE;
    }
}
