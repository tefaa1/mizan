package app.mizan.seed.rush;

import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.security.ConditionalOnDemoMode;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the current tenant's rush did, read from its audit events ({@code demo.rush_*}): there is no rush table. Callers
 * run inside a transaction with the tenant bound.
 */
@Component
@ConditionalOnDemoMode
class RushStore {

    static final String JOB = "demo.month-end-rush";
    static final String STARTED = "demo.rush_started";
    static final String COMPLETED = "demo.rush_completed";
    static final String FAILED = "demo.rush_failed";

    enum State { NONE, RUNNING, COMPLETED, FAILED }

    /** @param summary the finished run's measurements (null before the end) */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    record RushState(State state, String runId, Instant startedAt, JsonNode summary) {
    }

    private record Event(String action, String runId, Instant at, String data) {
    }

    private final JdbcClient jdbc;
    private final JobQueue jobs;
    private final JsonMapper json;

    RushStore(JdbcClient jdbc, JobQueue jobs, JsonMapper json) {
        this.jdbc = jdbc;
        this.jobs = jobs;
        this.json = json;
    }

    RushState state() {
        List<Event> events = jdbc.sql("""
                        select action, subject_id, at, data::text as data from audit_event
                        where action in (:actions) order by at desc, id desc limit 5
                        """).param("actions", List.of(STARTED, COMPLETED, FAILED))
                .query((rs, n) -> new Event(rs.getString("action"), rs.getString("subject_id"),
                        rs.getTimestamp("at").toInstant(), rs.getString("data"))).list();
        boolean pending = jobs.hasPending(JOB, "");
        if (events.isEmpty()) {
            return new RushState(pending ? State.RUNNING : State.NONE, null, null, null);
        }
        Event last = events.getFirst();
        Instant startedAt = events.stream().filter(e -> e.action().equals(STARTED) && e.runId().equals(last.runId()))
                .map(Event::at).findFirst().orElse(null);
        return switch (last.action()) {
            case COMPLETED -> new RushState(State.COMPLETED, last.runId(), startedAt, json.readTree(last.data()));
            case FAILED -> new RushState(pending ? State.RUNNING : State.FAILED, last.runId(), startedAt, null);
            // a started run whose job is gone (the server died and gave up) did not finish
            default -> new RushState(pending ? State.RUNNING : State.FAILED, last.runId(), startedAt, null);
        };
    }

    boolean isSandbox(UUID tenantId) {
        return "SANDBOX".equals(jdbc.sql("select kind from tenant where id = :t").param("t", tenantId)
                .query(String.class).single());
    }
}
