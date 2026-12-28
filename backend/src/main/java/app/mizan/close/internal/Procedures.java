package app.mizan.close.internal;

import app.mizan.close.CloseJobs;
import app.mizan.close.EventReversal;
import app.mizan.close.FxRevalued;
import app.mizan.close.InventoryTrueUpApproved;
import app.mizan.close.RecurringJournalPosted;
import app.mizan.close.web.ProcedureResult;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.money.Currencies;
import app.mizan.platform.money.Money;
import app.mizan.platform.web.DomainException;
import app.mizan.settlement.AccrueExpectedFees;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The close procedures ACCRUALS, FX_REVALUATION and INVENTORY_TRUE_UP (docs/spec/r2b.md 4.6). Each is idempotent
 * through its event keys: a second run answers the first run's keys with {@code alreadyPosted: true}.
 */
@Service
public class Procedures {

    static final String SOURCE = "close";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AuditLog audit;
    private final CloseService close;
    private final CloseStore store;
    private final BusinessEvents events;
    private final Approvals approvals;
    private final JobQueue jobs;

    Procedures(JdbcClient jdbc, JsonMapper json, AuditLog audit, CloseService close, CloseStore store,
            BusinessEvents events, Approvals approvals, JobQueue jobs) {
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
        this.close = close;
        this.store = store;
        this.events = events;
        this.approvals = approvals;
        this.jobs = jobs;
    }

    @Transactional
    public ProcedureResult run(UUID entityId, UUID periodId, String procedure, UUID snapshotStatementId,
            UUID actorId) {
        if ("CHECKS".equals(procedure)) {
            return close.runChecks(entityId, periodId, actorId);
        }
        if (!CloseTemplate.PROCEDURES.contains(procedure)) {
            throw DomainException.notFound("procedure", procedure);
        }
        close.lockEntity(entityId);
        CloseStore.PeriodRow period = close.prepared(entityId, periodId);
        if (!"OPEN".equals(period.status())) {
            throw new DomainException("period_not_open", "Procedures run only while the period is OPEN.",
                    HttpStatus.CONFLICT, Map.of("status", period.status()));
        }
        String taskKey = "procedure." + procedure.toLowerCase();
        CloseStore.TaskRow task = store.task(periodId, taskKey).orElseThrow(
                () -> new DomainException("procedure_not_in_template", "The close template has no " + procedure,
                        HttpStatus.CONFLICT));
        LegalEntity entity = close.entity(entityId);
        ProcedureResult result = switch (procedure) {
            case "ACCRUALS" -> accruals(entity, period, task);
            case "FX_REVALUATION" -> fxRevaluation(entity, period, task);
            default -> inventoryTrueUp(entity, period, task, snapshotStatementId, actorId);
        };
        audit.recordForEntity(entityId, "close.procedure_run", "close_task", task.id().toString(),
                "Ran " + procedure + " for " + period.code(),
                Map.of("procedure", procedure, "alreadyPosted", result.alreadyPosted(),
                        "eventKeys", result.eventKeys()));
        close.refreshRules(period);
        CloseStore.TaskRow after = store.task(task.id()).orElseThrow();
        return new ProcedureResult(result.procedure(), task.id(), after.state(), result.summary(),
                result.eventKeys(), result.alreadyPosted(), result.approvalRequestId(), List.of());
    }

    private boolean submitted(UUID entityId, String key) {
        return jdbc.sql("select count(*) > 0 from ledger.v_business_event e where e.entity_id = :e and e.event_key = :k")
                .param("e", entityId).param("k", key).query(Boolean.class).single();
    }

    /** Submits the event unless its key exists; returns true when it already existed. */
    private boolean submit(LegalEntity entity, String type, String key, LocalDate date, String sourceType,
            UUID sourceId, Object payload) {
        if (submitted(entity.id(), key)) {
            return true;
        }
        events.submit(new BusinessEventDraft(entity.id(), type, key, date, SOURCE, sourceType, sourceId, payload));
        return false;
    }

    // --- ACCRUALS ---------------------------------------------------------------------------------------------------

