package app.mizan.ledger.internal;

import app.mizan.ledger.PeriodStatus;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.time.AppClock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Closes a period (docs/spec/ledger.md 10.2): locks it, freezes its movements into {@code period_balance} and moves it
 * to CLOSED. R1 closes only the OPENING period, inside the go-live posting (D14). Runs in the caller's transaction.
 */
@Component
class PeriodCloser {

    private final JdbcClient jdbc;
    private final AppClock clock;
    private final AuditLog audit;

    PeriodCloser(JdbcClient jdbc, AppClock clock, AuditLog audit) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.audit = audit;
    }

    /** Closes {@code periodId}; returns the number of frozen balance rows. */
    int close(UUID periodId, UUID closedBy) {
        record Locked(UUID entityId, String code, PeriodStatus status, int version) {
        }
        Locked period = jdbc.sql("""
                        select entity_id, code, status, version from ledger.fiscal_period where id = :id for update
                        """)
                .param("id", periodId)
                .query((rs, n) -> new Locked(rs.getObject("entity_id", UUID.class), rs.getString("code"),
                        PeriodStatus.valueOf(rs.getString("status")), rs.getInt("version")))
                .optional()
                .orElseThrow(() -> new PostingException("period_not_found", "period " + periodId + " not found"));
        if (!period.status().canMoveTo(PeriodStatus.CLOSED)) {
            throw new PostingException("period_closed", "period " + period.code() + " is " + period.status()
                    + " and cannot close");
        }
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        jdbc.sql("delete from ledger.period_balance where period_id = :id").param("id", periodId).update();
        int rows = jdbc.sql("""
                        insert into ledger.period_balance (id, tenant_id, entity_id, period_id, account_id, txn_currency,
                                                           txn_debit_minor, txn_credit_minor, debit_minor, credit_minor,
                                                           posting_count, computed_at)
                        select md5(p.period_id::text || ':' || p.account_id::text || ':' || p.txn_currency)::uuid,
                               p.tenant_id, p.entity_id, p.period_id, p.account_id, p.txn_currency,
                               sum(greatest(p.txn_amount_minor, 0)), sum(greatest(-p.txn_amount_minor, 0)),
                               sum(greatest(p.functional_amount_minor, 0)), sum(greatest(-p.functional_amount_minor, 0)),
                               count(*), :computedAt
                        from ledger.posting p
                        where p.period_id = :id
                        group by p.tenant_id, p.entity_id, p.period_id, p.account_id, p.txn_currency
                        """)
                .param("id", periodId)
                .param("computedAt", now)
                .update();
        int updated = jdbc.sql("""
                        update ledger.fiscal_period
                        set status = 'CLOSED', closed_at = :now, closed_by = :closedBy, close_count = close_count + 1,
                            version = version + 1
                        where id = :id and version = :version
                        """)
                .param("now", now)
                .param("closedBy", closedBy)
                .param("id", periodId)
                .param("version", period.version())
                .update();
        if (updated != 1) {
            throw new PostingException("period_changed", "period " + period.code() + " changed concurrently");
        }
        audit.recordForEntity(period.entityId(), "ledger.period_closed", "fiscal_period", periodId.toString(),
                "Closed the period " + period.code(),
                Map.of("code", period.code(), "from", period.status().name(), "balanceRows", rows));
        return rows;
    }
}
