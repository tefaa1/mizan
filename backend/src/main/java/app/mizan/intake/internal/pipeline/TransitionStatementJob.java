package app.mizan.intake.internal.pipeline;

import app.mizan.intake.IntakeJobs;
import app.mizan.intake.StatementPosted;
import app.mizan.intake.StatementState;
import app.mizan.intake.TransitionStatement;
import app.mizan.intake.internal.pipeline.IntakeStore.StatementRow;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.time.AppClock;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code intake.transition-statement} (docs/spec/intake.md 8.11): order-tolerant. The same state is a no-op, a state
 * from which {@code from} is still reachable retries (an earlier transition is queued), a state past {@code from} or
 * SUPERSEDED is ignored and audited.
 */
@Component
public class TransitionStatementJob implements JobHandler {

    private final IntakeStore store;
    private final AuditLog audit;
    private final AppClock clock;
    private final JsonMapper json;
    private final JobQueue jobs;

    public TransitionStatementJob(IntakeStore store, AuditLog audit, AppClock clock, JsonMapper json,
            JobQueue jobs) {
        this.store = store;
        this.audit = audit;
        this.clock = clock;
        this.json = json;
        this.jobs = jobs;
    }

    @Override
    public String type() {
        return IntakeJobs.TRANSITION_STATEMENT;
    }

    @Override
    public void handle(JsonNode payload) {
        TransitionStatement request = json.treeToValue(payload, TransitionStatement.class);
        apply(request);
    }

    /** Applies one request; package-visible for tests. */
    void apply(TransitionStatement request) {
        StatementRow statement = store.lockStatement(request.statementId()).orElseThrow(() ->
                new IllegalStateException("Statement " + request.statementId() + " is not visible"));
        StatementState current = statement.state();
        if (current == request.to()) {
            return;
        }
        if (current == request.from()) {
            store.moveStatement(statement.id(), request.from(), request.to(), clock.instant());
            audit.recordForEntity(statement.entityId(), new Actor(null, request.actorKind()), "statement.state_changed",
                    IntakePipeline.STATEMENT, statement.id().toString(),
                    statement.statementKey() + ": " + request.from() + " -> " + request.to(),
                    IntakePipeline.data("from", request.from(), "to", request.to(), "actorKind", request.actorKind(),
                            "reason", request.reason()));
            if (request.to() == StatementState.POSTED
                    && statement.kind().publishJobType().filter(IntakeJobs.SETTLEMENT_PROCESS_STATEMENT::equals).isPresent()) {
                jobs.enqueue(IntakeJobs.PROFITABILITY_STATEMENT_POSTED,
                        new StatementPosted(statement.entityId(), statement.id()));
            }
            return;
        }
        if (current != StatementState.SUPERSEDED && !current.isFinal()
                && current.forwardReachable().contains(request.from())) {
            throw new IllegalStateException("Statement " + statement.id() + " is " + current + "; " + request.from()
                    + " -> " + request.to() + " waits for an earlier transition");
        }
        audit.recordForEntity(statement.entityId(), Actor.system(), "statement.transition_ignored",
                IntakePipeline.STATEMENT, statement.id().toString(),
                statement.statementKey() + ": " + request.from() + " -> " + request.to() + " ignored (" + current + ")",
                IntakePipeline.data("from", request.from(), "to", request.to(), "current", current));
    }
}
