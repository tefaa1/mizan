package app.mizan.close.internal;

import app.mizan.close.web.CloseTaskDto;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** JDBC access to {@code close.close_task} and the ledger's period view. */
@Component
class CloseStore {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;

    CloseStore(JdbcClient jdbc, JsonMapper json, AppClock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    /** A row of {@code ledger.v_fiscal_period}. */
    record PeriodRow(UUID id, UUID tenantId, UUID entityId, String code, String kind, LocalDate start, LocalDate end,
            String status, int version, int closeCount, boolean latestClosed, Instant closedAt) {

        boolean regular() {
            return "REGULAR".equals(kind);
        }
    }

    /** A row of {@code close.close_task}. */
    record TaskRow(UUID id, UUID entityId, UUID periodId, String periodCode, String taskKey, String kind,
            String checkKey, String procedure, String nameEn, String nameAr, int ordinal, boolean required,
            String severity, LocalDate dueOn, String ownerRole, String state, String lastCheckStatus,
            Long lastCheckViolations, JsonNode lastCheckEvidence, Instant lastCheckedAt, UUID lastCheckedBy,
            JsonNode data, UUID waiverApprovalId, String waiverReason, String blockedReason, String note,
            UUID completedBy, Instant completedAt, int version) {

        boolean finished() {
            return "DONE".equals(state) || "WAIVED".equals(state);
        }

        boolean checkPasses() {
            return "PASS".equals(lastCheckStatus) || "NOT_APPLICABLE".equals(lastCheckStatus);
        }
    }

    Instant now() {
        return clock.instant();
    }

    OffsetDateTime nowUtc() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    static final String PERIOD_SQL = """
            select p.id, p.tenant_id, p.entity_id, p.code, p.kind, p.start_date, p.end_date, p.status, p.version,
                   p.close_count, p.is_latest_closed, p.closed_at
            from ledger.v_fiscal_period p
            """;

    Optional<PeriodRow> findPeriod(UUID periodId) {
        return jdbc.sql(PERIOD_SQL + " where p.id = :id").param("id", periodId).query(this::mapPeriod).optional();
    }

    PeriodRow period(UUID periodId) {
        return findPeriod(periodId).orElseThrow(
                () -> new DomainException("period_not_found", "No such period.", HttpStatus.NOT_FOUND));
    }

    /** REGULAR periods of the entity that start before {@code start} and are not CLOSED. */
    long earlierNotClosed(UUID entityId, LocalDate start) {
        return jdbc.sql("""
                        select count(*) from ledger.v_fiscal_period p
                        where p.entity_id = :e and p.kind = 'REGULAR' and p.start_date < :s and p.status <> 'CLOSED'
                        """).param("e", entityId).param("s", start).query(Long.class).single();
    }

    /** The entity's earliest non-CLOSED REGULAR period that ended before {@code today}. */
    Optional<PeriodRow> earliestOpenEnded(UUID entityId, LocalDate today) {
        return jdbc.sql(PERIOD_SQL + """
                         where p.entity_id = :e and p.kind = 'REGULAR' and p.status <> 'CLOSED' and p.end_date < :today
                         order by p.start_date limit 1
                        """).param("e", entityId).param("today", today).query(this::mapPeriod).optional();
    }

    private PeriodRow mapPeriod(ResultSet rs, int n) throws SQLException {
        OffsetDateTime closedAt = rs.getObject("closed_at", OffsetDateTime.class);
        return new PeriodRow(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class),
                rs.getObject("entity_id", UUID.class), rs.getString("code"), rs.getString("kind"),
                rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                rs.getString("status"), rs.getInt("version"), rs.getInt("close_count"),
                rs.getBoolean("is_latest_closed"), closedAt == null ? null : closedAt.toInstant());
    }

