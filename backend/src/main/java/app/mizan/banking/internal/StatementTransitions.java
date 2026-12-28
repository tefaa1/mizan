package app.mizan.banking.internal;

import app.mizan.intake.IntakeJobs;
import app.mizan.intake.StatementState;
import app.mizan.intake.TransitionStatement;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.jobs.JobQueue;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The statement moves banking asks intake for (docs/spec/banking.md 6.4) through {@code intake.transition-statement}:
 * a BANK statement PUBLISHED -> MATCHED after processing and MATCHED -> POSTED once none of its lines waits; a
 * remittance statement POSTED -> BANKED when a match clears its REMIT item. Enqueued once per statement and target
 * while a job is pending; intake's handler is order-tolerant.
 */
@Component
class StatementTransitions {

    private final JdbcClient jdbc;
    private final JobQueue jobs;

    StatementTransitions(JdbcClient jdbc, JobQueue jobs) {
        this.jdbc = jdbc;
        this.jobs = jobs;
    }

    /** PUBLISHED -> MATCHED for a freshly processed BANK statement. */
    void matched(UUID statementId, String reason) {
        state(statementId).filter(s -> s == StatementState.PUBLISHED)
                .ifPresent(s -> request(statementId, StatementState.PUBLISHED, StatementState.MATCHED, Actor.SYSTEM,
                        reason));
    }

    /** MATCHED -> POSTED for each BANK statement none of whose lines is UNMATCHED or PROPOSED. */
    void postedIfDone(Collection<UUID> statementIds) {
        for (UUID statementId : new LinkedHashSet<>(statementIds)) {
            if (statementId == null) {
                continue;
            }
            Optional<StatementState> state = state(statementId);
            if (state.isEmpty() || (state.get() != StatementState.PUBLISHED && state.get() != StatementState.MATCHED)) {
                continue;
            }
            long waiting = jdbc.sql("""
                            select count(*) from banking.bank_line
                            where statement_id = :s and state in ('UNMATCHED', 'PROPOSED')
                            """)
                    .param("s", statementId).query(Long.class).single();
            long lines = jdbc.sql("select count(*) from banking.bank_line where statement_id = :s")
                    .param("s", statementId).query(Long.class).single();
            if (waiting == 0 && lines > 0) {
                request(statementId, StatementState.MATCHED, StatementState.POSTED, Actor.RULE,
                        lines + " of " + lines + " bank lines matched or categorized");
            }
        }
    }

    /**
     * POSTED -> BANKED for the latest revision of the provider statement with this key (the part of a
     * {@code REMIT:{statementKey}} open item after {@code REMIT:}), when it is still on its way to POSTED or there.
     */
    void banked(UUID entityId, String statementKey, String reason) {
        jdbc.sql("""
                        select s.id, s.state from intake.v_statement s
                        where s.entity_id = :e and s.kind in ('REMITTANCE', 'WALLET', 'PAYOUT', 'MARKETPLACE')
                          and s.statement_key = :key
                          and s.state <> 'SUPERSEDED'
                        order by s.revision desc
                        limit 1
                        """)
                .param("e", entityId)
                .param("key", statementKey)
                .query((rs, n) -> new Object[] {rs.getObject("id", UUID.class), rs.getString("state")})
                .optional()
                .ifPresent(row -> {
                    StatementState state = StatementState.valueOf((String) row[1]);
                    if (state == StatementState.POSTED || state == StatementState.MATCHED
                            || state == StatementState.PUBLISHED) {
                        request((UUID) row[0], StatementState.POSTED, StatementState.BANKED, Actor.RULE, reason);
                    }
                });
    }

    /** BANKED -> POSTED after a reversal, when intake accepts that move (build notes); otherwise nothing. */
    void unbanked(UUID entityId, String statementKey, String reason) {
        if (!StatementState.BANKED.canBeMovedByConsumerTo(StatementState.POSTED)) {
            return;
        }
        jdbc.sql("""
                        select s.id from intake.v_statement s
                        where s.entity_id = :e and s.kind in ('REMITTANCE', 'WALLET', 'PAYOUT', 'MARKETPLACE')
                          and s.statement_key = :key
                          and s.state = 'BANKED'
                        order by s.revision desc
                        limit 1
                        """)
                .param("e", entityId)
                .param("key", statementKey)
                .query(UUID.class)
                .optional()
                .ifPresent(id -> request(id, StatementState.BANKED, StatementState.POSTED, Actor.HUMAN, reason));
    }

    private Optional<StatementState> state(UUID statementId) {
        return jdbc.sql("select state from intake.v_statement where id = :id")
                .param("id", statementId)
                .query(String.class)
                .optional()
                .map(StatementState::valueOf);
    }

    private void request(UUID statementId, StatementState from, StatementState to, String actorKind, String reason) {
        String text = reason == null ? null : reason.length() > 500 ? reason.substring(0, 500) : reason;
        jobs.enqueueOnce(IntakeJobs.TRANSITION_STATEMENT, "banking:" + statementId + ":" + to,
                new TransitionStatement(statementId, from, to, actorKind, text));
    }
}
