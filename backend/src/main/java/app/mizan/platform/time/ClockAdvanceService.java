package app.mizan.platform.time;

import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.security.SessionVersions;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves a sandbox's business date forward ({@code POST /api/demo/clock/advance}): the SECURITY DEFINER function
 * {@code platform_advance_business_days} checks the tenant (bound, SANDBOX, has a primary entity) and counts business
 * days in the primary entity's calendar. In the same transaction the move is audited ({@code demo.clock_advanced}) and
 * the job {@code platform.clock-advanced {from, to}} is enqueued; after commit the {@code clock} topic gets
 * {@code clock.changed}.
 */
@Service
@ConditionalOnDemoMode
class ClockAdvanceService {

    static final String TOPIC = "clock";
    static final String CHANGED_EVENT = "clock.changed";
    static final String ADVANCED_JOB = "platform.clock-advanced";

    private record Advance(LocalDate from, LocalDate to) {
    }

    private final JdbcClient jdbc;
    private final TenantAppClock clock;
    private final AuditLog auditLog;
    private final JobQueue jobs;
    private final EventHub events;
    private final SessionVersions sessions;

    ClockAdvanceService(JdbcClient jdbc, TenantAppClock clock, AuditLog auditLog, JobQueue jobs, EventHub events,
            SessionVersions sessions) {
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.clock = clock;
        this.auditLog = auditLog;
        this.jobs = jobs;
        this.events = events;
    }

    @Transactional
    public ClockView advance(int businessDays) {
        UUID tenantId = TenantContext.require();
        Advance advance;
        try {
            advance = jdbc.sql("select previous_date, new_date from platform_advance_business_days(:tenantId, :days)")
                    .param("tenantId", tenantId)
                    .param("days", businessDays)
                    .query((rs, row) -> new Advance(rs.getObject("previous_date", LocalDate.class),
                            rs.getObject("new_date", LocalDate.class)))
                    .single();
        } catch (DataAccessException e) {
            throw translate(e);
        }
        clock.evict(tenantId);
        revokeSessionsWhoseGrantsChanged(advance);
        auditLog.record("demo.clock_advanced", "tenant", tenantId.toString(),
                "Business date moved from " + advance.from() + " to " + advance.to() + " (" + businessDays
                        + " business day" + (businessDays == 1 ? "" : "s") + ")",
                Map.of("from", advance.from().toString(), "to", advance.to().toString(), "businessDays", businessDays));
        jobs.enqueue(ADVANCED_JOB, Map.of("from", advance.from().toString(), "to", advance.to().toString()));
        ClockView view = clock.view();
        events.publish(TOPIC, CHANGED_EVENT, view);
        return view;
    }

    /**
     * Fix SEC-5: a session carries the permissions of the grants valid on the business date it was issued. A grant that
     * starts or ends between the old and the new date changes what its user may do, so their sessions are revoked
     * (they sign in again and get the grants of the new date). A grant is valid on {@code d} when
     * {@code valid_from <= d <= coalesce(valid_to, infinity)}: it changes over (from, to] when it starts after {@code from}
     * and no later than {@code to}, or ends on or after {@code from} and before {@code to}.
     */
    private void revokeSessionsWhoseGrantsChanged(Advance advance) {
        List<UUID> users = jdbc.sql("""
                        select distinct g.user_id from role_grant g
                        where g.state = 'ACTIVE'
                          and ((g.valid_from > :from and g.valid_from <= :to)
                               or (g.valid_to is not null and g.valid_to >= :from and g.valid_to < :to))
                        """)
                .param("from", advance.from())
                .param("to", advance.to())
                .query(UUID.class)
                .list();
        users.forEach(sessions::revoke);
    }

    /** The function's SQLSTATEs as problems; anything else stays a server error. */
    private static RuntimeException translate(DataAccessException e) {
        String state = sqlState(e);
        if (state == null) {
            return e;
        }
        return switch (state) {
            case "42501" -> new DomainException("not_a_sandbox",
                    "The business date can only be moved in a demo sandbox.", HttpStatus.CONFLICT);
            case "P0002" -> DomainException.notFound("Workspace", "of this session");
            case "55000" -> new DomainException("no_primary_entity",
                    "The workspace has no primary legal entity, so it has no business calendar.", HttpStatus.CONFLICT);
            case "22023" -> new DomainException("invalid_business_days",
                    "businessDays must be between 1 and 30.", HttpStatus.BAD_REQUEST);
            default -> e;
        };
    }

    private static String sqlState(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return null;
    }
}