    /** Inserts the template's tasks for the period (on conflict do nothing). */
    void generate(PeriodRow period, UUID calendarId, List<CloseTemplate.Task> template) {
        for (CloseTemplate.Task t : template) {
            jdbc.sql("""
                            insert into close.close_task (id, tenant_id, entity_id, period_id, period_code, task_key,
                                                          kind, check_key, procedure, name_en, name_ar, ordinal,
                                                          required, severity, due_on, owner_role, created_at)
                            values (:id, :tenant, :entity, :period, :code, :key, :kind, :checkKey, :procedure,
                                    :nameEn, :nameAr, :ordinal, :required, :severity,
                                    platform_add_business_days(:cal, :end, :dueBd), :owner, :now)
                            on conflict (tenant_id, entity_id, period_id, task_key) do nothing
                            """)
                    .param("id", Ids.newId()).param("tenant", period.tenantId()).param("entity", period.entityId())
                    .param("period", period.id()).param("code", period.code()).param("key", t.taskKey())
                    .param("kind", t.kind()).param("checkKey", t.checkKey()).param("procedure", t.procedure())
                    .param("nameEn", t.nameEn()).param("nameAr", t.nameAr()).param("ordinal", t.ordinal())
                    .param("required", t.required()).param("severity", t.severity()).param("cal", calendarId)
                    .param("end", period.end()).param("dueBd", t.dueBd()).param("owner", t.ownerRole())
                    .param("now", nowUtc())
                    .update();
        }
    }

    static final String TASK_SQL = "select t.* from close.v_close_task t ";

    List<TaskRow> tasks(UUID periodId) {
        return jdbc.sql(TASK_SQL + "where t.period_id = :p order by t.ordinal").param("p", periodId)
                .query(this::mapTask).list();
    }

    Optional<TaskRow> task(UUID taskId) {
        return jdbc.sql(TASK_SQL + "where t.id = :id").param("id", taskId).query(this::mapTask).optional();
    }

    Optional<TaskRow> task(UUID periodId, String taskKey) {
        return jdbc.sql(TASK_SQL + "where t.period_id = :p and t.task_key = :k").param("p", periodId)
                .param("k", taskKey).query(this::mapTask).optional();
    }

    private TaskRow mapTask(ResultSet rs, int n) throws SQLException {
        OffsetDateTime checkedAt = rs.getObject("last_checked_at", OffsetDateTime.class);
        OffsetDateTime completedAt = rs.getObject("completed_at", OffsetDateTime.class);
        String evidence = rs.getString("last_check_evidence");
        return new TaskRow(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                rs.getObject("period_id", UUID.class), rs.getString("period_code"), rs.getString("task_key"),
                rs.getString("kind"), rs.getString("check_key"), rs.getString("procedure"), rs.getString("name_en"),
                rs.getString("name_ar"), rs.getInt("ordinal"), rs.getBoolean("required"), rs.getString("severity"),
                rs.getObject("due_on", LocalDate.class), rs.getString("owner_role"), rs.getString("state"),
                rs.getString("last_check_status"), (Long) rs.getObject("last_check_violations"),
                evidence == null ? null : json.readTree(evidence),
                checkedAt == null ? null : checkedAt.toInstant(), rs.getObject("last_checked_by", UUID.class),
                json.readTree(rs.getString("data")), rs.getObject("waiver_approval_id", UUID.class),
                rs.getString("waiver_reason"), rs.getString("blocked_reason"), rs.getString("note"),
                rs.getObject("completed_by", UUID.class), completedAt == null ? null : completedAt.toInstant(),
                rs.getInt("version"));
    }

    /** Stores a check result and the state it implies. */
    void recordCheck(TaskRow task, CloseCheck.Outcome outcome, UUID checkedBy, String newState) {
        jdbc.sql("""
                        update close.close_task
                        set last_check_status = :status, last_check_violations = :violations,
                            last_check_evidence = cast(:evidence as jsonb), last_checked_at = :now,
                            last_checked_by = :by, state = :state,
                            blocked_reason = case when :state = 'BLOCKED' then 'check failed' else blocked_reason end,
                            completed_by = case when :state = 'DONE' and state <> 'DONE' then null else completed_by end,
                            completed_at = case when :state = 'DONE' and state <> 'DONE' then :now else completed_at end,
                            version = version + 1
                        where id = :id
                        """)
                .param("status", outcome.status()).param("violations", outcome.violations())
                .param("evidence", json.writeValueAsString(outcome.evidence())).param("now", nowUtc())
                .param("by", checkedBy).param("state", newState).param("id", task.id())
                .update();
    }