    private ProcedureResult accruals(LegalEntity entity, CloseStore.PeriodRow period, CloseStore.TaskRow task) {
        record Template(UUID id, String code, int revision, String kind, String currency, int day, boolean autoReverse,
                String lines) {
        }
        // the revision in force on the period's occurrence date, which a later revision may have retired since
        List<Template> templates = jdbc.sql("""
                        select distinct on (r.code) r.id, r.code, r.revision, r.kind, r.currency, r.day_of_period,
                               r.auto_reverse, r.lines::text as lines
                        from close.v_recurring_journal r
                        where r.entity_id = :e and r.effective_from <= :pe
                          and (r.state = 'ACTIVE' and (r.effective_to is null or r.effective_to >= :ps)
                               or r.state = 'RETIRED' and r.activated_by is not null
                                  and r.effective_to >= least(cast(:ps as date) + r.day_of_period - 1, cast(:pe as date)))
                        order by r.code, r.effective_from desc, r.revision desc
                        """).param("e", entity.id()).param("pe", period.end()).param("ps", period.start())
                .query((rs, n) -> new Template(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getInt("revision"), rs.getString("kind"), rs.getString("currency"),
                        rs.getInt("day_of_period"), rs.getBoolean("auto_reverse"), rs.getString("lines")))
                .list();
        LocalDate reverseOn = period.end().plusDays(1);
        List<String> keys = new ArrayList<>();
        boolean allExisted = true;
        for (Template t : templates) {
            LocalDate occurrence = period.start().plusDays(t.day() - 1L);
            if (occurrence.isAfter(period.end())) {
                occurrence = period.end();
            }
            List<RecurringJournalPosted.Line> lines = new ArrayList<>();
            for (JsonNode l : json.readTree(t.lines())) {
                lines.add(new RecurringJournalPosted.Line(l.path("accountCode").asString(), l.path("side").asString(),
                        l.path("amountMinor").asLong(), l.path("description").isString()
                        ? l.path("description").asString() : null));
            }
            String key = "RecurringJournalPosted:" + entity.code() + ":" + t.code() + ":" + period.code();
            allExisted &= submit(entity, "RecurringJournalPosted", key, occurrence, "recurring_journal", t.id(),
                    new RecurringJournalPosted(t.id(), t.code(), t.revision(), t.kind(), period.code(), occurrence,
                            t.currency(), lines, t.autoReverse(), t.autoReverse() ? reverseOn : null));
            keys.add(key);
            if (t.autoReverse()) {
                String reversal = "RecurringJournalReversed:" + entity.code() + ":" + t.code() + ":" + period.code();
                allExisted &= submit(entity, "RecurringJournalReversed", reversal, reverseOn, "recurring_journal",
                        t.id(), new EventReversal(key, reverseOn));
                keys.add(reversal);
            }
        }
        List<UUID> providers = jdbc.sql("""
                        select distinct c.provider_party_id from settlement.v_contract_terms c
                        where c.entity_id = :e and c.effective_from <= :pe
                        """).param("e", entity.id()).param("pe", period.end()).query(UUID.class).list();
        for (UUID provider : providers) {
            jobs.enqueueOnce(CloseJobs.SETTLEMENT_ACCRUE_EXPECTED_FEES,
                    "fee-accrual:" + entity.id() + ":" + period.id() + ":" + provider,
                    new AccrueExpectedFees(entity.id(), period.id(), period.code(), period.end(), reverseOn, provider));
        }
        ObjectNode data = (ObjectNode) task.data().deepCopy();
        data.set("eventKeys", json.valueToTree(keys));
        data.put("recurringJournals", templates.size());
        data.put("feeAccrualProviders", providers.size());
        String state = keys.isEmpty() && providers.isEmpty() ? "DONE"
                : "NOT_STARTED".equals(task.state()) || "BLOCKED".equals(task.state()) ? "IN_PROGRESS" : null;
        store.setData(task.id(), data, state);
        ObjectNode summary = json.createObjectNode();
        summary.put("recurringJournals", templates.size());
        summary.put("feeAccrualJobs", providers.size());
        return new ProcedureResult("ACCRUALS", task.id(), null, summary, keys, !keys.isEmpty() && allExisted, null,
                List.of());
    }

    // --- FX_REVALUATION ---------------------------------------------------------------------------------------------

