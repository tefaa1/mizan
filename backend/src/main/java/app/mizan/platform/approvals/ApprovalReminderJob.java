package app.mizan.platform.approvals;

import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.calendar.BusinessCalendar;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.time.ClockAdvanceListener;
import java.sql.Date;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Job {@code platform.approval-reminders} (r2a 5.1, 9.3): for PENDING requests whose policy has {@code reminders}, a
 * reminder once a business day after {@code remindAfterBusinessDays} and escalation after
 * {@code escalateAfterBusinessDays} (the request shows as escalated to {@code escalateToPermission} holders). Counted
 * from the last decision or the request. Neither changes the state. Enqueued once per business date on clock advance.
 */
@Component
class ApprovalReminderJob implements JobHandler, ClockAdvanceListener {

    static final String TYPE = "platform.approval-reminders";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final AuditLog audit;
    private final BusinessCalendar calendar;
    private final JobQueue jobs;

    ApprovalReminderJob(JdbcClient jdbc, JsonMapper json, AppClock clock, AuditLog audit, BusinessCalendar calendar,
            JobQueue jobs) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.calendar = calendar;
        this.jobs = jobs;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void onAdvanced(UUID tenantId, LocalDate from, LocalDate to) {
        jobs.enqueueOnce(TYPE, TYPE + ":" + to, new ApprovalReminderSweep(tenantId, to));
    }

    @Override
    public void handle(JsonNode payload) {
        sweep(clock.today());
    }

    record Pending(UUID id, UUID entityId, String summary, String rules, LocalDate since, int reminders,
            LocalDate lastReminded, LocalDate escalated) {
    }

    /** Returns how many requests were reminded or escalated. */
    int sweep(LocalDate today) {
        UUID tenantId = TenantContext.require();
        List<Pending> pending = jdbc.sql("""
                        select r.id, r.entity_id, r.summary, p.rules::text as rules,
                               coalesce((select max(d.decided_at) from approval_decision d where d.request_id = r.id),
                                        r.created_at) as since,
                               r.reminders_sent, r.last_reminded_on, r.escalated_on
                        from approval_request r join approval_policy p on p.id = r.policy_id
                        where r.tenant_id = :tenantId and r.state = 'PENDING' and jsonb_exists(p.rules, 'reminders')
                        """)
                .param("tenantId", tenantId)
                .query((rs, n) -> new Pending(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                        rs.getString("summary"), rs.getString("rules"),
                        rs.getObject("since", OffsetDateTime.class).withOffsetSameInstant(ZoneOffset.ofHours(2))
                                .toLocalDate(),
                        rs.getInt("reminders_sent"), rs.getObject("last_reminded_on", LocalDate.class),
                        rs.getObject("escalated_on", LocalDate.class)))
                .list();
        int touched = 0;
        for (Pending p : pending) {
            ApprovalRules.Reminders reminders = ApprovalRules.parse(json.readTree(p.rules())).reminders();
            if (reminders == null || p.escalated() != null || !p.since().isBefore(today)) {
                continue;
            }
            int days = calendar.businessDaysBetween(p.entityId(), p.since(), today);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("businessDays", days);
            if (reminders.escalateAfterBusinessDays() > 0 && days >= reminders.escalateAfterBusinessDays()) {
                jdbc.sql("update approval_request set escalated_on = :today where tenant_id = :t and id = :id")
                        .param("today", Date.valueOf(today)).param("t", tenantId).param("id", p.id()).update();
                data.put("escalateToPermission", reminders.escalateToPermission());
                audit.recordForEntity(p.entityId(), Actor.system(), "approval.escalated", "approval_request",
                        p.id().toString(), "Escalated after " + days + " business days: " + p.summary(), data);
                touched++;
            } else if (reminders.remindAfterBusinessDays() > 0 && days >= reminders.remindAfterBusinessDays()
                    && (p.lastReminded() == null || p.lastReminded().isBefore(today))) {
                jdbc.sql("""
                                update approval_request set reminders_sent = reminders_sent + 1, last_reminded_on = :today
                                where tenant_id = :t and id = :id
                                """)
                        .param("today", Date.valueOf(today)).param("t", tenantId).param("id", p.id()).update();
                audit.recordForEntity(p.entityId(), Actor.system(), "approval.reminded", "approval_request",
                        p.id().toString(), "Reminder " + (p.reminders() + 1) + ": " + p.summary(), data);
                touched++;
            }
        }
        return touched;
    }
}