    /** Moves a task (the guard trigger refuses illegal moves with MZ024). */
    void move(UUID taskId, String state, UUID by, String reason) {
        jdbc.sql("""
                        update close.close_task
                        set state = :state,
                            blocked_reason = case when :state = 'BLOCKED' then :reason else blocked_reason end,
                            note = case when :state <> 'BLOCKED' and cast(:reason as text) is not null then :reason
                                        else note end,
                            completed_by = case when :state in ('DONE', 'WAIVED') then cast(:by as uuid)
                                                else completed_by end,
                            completed_at = case when :state in ('DONE', 'WAIVED') then :now else completed_at end,
                            version = version + 1
                        where id = :id
                        """)
                .param("state", state).param("reason", reason).param("by", by).param("now", nowUtc())
                .param("id", taskId)
                .update();
    }

    void setData(UUID taskId, JsonNode data, String state) {
        jdbc.sql("""
                        update close.close_task
                        set data = cast(:data as jsonb), state = coalesce(:state, state),
                            completed_at = case when :state = 'DONE' and state <> 'DONE' then :now else completed_at end,
                            version = version + 1
                        where id = :id
                        """)
                .param("data", json.writeValueAsString(data)).param("state", state).param("now", nowUtc())
                .param("id", taskId)
                .update();
    }

    void requestWaiver(UUID taskId, UUID approvalId, String reason) {
        jdbc.sql("""
                        update close.close_task set waiver_approval_id = :a, waiver_reason = :r, version = version + 1
                        where id = :id
                        """).param("a", approvalId).param("r", reason).param("id", taskId).update();
    }

    /** Status of each event key in the entity ({@code null} when not submitted). */
    List<String> eventStatuses(UUID entityId, List<String> keys) {
        if (keys.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        select k.key, e.status
                        from unnest(cast(:keys as text[])) with ordinality k(key, n)
                                 left join ledger.v_business_event e on e.entity_id = :e and e.event_key = k.key
                        order by k.n
                        """).param("keys", keys.toArray(String[]::new)).param("e", entityId)
                .query((rs, n) -> rs.getString("status")).list();
    }

    String approvalState(UUID approvalId) {
        if (approvalId == null) {
            return null;
        }
        return jdbc.sql("select state from public.v_approval_request where id = :id").param("id", approvalId)
                .query(String.class).optional().orElse(null);
    }

    CloseTaskDto dto(TaskRow t) {
        CloseTaskDto.LastCheck last = t.lastCheckStatus() == null ? null
                : new CloseTaskDto.LastCheck(t.lastCheckStatus(), t.lastCheckViolations(), evidence(t),
                        t.lastCheckedAt(), t.lastCheckedBy());
        CloseTaskDto.Waiver waiver = t.waiverApprovalId() == null ? null
                : new CloseTaskDto.Waiver(t.waiverApprovalId(), t.waiverReason(), approvalState(t.waiverApprovalId()));
        return new CloseTaskDto(t.id(), t.taskKey(), t.kind(), t.checkKey(), t.procedure(), t.nameEn(), t.nameAr(),
                t.ordinal(), t.required(), t.severity(), t.dueOn(), t.ownerRole(), t.state(), last,
                t.waiverApprovalId(), t.note(), t.version(), t.data(), waiver, t.completedBy(), t.completedAt(),
                t.blockedReason());
    }

    List<CloseTaskDto.Evidence> evidence(TaskRow t) {
        if (t.lastCheckEvidence() == null) {
            return List.of();
        }
        return t.lastCheckEvidence().valueStream()
                .map(e -> new CloseTaskDto.Evidence(e.path("kind").asString(), e.path("id").asString(),
                        e.path("label").asString(null),
                        e.path("amountMinor").isNumber() ? e.path("amountMinor").asLong() : null))
                .toList();
    }
}
