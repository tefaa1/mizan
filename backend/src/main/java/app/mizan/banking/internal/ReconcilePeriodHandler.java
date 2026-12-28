package app.mizan.banking.internal;

import app.mizan.banking.ReconcilePeriod;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.jobs.JobHandler;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code banking.reconcile-period} (r2b 5, 11.7): after a period closes, every MATCHED bank line of the entity with
 * {@code value_date <= periodEnd} becomes RECONCILED (R1's terminal state); audited {@code banking.lines_reconciled}.
 * Idempotent: a re-run finds no MATCHED line left.
 */
@Component
class ReconcilePeriodHandler implements JobHandler {

    static final String TYPE = "banking.reconcile-period";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AuditLog audit;

    ReconcilePeriodHandler(JdbcClient jdbc, JsonMapper json, AuditLog audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    @Transactional
    public void handle(JsonNode payload) {
        reconcile(json.treeToValue(payload, ReconcilePeriod.class));
    }

    @Transactional
    public int reconcile(ReconcilePeriod job) {
        int count = jdbc.sql("""
                        update banking.bank_line set state = 'RECONCILED', version = version + 1
                        where entity_id = :e and state = 'MATCHED' and value_date <= :end
                        """)
                .param("e", job.entityId()).param("end", job.periodEnd()).update();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("periodId", job.periodId().toString());
        data.put("count", count);
        audit.recordForEntity(job.entityId(), Actor.system(), "banking.lines_reconciled", "fiscal_period",
                job.periodId().toString(), "Reconciled " + count + " matched bank lines up to " + job.periodEnd(),
                data);
        return count;
    }
}
