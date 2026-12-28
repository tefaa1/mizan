package app.mizan.close.internal;

import app.mizan.close.CloseJobs;
import app.mizan.close.RunChecks;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.time.ClockAdvanceListener;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** The close jobs of docs/spec/r2b.md 5 and the clock listener that enqueues the RULE checks. */
final class CloseJobHandlers {

    private CloseJobHandlers() {
    }

    /** {@code close.run-checks}: the 12 checks as RULE; skipped when the period closed meanwhile. */
    @Component
    static class RunChecksHandler implements JobHandler {
        private final CloseService close;
        private final CloseStore store;

        RunChecksHandler(CloseService close, CloseStore store) {
            this.close = close;
            this.store = store;
        }

        @Override
        public String type() {
            return CloseJobs.RUN_CHECKS;
        }

        @Override
        public void handle(JsonNode payload) {
            UUID entity = UUID.fromString(payload.path("entityId").asString());
            UUID period = UUID.fromString(payload.path("periodId").asString());
            store.findPeriod(period)
                    .filter(p -> p.regular() && !"CLOSED".equals(p.status()))
                    .ifPresent(p -> close.runChecks(entity, period, null));
        }
    }

    /**
     * {@code close.process-stock-snapshot}: validates the SKUs against {@code commerce.fn_sku_costs_at} and records the
     * statement in the period's {@code procedure.inventory_true_up} task; posts nothing.
     */
    @Component
    static class ProcessStockSnapshotHandler implements JobHandler {
        private final JdbcClient jdbc;
        private final CloseService close;
        private final CloseStore store;
        private final AuditLog audit;

        ProcessStockSnapshotHandler(JdbcClient jdbc, CloseService close, CloseStore store, AuditLog audit) {
            this.jdbc = jdbc;
            this.close = close;
            this.store = store;
            this.audit = audit;
        }

        @Override
        public String type() {
            return CloseJobs.PROCESS_STOCK_SNAPSHOT;
        }

        @Override
        public void handle(JsonNode payload) {
            UUID statement = UUID.fromString(payload.path("statementId").asString());
            UUID entity = UUID.fromString(payload.path("entityId").asString());
            LocalDate date = jdbc.sql("select s.statement_date from intake.v_statement s where s.id = :s")
                    .param("s", statement).query(LocalDate.class).optional().orElse(null);
            if (date == null) {
                return;
            }
            List<String> unknown = jdbc.sql("""
                            select distinct l.payload ->> 'sku'
                            from intake.v_statement_line l
                            where l.statement_id = :s
                              and l.payload ->> 'sku' not in (select c.sku from commerce.fn_sku_costs_at(:e, :d) c)
                            order by 1
                            """).param("s", statement).param("e", entity).param("d", date)
                    .query(String.class).list();
            UUID periodId = jdbc.sql("""
                            select p.id from ledger.v_fiscal_period p
                            where p.entity_id = :e and p.kind = 'REGULAR' and p.end_date = :d
                            """).param("e", entity).param("d", date).query(UUID.class).optional().orElse(null);
            if (periodId != null) {
                CloseStore.PeriodRow period = store.period(periodId);
                if (!"CLOSED".equals(period.status())) {
                    close.prepared(entity, periodId);
                    store.task(periodId, "procedure.inventory_true_up").ifPresent(t -> {
                        ObjectNode data = (ObjectNode) t.data().deepCopy();
                        data.put("snapshotStatementId", statement.toString());
                        store.setData(t.id(), data, null);
                    });
                }
            }
            audit.recordForEntity(entity, "close.stock_snapshot_processed", "statement", statement.toString(),
                    "Stock count of " + date + " received", Map.of("unknownSkus", unknown));
        }
    }

    /**
     * Business days moved: enqueue {@code close.run-checks} for each entity's earliest non-CLOSED REGULAR period that
     * ended before today (once per period and business date).
     */
    @Component
    static class CloseClockListener implements ClockAdvanceListener {
        private final LegalEntities entities;
        private final CloseStore store;
        private final JobQueue jobs;
        CloseClockListener(LegalEntities entities, CloseStore store, JobQueue jobs) {
            this.entities = entities;
            this.store = store;
            this.jobs = jobs;
        }

        @Override
        public void onAdvanced(UUID tenantId, LocalDate from, LocalDate to) {
            for (LegalEntity entity : entities.list()) {
                store.earliestOpenEnded(entity.id(), to).ifPresent(p -> jobs.enqueueOnce(CloseJobs.RUN_CHECKS,
                        "close-checks:" + p.id() + ":" + to, new RunChecks(entity.id(), p.id())));
            }
        }
    }
}