    /** {@code round_half_up(txn x rate x 10^(functional digits - transaction digits))}. */
    static long revalue(long txnBalanceMinor, BigDecimal rate, String txnCurrency, String functionalCurrency) {
        int shift = Currencies.minorUnits(functionalCurrency) - Currencies.minorUnits(txnCurrency);
        return BigDecimal.valueOf(txnBalanceMinor).multiply(rate).movePointRight(shift)
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private ProcedureResult fxRevaluation(LegalEntity entity, CloseStore.PeriodRow period, CloseStore.TaskRow task) {
        CloseStore.TaskRow accruals = store.task(period.id(), "procedure.accruals").orElse(null);
        if (accruals != null && !accruals.finished()) {
            throw new DomainException("procedure_out_of_order", "Finish the accruals first.", HttpStatus.CONFLICT,
                    Map.of("requires", "ACCRUALS"));
        }
        String key = "FxRevalued:" + entity.code() + ":" + period.code();
        String reversal = "FxRevaluationReversed:" + entity.code() + ":" + period.code();
        if (submitted(entity.id(), key)) {
            return new ProcedureResult("FX_REVALUATION", task.id(), null, task.data().path("summary"),
                    List.of(key, reversal), true, null, List.of());
        }
        record Exposure(String code, String systemKey, String currency, long txn, long functional) {
        }
        List<Exposure> rows = jdbc.sql("""
                        select x.account_code, x.account_system_key, x.txn_currency, x.txn_balance_minor,
                               x.functional_balance_minor
                        from ledger.fn_fx_exposure(:e, :pe) x
                        order by x.account_code, x.txn_currency
                        """).param("e", entity.id()).param("pe", period.end())
                .query((rs, n) -> new Exposure(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                        rs.getLong(5)))
                .list();
        List<FxRevalued.Line> lines = new ArrayList<>();
        for (Exposure x : rows) {
            record Rate(UUID id, BigDecimal rate) {
            }
            Rate rate = jdbc.sql("""
                            select r.id, r.rate from ledger.v_fx_rate r
                            where r.base_currency = :base and r.quote_currency = :quote and r.kind = 'CLOSING'
                              and r.rate_date = :pe
                            order by r.id limit 1
                            """).param("base", x.currency()).param("quote", entity.functionalCurrency())
                    .param("pe", period.end())
                    .query((rs, n) -> new Rate(rs.getObject("id", UUID.class), rs.getBigDecimal("rate")))
                    .optional()
                    .orElseThrow(() -> new DomainException("fx_rate_missing",
                            "No CLOSING rate for " + x.currency() + " on " + period.end(), HttpStatus.CONFLICT,
                            Map.of("currency", x.currency(), "date", period.end().toString())));
            long revalued = revalue(x.txn(), rate.rate(), x.currency(), entity.functionalCurrency());
            long difference = revalued - x.functional();
            if (difference != 0) {
                lines.add(new FxRevalued.Line(x.code(), x.systemKey(), x.currency(), x.txn(), x.functional(),
                        rate.rate().toPlainString(), rate.id(), revalued, difference));
            }
        }
        ObjectNode summary = json.createObjectNode();
        summary.put("lines", lines.size());
        summary.put("differenceMinor", lines.stream().mapToLong(FxRevalued.Line::differenceMinor).sum());
        ObjectNode data = (ObjectNode) task.data().deepCopy();
        data.set("summary", summary);
        if (lines.isEmpty()) {
            summary.put("note", "nothing to revalue");
            store.setData(task.id(), data, "DONE");
            return new ProcedureResult("FX_REVALUATION", task.id(), null, summary, List.of(), false, null, List.of());
        }
        LocalDate reverseOn = period.end().plusDays(1);
        submit(entity, "FxRevalued", key, period.end(), "close_task", task.id(),
                new FxRevalued(period.code(), period.end(), "CLOSING", lines));
        submit(entity, "FxRevaluationReversed", reversal, reverseOn, "close_task", task.id(),
                new EventReversal(key, reverseOn));
        data.set("eventKeys", json.valueToTree(List.of(key, reversal)));
        data.set("lines", json.valueToTree(lines));
        store.setData(task.id(), data, "IN_PROGRESS".equals(task.state()) ? null : "IN_PROGRESS");
        return new ProcedureResult("FX_REVALUATION", task.id(), null, summary, List.of(key, reversal), false, null,
                List.of());
    }

    // --- INVENTORY_TRUE_UP ------------------------------------------------------------------------------------------

    private ProcedureResult inventoryTrueUp(LegalEntity entity, CloseStore.PeriodRow period, CloseStore.TaskRow task,
            UUID snapshotId, UUID actorId) {
        String key = "InventoryTrueUpApproved:" + entity.code() + ":" + period.code();
        JsonNode previous = task.data();
        if (previous.hasNonNull("approvalRequestId")) {
            String state = store.approvalState(UUID.fromString(previous.path("approvalRequestId").asString()));
            if ("PENDING".equals(state)) {
                throw new DomainException("approval_pending", "The true-up is waiting for approval.",
                        HttpStatus.CONFLICT, Map.of("approvalRequestId", previous.path("approvalRequestId").asString()));
            }
            if ("APPROVED".equals(state)) {
                return new ProcedureResult("INVENTORY_TRUE_UP", task.id(), null, previous, List.of(key), true,
                        UUID.fromString(previous.path("approvalRequestId").asString()), List.of());
            }
        }
        UUID snapshot = snapshotId != null ? snapshotId : jdbc.sql("""
                        select s.id from intake.v_statement s
                        where s.entity_id = :e and s.kind = 'STOCK_SNAPSHOT' and s.state = 'PUBLISHED'
                          and s.statement_date = :pe
                        order by s.published_at desc nulls last, s.revision desc limit 1
                        """).param("e", entity.id()).param("pe", period.end()).query(UUID.class).optional()
                .orElseThrow(() -> new DomainException("stock_snapshot_missing",
                        "Import a stock count dated " + period.end() + " first.", HttpStatus.CONFLICT));
        long valid = jdbc.sql("""
                        select count(*) from intake.v_statement s
                        where s.id = :s and s.entity_id = :e and s.kind = 'STOCK_SNAPSHOT' and s.state = 'PUBLISHED'
                          and s.statement_date = :pe
                        """).param("s", snapshot).param("e", entity.id()).param("pe", period.end())
                .query(Long.class).single();
        if (valid == 0) {
            throw new DomainException("stock_snapshot_missing", "No such published stock count.", HttpStatus.CONFLICT);
        }
        Map<String, Long> counted = new TreeMap<>();
        jdbc.sql("""
                        select l.payload ->> 'sku' as sku, sum((l.payload ->> 'qtyOnHand')::numeric)::bigint as qty
                        from intake.v_statement_line l
                        where l.statement_id = :s
                        group by 1
                        """).param("s", snapshot)
                .query(rs -> {
                    counted.put(rs.getString("sku"), rs.getLong("qty"));
                });
        Map<String, Long> costs = new TreeMap<>();
        jdbc.sql("select c.sku, c.unit_cost_minor from commerce.fn_sku_costs_at(:e, :pe) c")
                .param("e", entity.id()).param("pe", period.end())
                .query(rs -> {
                    costs.put(rs.getString(1), rs.getLong(2));
                });
        List<String> unknown = counted.keySet().stream().filter(s -> !costs.containsKey(s)).toList();
        if (!unknown.isEmpty()) {
            throw new DomainException("unknown_sku", "The stock count lists SKUs the catalog does not know.",
                    HttpStatus.UNPROCESSABLE_ENTITY, Map.of("skus", unknown));
        }
        Map<String, long[]> transit = new TreeMap<>();
        jdbc.sql("""
                        select g.sku, sum(g.qty)::bigint, sum(g.value_minor)::bigint
                        from commerce.fn_goods_in_transit(:e, :pe) g group by g.sku
                        """).param("e", entity.id()).param("pe", period.end())
                .query(rs -> {
                    transit.put(rs.getString(1), new long[] {rs.getLong(2), rs.getLong(3)});
                });
        long book = jdbc.sql("""
                        select coalesce(sum(b.balance_minor), 0) from ledger.fn_account_balances(:e, :pe) b
                        where b.account_system_key = 'INVENTORY'
                        """).param("e", entity.id()).param("pe", period.end()).query(Long.class).single();
        TrueUp trueUp = TrueUp.compute(counted, costs, transit, book);
        ObjectNode data = json.createObjectNode();
        data.put("snapshotStatementId", snapshot.toString());
        data.put("bookValueMinor", trueUp.book());
        data.put("countedValueMinor", trueUp.counted());
        data.put("inTransitValueMinor", trueUp.inTransit());
        data.put("varianceMinor", trueUp.variance());
        data.set("lines", json.valueToTree(trueUp.lines()));
        data.put("eventKey", key);
        ObjectNode summary = (ObjectNode) data.deepCopy();
        summary.remove("lines");
        if (trueUp.variance() == 0) {
            store.setData(task.id(), data, "DONE");
            return new ProcedureResult("INVENTORY_TRUE_UP", task.id(), null, summary, List.of(), false, null,
                    List.of());
        }
        store.setData(task.id(), data, "IN_PROGRESS".equals(task.state()) ? null : "IN_PROGRESS");
        ApprovalRef ref = approvals.open(new app.mizan.platform.approvals.OpenApproval(entity.id(),
                ApprovalSubjectTypes.INVENTORY_TRUE_UP, task.id(), actorId,
                Money.of(Math.abs(trueUp.variance()), entity.functionalCurrency()),
                "Inventory true-up " + period.code() + ": variance "
                        + Money.of(trueUp.variance(), entity.functionalCurrency()), data));
        ObjectNode withApproval = (ObjectNode) store.task(task.id()).orElseThrow().data().deepCopy();
        withApproval.put("approvalRequestId", ref.requestId().toString());
        store.setData(task.id(), withApproval, null);
        return new ProcedureResult("INVENTORY_TRUE_UP", task.id(), null, summary, List.of(key), false,
                ref.requestId(), List.of());
    }

    /** INVENTORY_TRUE_UP approved: submit the event (the task is DONE once it is POSTED). */
    void trueUpApproved(UUID taskId, UUID approvalRequestId, UUID approverId) {
        CloseStore.TaskRow task = store.task(taskId).orElseThrow(() -> DomainException.notFound("close task", taskId));
        CloseStore.PeriodRow period = store.period(task.periodId());
        LegalEntity entity = close.entity(task.entityId());
        JsonNode d = task.data();
        List<InventoryTrueUpApproved.Line> lines = new ArrayList<>();
        for (JsonNode l : d.path("lines")) {
            lines.add(new InventoryTrueUpApproved.Line(l.path("sku").asString(), l.path("countedQty").asLong(),
                    l.path("inTransitQty").asLong(), l.path("unitCostMinor").asLong(), l.path("valueMinor").asLong(),
                    l.path("bookQtyUnknown").asBoolean()));
        }
        String key = d.path("eventKey").asString();
        submit(entity, "InventoryTrueUpApproved", key, period.end(), "close_task", taskId,
                new InventoryTrueUpApproved(period.code(), period.end(),
                        UUID.fromString(d.path("snapshotStatementId").asString()), approvalRequestId,
                        d.path("bookValueMinor").asLong(), d.path("countedValueMinor").asLong(),
                        d.path("inTransitValueMinor").asLong(), d.path("varianceMinor").asLong(), lines));
        ObjectNode data = (ObjectNode) d.deepCopy();
        data.set("eventKeys", json.valueToTree(List.of(key)));
        store.setData(taskId, data, null);
        audit.recordForEntity(entity.id(), "close.true_up_approved", "close_task", taskId.toString(),
                "Inventory true-up of " + period.code() + " approved", Map.of("eventKey", key));
    }

    /** INVENTORY_TRUE_UP rejected: the task is BLOCKED with the approver's reason. */
    void trueUpRejected(UUID taskId, String reason) {
        store.move(taskId, "BLOCKED", null, reason == null || reason.isBlank() ? "true-up rejected" : reason);
    }

    /** The true-up arithmetic (pure). */
    record TrueUp(long counted, long inTransit, long book, long variance, List<Map<String, Object>> lines) {

        static TrueUp compute(Map<String, Long> counted, Map<String, Long> costs, Map<String, long[]> transit,
                long book) {
            long countedValue = 0;
            long transitValue = 0;
            List<Map<String, Object>> lines = new ArrayList<>();
            TreeSet<String> skus = new TreeSet<>(counted.keySet());
            skus.addAll(transit.keySet());
            for (String sku : skus) {
                long qty = counted.getOrDefault(sku, 0L);
                long unit = costs.getOrDefault(sku, 0L);
                long[] t = transit.getOrDefault(sku, new long[] {0, 0});
                long value = Math.multiplyExact(qty, unit);
                countedValue += value;
                transitValue += t[1];
                Map<String, Object> line = new java.util.LinkedHashMap<>();
                line.put("sku", sku);
                line.put("countedQty", qty);
                line.put("inTransitQty", t[0]);
                line.put("unitCostMinor", unit);
                line.put("valueMinor", value + t[1]);
                line.put("bookQtyUnknown", true);
                lines.add(line);
            }
            return new TrueUp(countedValue, transitValue, book, countedValue + transitValue - book, lines);
        }
    }
}
