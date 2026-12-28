package app.mizan.ai.metering;

import app.mizan.ai.AiCallContext;
import app.mizan.ai.AiCallMeta;
import app.mizan.ai.AiCalls;
import app.mizan.ai.AiOutcome;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.platform.time.AppClock;
import java.sql.Timestamp;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Writes {@code ai.ai_call}: one row per gateway call in its own transaction, then Java's verdict. */
@Repository
@ConditionalOnAiEnabled
public class AiCallRepository implements AiCalls {

    private final JdbcClient jdbc;
    private final TransactionTemplate own;
    private final AppClock clock;

    AiCallRepository(JdbcClient jdbc, PlatformTransactionManager transactions, AppClock clock) {
        this.jdbc = jdbc;
        this.own = new TransactionTemplate(transactions);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    void insert(AiCallContext context, AiCallMeta meta, String fixtureSetVersion, Long budgetUsdMicros) {
        own.executeWithoutResult(status -> jdbc.sql("""
                        insert into ai.ai_call (id, tenant_id, entity_id, use_case, turn, prompt_version, correlation_id,
                            subject_type, subject_id, requested_by, mode, provenance, scenario_key, fixture_set_version,
                            requested_model, answered_model, fallback, effort, input_tokens, output_tokens,
                            thinking_tokens, cache_read_tokens, cache_write_tokens, latency_ms, stop_reason,
                            refusal_category, outcome, detail, cost_usd_micros, budget_usd_micros, created_at)
                        values (:id, :tenant, :entity, :useCase, :turn, :promptVersion, :correlation, :subjectType,
                            :subjectId, :requestedBy, :mode, :provenance, :scenarioKey, :fixtureSet, :requestedModel,
                            :answeredModel, :fallback, :effort, :input, :output, :thinking, :cacheRead, :cacheWrite,
                            :latency, :stopReason, :refusal, :outcome, :detail, :cost, :budget, :at)
                        """)
                .param("id", meta.callId()).param("tenant", context.tenantId()).param("entity", context.entityId())
                .param("useCase", context.useCase().id()).param("turn", context.turn())
                .param("promptVersion", context.promptVersion()).param("correlation", context.correlationId())
                .param("subjectType", context.subjectType()).param("subjectId", context.subjectId())
                .param("requestedBy", context.requestedBy()).param("mode", meta.mode().name())
                .param("provenance", meta.provenance().name().toLowerCase(Locale.ROOT))
                .param("scenarioKey", context.scenarioKey()).param("fixtureSet", fixtureSetVersion)
                .param("requestedModel", meta.requestedModel()).param("answeredModel", meta.answeredModel())
                .param("fallback", meta.fallback()).param("effort", meta.effort().name().toLowerCase(Locale.ROOT))
                .param("input", meta.usage().inputTokens()).param("output", meta.usage().outputTokens())
                .param("thinking", meta.usage().thinkingTokens()).param("cacheRead", meta.usage().cacheReadTokens())
                .param("cacheWrite", meta.usage().cacheWriteTokens()).param("latency", meta.latencyMs())
                .param("stopReason", meta.stopReason()).param("refusal", meta.refusalCategory())
                .param("outcome", meta.outcome().name()).param("detail", meta.detail())
                .param("cost", meta.costUsdMicros()).param("budget", budgetUsdMicros).param("at", Timestamp.from(clock.instant()))
                .update());
    }

    @Override
    public void recordVerdict(UUID callId, AiOutcome outcome, int proposals, int accepted, String detail) {
        int rows = own.execute(status -> jdbc.sql("""
                        update ai.ai_call
                        set outcome = :outcome, proposals = :proposals, accepted = :accepted, detail = :detail
                        where id = :id
                        """)
                .param("outcome", outcome.name()).param("proposals", proposals).param("accepted", accepted)
                .param("detail", detail).param("id", callId).update());
        if (rows != 1) {
            throw new IllegalArgumentException("unknown AI call " + callId);
        }
    }
}
