package app.mizan.close.internal;

import app.mizan.banking.ReconcilePeriod;
import app.mizan.close.CloseJobs;
import app.mizan.close.web.CloseChecklist;
import app.mizan.close.web.CloseTaskDto;
import app.mizan.close.web.PeriodTransition;
import app.mizan.close.web.ProcedureResult;
import app.mizan.ledger.LedgerNumbering;
import app.mizan.ledger.Periods;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The month-end close (docs/spec/r2b.md 4.6, 6.4, 7.1, 7.2): checklist generation and readiness, CHECKS runs, task
 * transitions with waivers, and the period transitions through {@code ledger.Periods}.
 */
@Service
public class CloseService {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final AuditLog audit;
    private final LegalEntities entities;
    private final CloseStore store;
    private final CloseTemplate template;
    private final List<CloseCheck> checks;
    private final Periods periods;
    private final LedgerNumbering numbering;
    private final Approvals approvals;
    private final JobQueue jobs;

    CloseService(JdbcClient jdbc, JsonMapper json, AppClock clock, AuditLog audit, LegalEntities entities,
            CloseStore store, CloseTemplate template, List<CloseCheck> checks, Periods periods,
            LedgerNumbering numbering, Approvals approvals, JobQueue jobs) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.entities = entities;
        this.store = store;
        this.template = template;
        this.checks = checks;
        this.periods = periods;
        this.numbering = numbering;
        this.approvals = approvals;
        this.jobs = jobs;
    }

    LegalEntity entity(UUID entityId) {
        return entities.find(entityId).orElseThrow(() -> DomainException.notFound("entity", entityId));
    }

    /** The REGULAR period of the entity, with its tasks generated. 404 for another entity's or the OPENING period. */
    CloseStore.PeriodRow prepared(UUID entityId, UUID periodId) {
        CloseStore.PeriodRow period = store.findPeriod(periodId)
                .filter(p -> p.entityId().equals(entityId) && p.regular())
                .orElseThrow(() -> new DomainException("period_not_found", "No such regular period.",
                        HttpStatus.NOT_FOUND));
        LegalEntity entity = entity(entityId);
        if (!"CLOSED".equals(period.status()) || store.tasks(periodId).isEmpty()) {
            store.generate(period, entity.calendarId(), template.forSettings(entity.settings()));
        }
        return period;
    }

    // --- C1 ---------------------------------------------------------------------------------------------------------

    @Transactional
    public CloseChecklist checklist(UUID entityId, UUID periodId) {
        CloseStore.PeriodRow period = prepared(entityId, periodId);
        if (!"CLOSED".equals(period.status())) {
            refreshRules(period);
        }
        return checklist(period);
    }

    CloseChecklist checklist(CloseStore.PeriodRow period) {
        List<CloseStore.TaskRow> tasks = store.tasks(period.id());
        Map<String, Object> late = jdbc.sql("""
                        select count(*) as n, coalesce(sum(l.amount_minor), 0) as amount
                        from close.v_late_posting l where l.period_id = :p
                        """).param("p", period.id()).query().singleRow();
        return new CloseChecklist(
                new CloseChecklist.Period(period.id(), period.code(), period.start(), period.end(), period.status(),
                        period.version(), period.latestClosed(), period.closeCount(), period.closedAt()),
                tasks.stream().map(store::dto).toList(),
                new CloseChecklist.Readiness(gate(softCloseBlockers(period, tasks)), gate(closeBlockers(period, tasks))),
                new CloseChecklist.LatePostings(((Number) late.get("n")).longValue(),
                        ((Number) late.get("amount")).longValue()));
    }

    private static CloseChecklist.Gate gate(List<CloseChecklist.Blocker> blockers) {
        return new CloseChecklist.Gate(blockers.isEmpty(), blockers);
    }

    List<CloseChecklist.Blocker> softCloseBlockers(CloseStore.PeriodRow period, List<CloseStore.TaskRow> tasks) {
        List<CloseChecklist.Blocker> blockers = new ArrayList<>(earlier(period));
        for (CloseStore.TaskRow t : tasks) {
            boolean blocks = switch (t.kind()) {
                case "PROCEDURE" -> !t.finished();
                case "CHECK" -> "BLOCKING".equals(t.severity()) && !"WAIVED".equals(t.state()) && !t.checkPasses();
                default -> false;
            };
            if (blocks) {
                blockers.add(new CloseChecklist.Blocker(t.taskKey(), t.state(), t.lastCheckStatus()));
            }
        }
        return blockers;
    }

    List<CloseChecklist.Blocker> closeBlockers(CloseStore.PeriodRow period, List<CloseStore.TaskRow> tasks) {
        List<CloseChecklist.Blocker> blockers = new ArrayList<>(earlier(period));
        for (CloseStore.TaskRow t : tasks) {
            if (t.required() && !t.finished()) {
                blockers.add(new CloseChecklist.Blocker(t.taskKey(), t.state(), t.lastCheckStatus()));
            }
        }
        return blockers;
    }

    private List<CloseChecklist.Blocker> earlier(CloseStore.PeriodRow period) {
        return store.earlierNotClosed(period.entityId(), period.start()) > 0
                ? List.of(new CloseChecklist.Blocker("period.earlier_period_not_closed", null, null))
                : List.of();
    }

    /**
     * The rules that finish tasks without a person: PROCEDURE tasks whose submitted events are all POSTED, and
     * {@code manual.vat_return_locked} once the period's VAT return is LOCKED or FILED (at once for non-EG packs).
     */
    void refreshRules(CloseStore.PeriodRow period) {
        LegalEntity entity = entity(period.entityId());
        for (CloseStore.TaskRow t : store.tasks(period.id())) {
            if (t.finished()) {
                continue;
            }
            if ("PROCEDURE".equals(t.kind()) && t.data().has("eventKeys")) {
                List<String> keys = new ArrayList<>();
                t.data().path("eventKeys").forEach(k -> keys.add(k.asString()));
                if ("ACCRUALS".equals(t.procedure())) {
                    if (jobs.hasPending(CloseJobs.SETTLEMENT_ACCRUE_EXPECTED_FEES,
                            "fee-accrual:" + entity.id() + ":" + period.id() + ":")) {
                        continue;
                    }
                    keys.addAll(feeAccrualKeys(entity, period));
                }
                List<String> statuses = store.eventStatuses(period.entityId(), keys);
                if (statuses.stream().allMatch("POSTED"::equals)) {
                    ObjectNode data = (ObjectNode) t.data().deepCopy();
                    data.set("eventKeys", json.valueToTree(keys));
                    store.setData(t.id(), data, "DONE");
                    audit.recordForEntity(period.entityId(), "close.task_transitioned", "close_task",
                            t.id().toString(), "Task " + t.taskKey() + " done by rule",
                            Map.of("from", t.state(), "to", "DONE", "actor", "RULE"));
                    if ("INVENTORY_TRUE_UP".equals(t.procedure())) {
                        runChecks(period, null); // the approved variance is posted: its check passes now
                    }
                }
            } else if ("manual.vat_return_locked".equals(t.taskKey())) {
                boolean done = !"EG".equals(entity.countryPack()) || jdbc.sql("""
                                select count(*) > 0 from tax.v_vat_return r
                                where r.entity_id = :e and r.period_id = :p and r.kind = 'VAT'
                                  and r.state in ('LOCKED', 'FILED')
                                """).param("e", period.entityId()).param("p", period.id())
                        .query(Boolean.class).single();
                if (done) {
                    store.move(t.id(), "DONE", null, null);
                }
            }
        }
    }

    /** The expected-fee accrual keys settlement submitted for the period (r2b 4.2). */
    List<String> feeAccrualKeys(LegalEntity entity, CloseStore.PeriodRow period) {
        return jdbc.sql("""
                        select e.event_key from ledger.v_business_event e
                        where e.entity_id = :e and e.event_type in ('ExpectedFeesAccrued', 'ExpectedFeesAccrualReversed')
                          and e.event_key like :prefix || '%' and e.event_key like '%:' || :code
                        order by e.event_key
                        """).param("e", entity.id()).param("prefix", "ExpectedFees")
                .param("code", period.code()).query(String.class).list().stream()
                .filter(k -> k.contains(":" + entity.code() + ":")).toList();
    }

    // --- C2 CHECKS --------------------------------------------------------------------------------------------------

    /** Runs the 12 checks (RULE when {@code actorId} is null) and updates the CHECK tasks. */
    @Transactional
    public ProcedureResult runChecks(UUID entityId, UUID periodId, UUID actorId) {
        CloseStore.PeriodRow period = prepared(entityId, periodId);
        if (!List.of("OPEN", "SOFT_CLOSED", "REOPENED").contains(period.status())) {
            throw new DomainException("period_not_open", "Checks run only while the period is not closed.",
                    HttpStatus.CONFLICT, Map.of("status", period.status()));
        }
        List<ProcedureResult.CheckRun> runs = runChecks(period, actorId);
        refreshRules(period);
        audit.recordForEntity(entityId, "close.checks_run", "fiscal_period", periodId.toString(),
                "Ran the close checks of " + period.code(),
                Map.of("failed", runs.stream().filter(r -> "FAIL".equals(r.status())).count(),
                        "actor", actorId == null ? "RULE" : "HUMAN"));
        return new ProcedureResult("CHECKS", null, null, null, List.of(), false, null, runs);
    }

    List<ProcedureResult.CheckRun> runChecks(CloseStore.PeriodRow period, UUID actorId) {
        LegalEntity entity = entity(period.entityId());
        CloseCheck.Context context = new CloseCheck.Context(period.tenantId(), entity.id(), entity.code(),
                entity.countryPack(), entity.calendarId(), period.id(), period.code(), period.start(), period.end(),
                clock.today(), entity.settings());
        Map<String, CloseCheck> byKey = new LinkedHashMap<>();
        checks.forEach(c -> byKey.put(c.key(), c));
        List<ProcedureResult.CheckRun> runs = new ArrayList<>();
        for (CloseStore.TaskRow task : store.tasks(period.id())) {
            if (!"CHECK".equals(task.kind()) || !byKey.containsKey(task.checkKey())) {
                continue;
            }
            CloseCheck.Outcome outcome = byKey.get(task.checkKey()).run(context);
            store.recordCheck(task, outcome, actorId, nextState(task, outcome));
            runs.add(new ProcedureResult.CheckRun(task.checkKey(), outcome.status(), outcome.violations(),
                    outcome.evidence().stream()
                            .map(e -> new CloseTaskDto.Evidence(e.kind(), e.id(), e.label(), e.amountMinor()))
                            .toList()));
        }
        return runs;
    }

    /** The task state a check outcome implies (section 7.2). */
    static String nextState(CloseStore.TaskRow task, CloseCheck.Outcome outcome) {
        if ("WAIVED".equals(task.state())) {
            return "WAIVED";
        }
        if (outcome.passes()) {
            return "DONE";
        }
        if ("FAIL".equals(outcome.status()) && "BLOCKING".equals(task.severity())) {
            return "BLOCKED";
        }
        return "DONE".equals(task.state()) && !"WARN".equals(outcome.status()) ? "BLOCKED" : task.state();
    }

    // --- C3 ---------------------------------------------------------------------------------------------------------

    /** Returns the moved task, or the CLOSE_WAIVER request (task unchanged) for {@code to = WAIVED}. */
    @Transactional
    public Object transitionTask(UUID entityId, UUID taskId, int expectedVersion, String to, String reason,
            UUID actorId) {
        CloseStore.TaskRow task = store.task(taskId).filter(t -> t.entityId().equals(entityId))
                .orElseThrow(() -> DomainException.notFound("close task", taskId));
        if (task.version() != expectedVersion) {
            throw Problems.staleVersion(task.version());
        }
        lockEntity(entityId);
        switch (to == null ? "" : to) {
            case "IN_PROGRESS" -> {
                if ("CHECK".equals(task.kind())) {
                    throw refused(task, "illegal_transition");
                }
            }
            case "DONE" -> {
                if (!"MANUAL".equals(task.kind())) {
                    if (!"CHECK".equals(task.kind())) {
                        throw refused(task, "illegal_transition");
                    }
                }
            }
            case "BLOCKED" -> {
                if (reason == null || reason.isBlank()) {
                    throw new DomainException("reason_required", "Say why the task is blocked.",
                            HttpStatus.UNPROCESSABLE_ENTITY);
                }
            }
            case "WAIVED" -> {
                return requestWaiver(task, reason, actorId);
            }
            default -> throw new DomainException("invalid_transition_target", "Unknown target state " + to,
                    HttpStatus.UNPROCESSABLE_ENTITY);
        }
        store.move(taskId, to, actorId, reason);
        audit.recordForEntity(entityId, "close.task_transitioned", "close_task", taskId.toString(),
                "Task " + task.taskKey() + " " + to, Map.of("from", task.state(), "to", to, "actor", "HUMAN"));
        return store.dto(store.task(taskId).orElseThrow());
    }

    private DomainException refused(CloseStore.TaskRow task, String rule) {
        return new DomainException(java.net.URI.create("/problems/close-task-transition-refused"),
                "close_task_transition_refused", "The close task cannot make that move.", HttpStatus.CONFLICT,
                Map.of("rule", rule, "taskId", task.id()));
    }

    private ApprovalRef requestWaiver(CloseStore.TaskRow task, String reason, UUID actorId) {
        if ("INFO".equals(task.severity()) || task.finished()) {
            throw refused(task, "illegal_transition");
        }
        if (reason == null || reason.strip().length() < 5 || reason.strip().length() > 500) {
            throw new DomainException("invalid_reason", "A waiver needs a reason of 5 to 500 characters.",
                    HttpStatus.UNPROCESSABLE_ENTITY);
        }
        ObjectNode payload = json.createObjectNode();
        payload.put("taskId", task.id().toString());
        payload.put("taskKey", task.taskKey());
        payload.put("periodId", task.periodId().toString());
        payload.put("periodCode", task.periodCode());
        payload.put("reason", reason.strip());
        ApprovalRef ref = approvals.openForReview(new OpenApproval(task.entityId(), ApprovalSubjectTypes.CLOSE_WAIVER,
                task.id(), actorId, null, "Waive " + task.nameEn() + " for " + task.periodCode(), payload));
        store.requestWaiver(task.id(), ref.requestId(), reason.strip());
        audit.recordForEntity(task.entityId(), "close.waiver_requested", "close_task", task.id().toString(),
                "Waiver requested for " + task.taskKey(), Map.of("approvalRequestId", ref.requestId().toString()));
        return ref;
    }

    /** CLOSE_WAIVER approved: the task becomes WAIVED. */
    void waive(UUID taskId, UUID approverId) {
        CloseStore.TaskRow task = store.task(taskId).orElseThrow(() -> DomainException.notFound("close task", taskId));
        store.move(taskId, "WAIVED", approverId, null);
        audit.recordForEntity(task.entityId(), "close.task_transitioned", "close_task", taskId.toString(),
                "Task " + task.taskKey() + " waived", Map.of("from", task.state(), "to", "WAIVED"));
    }

    // --- C4 ---------------------------------------------------------------------------------------------------------

    void lockEntity(UUID entityId) {
        jdbc.sql("select 1 from pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "close:" + entityId)
                .query().singleRow();
    }

    private static DomainException transitionRefused(String rule, String detail) {
        return new DomainException("period_transition_refused", detail, HttpStatus.CONFLICT, Map.of("rule", rule));
    }

    /** SOFT_CLOSED and CLOSED at once; REOPENED opens a PERIOD_REOPEN request (202). */
    @Transactional
    public PeriodTransition transitionPeriod(UUID entityId, UUID periodId, int expectedVersion, String to,
            String reason, UUID actorId) {
        lockEntity(entityId);
        CloseStore.PeriodRow period = store.findPeriod(periodId).filter(p -> p.entityId().equals(entityId))
                .orElseThrow(() -> new DomainException("period_not_found", "No such period.", HttpStatus.NOT_FOUND));
        if ("REOPENED".equals(to)) {
            return requestReopen(period, expectedVersion, reason, actorId);
        }
        if (period.version() != expectedVersion) {
            throw Problems.staleVersion(period.version());
        }
        if (!period.regular()) {
            throw transitionRefused("opening_period", "The OPENING period closes only at go-live.");
        }
        prepared(entityId, periodId);
        boolean soft = "SOFT_CLOSED".equals(to);
        if (soft && !"OPEN".equals(period.status())
                || "CLOSED".equals(to) && !List.of("SOFT_CLOSED", "REOPENED").contains(period.status())
                || !soft && !"CLOSED".equals(to)) {
            throw transitionRefused("illegal_transition", "Period " + period.code() + " is " + period.status());
        }
        if (store.earlierNotClosed(entityId, period.start()) > 0) {
            throw transitionRefused("earlier_period_not_closed", "Close the earlier periods first.");
        }
        if (!soft) {
            numbering.numberNow(entityId);
        }
        runChecks(period, actorId);
        refreshRules(period);
        List<CloseStore.TaskRow> tasks = store.tasks(periodId);
        List<CloseChecklist.Blocker> blockers = soft ? softCloseBlockers(period, tasks) : closeBlockers(period, tasks);
        if (!blockers.isEmpty()) {
            throw new DomainException(java.net.URI.create("/problems/close-blocked"), "close_blocked",
                    "Finish or waive the blocking tasks first.", HttpStatus.CONFLICT, Map.of("blockers", blockers));
        }
        if (soft) {
            Periods.PeriodView view = periods.softClose(periodId, period.version(), actorId, reason);
            return new PeriodTransition(periodId, period.status(), to, view.status().name(), view.version(),
                    view.closeCount(), null, null);
        }
        Periods.Closed closed = periods.close(periodId, period.version(), actorId, reason);
        jobs.enqueue(CloseJobs.BANKING_RECONCILE_PERIOD, new ReconcilePeriod(entityId, periodId, period.end()));
        Map<String, Object> sums = jdbc.sql("""
                        select coalesce(sum(m.debit_minor), 0) as d, coalesce(sum(m.credit_minor), 0) as c
                        from ledger.fn_period_movements(:e, :p, :p) m
                        """).param("e", entityId).param("p", periodId).query().singleRow();
        return new PeriodTransition(periodId, period.status(), to, closed.period().status().name(),
                closed.period().version(), closed.period().closeCount(),
                new PeriodTransition.Balances(closed.recomputed(), closed.balanceRows(),
                        ((Number) sums.get("d")).longValue(), ((Number) sums.get("c")).longValue(),
                        store.period(periodId).closedAt()), null);
    }

    /** The checks of a reopen request, at request time and again before the decision. */
    void assertReopenable(CloseStore.PeriodRow period) {
        if (!period.latestClosed()) {
            throw transitionRefused("not_latest_closed", "Only the latest closed period can be reopened.");
        }
        if (!period.regular()) {
            throw transitionRefused("opening_period", "The OPENING period cannot be reopened.");
        }
    }

    private PeriodTransition requestReopen(CloseStore.PeriodRow period, int expectedVersion, String reason,
            UUID actorId) {
        assertReopenable(period);
        if (period.version() != expectedVersion) {
            throw Problems.staleVersion(period.version());
        }
        if (reason == null || reason.strip().length() < 5) {
            throw new DomainException("invalid_reason", "A reopen needs a reason of at least 5 characters.",
                    HttpStatus.UNPROCESSABLE_ENTITY);
        }
        ObjectNode payload = json.createObjectNode();
        payload.put("periodId", period.id().toString());
        payload.put("periodCode", period.code());
        payload.put("reason", reason.strip());
        ApprovalRef ref = approvals.openForReview(new OpenApproval(period.entityId(),
                ApprovalSubjectTypes.PERIOD_REOPEN, period.id(), actorId, null,
                "Reopen period " + period.code(), payload));
        audit.recordForEntity(period.entityId(), "period.reopen_requested", "fiscal_period", period.id().toString(),
                "Reopen of " + period.code() + " requested", Map.of("approvalRequestId", ref.requestId().toString(),
                        "reason", reason.strip()));
        return new PeriodTransition(period.id(), period.status(), "REOPENED", period.status(), period.version(),
                period.closeCount(), null, ref.requestId());
    }

    /** PERIOD_REOPEN approved. */
    void reopen(UUID periodId, UUID approverId, String reason) {
        CloseStore.PeriodRow period = store.period(periodId);
        lockEntity(period.entityId());
        assertReopenable(period);
        periods.reopen(periodId, period.version(), approverId, reason);
    }

    JsonNode readTree(String text) {
        return json.readTree(text);
    }
}
