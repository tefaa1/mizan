package app.mizan.close.internal;

import app.mizan.ledger.LedgerNumbering;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The 12 auto-checks of docs/spec/r2b.md 3.3, one bean each. They read other modules only through their {@code v_*}
 * views and {@code fn_*} functions (SPEC 4.1); objects of a milestone that may be absent are guarded with
 * {@code to_regclass}.
 */
final class Checks {

    private Checks() {
    }

    static boolean exists(JdbcClient jdbc, String relation) {
        return jdbc.sql("select to_regclass(:r) is not null").param("r", relation).query(Boolean.class).single();
    }

    static long count(JdbcClient jdbc, String sql, CloseCheck.Context c) {
        return jdbc.sql("select count(*) from (" + sql + ") x").param("e", c.entityId()).param("pe", c.periodEnd())
                .query(Long.class).single();
    }

    static List<CloseCheck.Evidence> evidence(JdbcClient jdbc, String sql, CloseCheck.Context c, String kind) {
        return jdbc.sql(sql + " limit " + CloseCheck.Outcome.MAX_EVIDENCE).param("e", c.entityId())
                .param("pe", c.periodEnd())
                .query((rs, n) -> new CloseCheck.Evidence(kind, rs.getString("id"), rs.getString("label"),
                        (Long) rs.getObject("amount")))
                .list();
    }

    @Component
    static class EventsPosted implements CloseCheck {
        static final String SQL = """
                select e.id::text as id, e.event_key || ' ' || e.status as label, null::bigint as amount
                from ledger.v_business_event e
                where e.entity_id = :e and e.document_date <= :pe and e.status in ('PENDING', 'FAILED')
                order by e.document_date, e.event_key
                """;
        private final JdbcClient jdbc;

        EventsPosted(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public String key() {
            return "events_posted";
        }

        @Override
        public Outcome run(Context c) {
            return Outcome.of(count(jdbc, SQL, c), evidence(jdbc, SQL, c, "BUSINESS_EVENT"));
        }
    }

    @Component
    static class BankReconciled implements CloseCheck {
        static final String LINES = """
                select l.id::text as id, a.code || ' line ' || coalesce(l.line_no::text, '') || ' ' || l.value_date
                           || ' ' || l.state as label, l.amount_minor as amount
                from banking.v_bank_line l
                         join banking.v_money_account a on a.id = l.money_account_id
                where a.entity_id = :e and a.state = 'ACTIVE' and a.kind in ('BANK', 'CARD', 'WALLET')
                  and a.opening_date < :pe and l.value_date <= :pe and l.state in ('UNMATCHED', 'PROPOSED')
                order by a.code, l.value_date, l.line_no
                """;
        static final String ACCOUNTS = """
                select a.id::text as id, a.code || ' statement missing through ' || :pe as label, null::bigint as amount
                from banking.v_money_account a
                where a.entity_id = :e and a.state = 'ACTIVE' and a.kind in ('BANK', 'CARD', 'WALLET')
                  and a.opening_date < :pe
                  and (a.last_statement_end_date is null or a.last_statement_end_date < :pe)
                order by a.code
                """;
        private final JdbcClient jdbc;

        BankReconciled(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public String key() {
            return "bank_reconciled";
        }

        @Override
        public Outcome run(Context c) {
            List<Evidence> evidence = new ArrayList<>(evidence(jdbc, LINES, c, "BANK_LINE"));
            evidence.addAll(evidence(jdbc, ACCOUNTS, c, "ACCOUNT"));
            return Outcome.of(count(jdbc, LINES, c) + count(jdbc, ACCOUNTS, c), evidence);
        }
    }

    @Component
    static class SuspenseZero implements CloseCheck {
        static final String SQL = """
                select b.account_id::text as id, b.account_code || ' balance' as label, b.balance_minor as amount
                from ledger.fn_account_balances(:e, :pe) b
                where b.account_system_key = 'SUSPENSE' and b.balance_minor <> 0
                """;
        private final JdbcClient jdbc;

        SuspenseZero(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public String key() {
            return "suspense_zero";
        }

        @Override
        public Outcome run(Context c) {
            return Outcome.of(count(jdbc, SQL, c), evidence(jdbc, SQL, c, "ACCOUNT"));
        }
    }

    /** "Unverified" = a statement still PENDING (spot check or revision approval outstanding, docs/spec/intake.md). */
    @Component
    static class NoUnverifiedStatements implements CloseCheck {
        static final String SQL = """
                select s.id::text as id, s.kind || ' ' || coalesce(s.statement_ref, s.statement_key) as label,
                       s.closing_balance_minor as amount
                from intake.v_statement s
                where s.entity_id = :e and s.period_start <= :pe and s.state = 'PENDING'
                  and s.kind in ('REMITTANCE', 'WALLET', 'PAYOUT', 'MARKETPLACE', 'BANK', 'CARD')
                order by s.period_start, s.kind
                """;
        private final JdbcClient jdbc;

        NoUnverifiedStatements(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public String key() {
            return "no_unverified_statements";
        }

        @Override
        public Outcome run(Context c) {
            return Outcome.of(count(jdbc, SQL, c), evidence(jdbc, SQL, c, "STATEMENT"));
        }
    }

    @Component
    static class CashAtCourierAged implements CloseCheck {
        static final String SQL = """
                select o.id::text as id, o.item_key || ' opened ' || o.opened_on as label, o.balance_minor as amount
                from ledger.v_open_item o
                where o.entity_id = :e and o.account_system_key = 'CASH_AT_COURIER' and o.balance_minor <> 0
                  and o.opened_on <= :pe
                  and platform_business_days_between(:cal, o.opened_on, :pe) > :threshold
                  and not exists (select 1
                                  from disputes.v_exception x
                                  where x.entity_id = o.entity_id
                                    and x.awb = substr(o.item_key, length('SHIPMENT:') + 1)
                                    and (x.claim_id is not null
                                      or x.state in ('ACCEPTED', 'REJECTED', 'PARTIAL', 'RECOVERED',
                                                     'WRITE_OFF_REQUESTED', 'WRITTEN_OFF', 'DISMISSED')))
                order by o.opened_on, o.item_key
                """;
        private final JdbcClient jdbc;

        CashAtCourierAged(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public String key() {
            return "cash_at_courier_aged";
        }

        @Override
        public Outcome run(Context c) {
            int threshold = c.setting("cashAtCourierThresholdBd", 30);
            long count = jdbc.sql("select count(*) from (" + SQL + ") x").param("e", c.entityId())
                    .param("pe", c.periodEnd()).param("cal", c.calendarId()).param("threshold", threshold)
                    .query(Long.class).single();
            List<Evidence> evidence = jdbc.sql(SQL + " limit 50").param("e", c.entityId())
                    .param("pe", c.periodEnd()).param("cal", c.calendarId()).param("threshold", threshold)
                    .query((rs, n) -> new Evidence("OPEN_ITEM", rs.getString("id"), rs.getString("label"),
                            rs.getLong("amount")))
                    .list();
            return Outcome.of(count, evidence);
        }
    }

    @Component
    static class OpenItemsTie implements CloseCheck {
        static final String SQL = """
                select r.check_id as id, r.check_id || ': ' || r.violations as label, r.violations as amount
                from ledger.fn_invariant_report() r
                where r.check_id in ('open_items_match_postings', 'open_items_not_crossed')
                  and coalesce(r.violations, 0) > 0
                  and r.tenant_id = (select l.tenant_id from legal_entity l where l.id = :e)
                """;
        private final JdbcClient jdbc;

        OpenItemsTie(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public String key() {
            return "open_items_tie";
        }

        @Override
        public Outcome run(Context c) {
            List<Evidence> rows = evidence(jdbc, SQL, c, "ACCOUNT");
            long violations = rows.stream().mapToLong(r -> r.amountMinor() == null ? 0 : r.amountMinor()).sum();
            return Outcome.of(violations,
                    rows.stream().map(r -> new Evidence("ACCOUNT", r.id(), r.label(), null)).toList());
        }
    }

    /**
     * R2a: an approved bill's open amount equals its BILL:/EMP: open item, and a paid advance's its ADV:/SUPADV: item.
     * The item moves when a payment is released, not when it is scheduled, so only released allocations count;
     * NOT_APPLICABLE without payables.
     */
    @Component
    static class ApAdvancesTie implements CloseCheck {
        static final String SQL = """
                select x.id, x.label, x.amount
                from (select b.id::text as id, coalesce(b.number, b.vendor_invoice_number, b.open_item_key) as label,
                             (b.total_minor - b.settled_externally_minor - coalesce(p.released, 0))::bigint as amount,
                             b.open_item_key as item_key, b.approved_on as since
                      from payables.v_bill b
                               left join (select a.bill_id, sum(abs(a.amount_minor)) as released
                                          from payables.v_payment_allocation a
                                          where a.entity_id = :e
                                            and a.payment_state in ('SENT', 'PRESENTED', 'CLEARED')
                                          group by a.bill_id) p on p.bill_id = b.id
                      where b.entity_id = :e and b.approved_on is not null and b.approved_on <= :pe
                        and b.voided_on is null
                      union all
                      select p.id::text, p.number, p.advance_open_minor, p.advance_key, p.released_on
                      from payables.v_payment p
                      where p.entity_id = :e and p.kind in ('ADVANCE', 'PREPAYMENT')
                        and p.state in ('SENT', 'PRESENTED', 'CLEARED') and p.released_on <= :pe) x
                         left join ledger.v_open_item o on o.entity_id = :e and o.item_key = x.item_key
                where x.amount <> abs(coalesce(o.balance_minor, 0))
                order by x.since, x.id
                """;
        private final JdbcClient jdbc;

        ApAdvancesTie(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public String key() {
            return "ap_advances_tie";
        }

        @Override
        public Outcome run(Context c) {
            if (!exists(jdbc, "payables.v_bill")) {
                return Outcome.notApplicable();
            }
            return Outcome.of(count(jdbc, SQL, c), evidence(jdbc, SQL, c, "OPEN_ITEM"));
        }
    }

    /** Numbers pending journals first ({@code LedgerNumbering.numberNow}), then looks for unnumbered ones. */
    @Component
    static class JournalsNumbered implements CloseCheck {
        static final String SQL = """
                select j.id::text as id, j.period_code || ' ' || coalesce(j.description, '') as label,
                       null::bigint as amount
                from ledger.v_journal j
                         join ledger.v_fiscal_period p on p.id = j.period_id
                where j.entity_id = :e and p.end_date <= :pe and j.number is null
                order by j.created_at
                """;
        private final JdbcClient jdbc;
        private final LedgerNumbering numbering;

        JournalsNumbered(JdbcClient jdbc, LedgerNumbering numbering) {
            this.jdbc = jdbc;
            this.numbering = numbering;
        }

        @Override
        public String key() {
            return "journals_numbered";
        }

        @Override
        public Outcome run(Context c) {
            numbering.numberNow(c.entityId());
            return Outcome.of(count(jdbc, SQL, c), evidence(jdbc, SQL, c, "JOURNAL"));
        }
    }

    /** INFO: WARN with the FEEINV items pending evidence longer than the threshold; never FAIL. */
    @Component
    static class FeeVatPending implements CloseCheck {
        static final String SQL = """
                select coalesce(t.document_id::text, t.feeinv_key) as id,
                       t.provider_code || ' ' || t.feeinv_key || ' ' || t.status as label,
                       t.pending_vat_minor as amount
                from tax.fn_fee_invoice_tieout(:e, :month) t
                where t.pending_vat_minor <> 0
                  and (t.pending_since is null
                    or platform_business_days_between(:cal, t.pending_since, :pe) > :threshold)
                order by t.provider_code
                """;
        private final JdbcClient jdbc;

        FeeVatPending(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public String key() {
            return "fee_vat_pending";
        }

        @Override
        public Outcome run(Context c) {
            List<Evidence> rows = jdbc.sql(SQL).param("e", c.entityId()).param("month", c.periodCode())
                    .param("cal", c.calendarId()).param("pe", c.periodEnd())
                    .param("threshold", c.setting("feeVatPendingThresholdBd", 10))
                    .query((rs, n) -> new Evidence("FEE_INVOICE", rs.getString("id"), rs.getString("label"),
                            rs.getLong("amount")))
                    .list();
            return new Outcome(rows.isEmpty() ? "PASS" : "WARN", rows.size(), rows);
        }
    }

    @Component
    static class OutputCoverage implements CloseCheck {
        static final String SQL = """
                select f.finding_key as id,
                       f.type || ' ' || coalesce(f.order_number, f.document_ref, f.finding_key) as label,
                       f.difference_vat_minor as amount
                from tax.fn_output_coverage(:e, :period, :today) f
                where coalesce(f.resolution, 'UNRESOLVED') = 'UNRESOLVED'
                order by f.type, f.finding_key
                """;
        private final JdbcClient jdbc;

        OutputCoverage(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public String key() {
            return "output_coverage";
        }

        @Override
        public Outcome run(Context c) {
            List<Evidence> rows = jdbc.sql(SQL).param("e", c.entityId()).param("period", c.periodId())
                    .param("today", c.today())
                    .query((rs, n) -> new Evidence("FINDING", rs.getString("id"), rs.getString("label"),
                            (Long) rs.getObject("amount")))
                    .list();
            return Outcome.of(rows.size(), rows);
        }
    }

    /**
     * Reads the INVENTORY_TRUE_UP procedure task of the period: NOT_APPLICABLE without a PUBLISHED STOCK_SNAPSHOT dated
     * the period end, PENDING until the procedure ran, FAIL while the approval is pending or rejected, PASS when the
     * variance is 0 or the approved event is POSTED.
     */
    @Component
    static class InventoryTrueUp implements CloseCheck {
        static final String SNAPSHOT = """
                select count(*) from intake.v_statement s
                where s.entity_id = :e and s.kind = 'STOCK_SNAPSHOT' and s.state = 'PUBLISHED'
                  and s.statement_date = :pe
                """;
        static final String TASK = """
                select t.data ->> 'varianceMinor' as variance, t.data ->> 'approvalRequestId' as approval,
                       t.data ->> 'eventKey' as event_key,
                       (select r.state from public.v_approval_request r
                        where r.id = cast(t.data ->> 'approvalRequestId' as uuid)) as approval_state,
                       (select e.status from ledger.v_business_event e
                        where e.entity_id = t.entity_id and e.event_key = t.data ->> 'eventKey') as event_status
                from close.v_close_task t
                where t.entity_id = :e and t.period_id = :period and t.task_key = 'procedure.inventory_true_up'
                """;
        private final JdbcClient jdbc;

        InventoryTrueUp(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public String key() {
            return "inventory_true_up";
        }

        @Override
        public Outcome run(Context c) {
            long snapshots = jdbc.sql(SNAPSHOT).param("e", c.entityId()).param("pe", c.periodEnd())
                    .query(Long.class).single();
            if (snapshots == 0) {
                return Outcome.notApplicable();
            }
            record Task(String variance, String approval, String eventKey, String approvalState,
                    String eventStatus) {
            }
            Task t = jdbc.sql(TASK).param("e", c.entityId()).param("period", c.periodId())
                    .query((rs, n) -> new Task(rs.getString("variance"), rs.getString("approval"),
                            rs.getString("event_key"), rs.getString("approval_state"), rs.getString("event_status")))
                    .optional().orElse(null);
            if (t == null || t.variance() == null) {
                return Outcome.pending();
            }
            if (Long.parseLong(t.variance()) == 0) {
                return Outcome.of(0, List.of());
            }
            List<Evidence> evidence = t.approval() == null ? List.of()
                    : List.of(new Evidence("APPROVAL", t.approval(), "INVENTORY_TRUE_UP " + t.approvalState(),
                            Math.abs(Long.parseLong(t.variance()))));
            if ("APPROVED".equals(t.approvalState())) {
                return "POSTED".equals(t.eventStatus()) ? Outcome.of(0, evidence)
                        : new Outcome("PENDING", 0, evidence);
            }
            return new Outcome("FAIL", 1, evidence);
        }
    }

    @Component
    static class TrialBalance implements CloseCheck {
        static final String FUNCTIONAL = """
                select coalesce(sum(b.balance_minor), 0) from ledger.fn_account_balances(:e, :pe) b
                """;
        static final String CURRENCIES = """
                select p.txn_currency as id, p.txn_currency || ' does not balance' as label,
                       sum(p.txn_amount_minor)::bigint as amount
                from ledger.v_posting p
                         join ledger.v_fiscal_period fp on fp.id = p.period_id
                where p.entity_id = :e and fp.start_date <= :pe
                group by p.txn_currency
                having sum(p.txn_amount_minor) <> 0
                """;
        private final JdbcClient jdbc;

        TrialBalance(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public String key() {
            return "trial_balance";
        }

        @Override
        public Outcome run(Context c) {
            long functional = jdbc.sql(FUNCTIONAL).param("e", c.entityId()).param("pe", c.periodEnd())
                    .query(Long.class).single();
            List<Evidence> evidence = new ArrayList<>(evidence(jdbc, CURRENCIES, c, "ACCOUNT"));
            if (functional != 0) {
                evidence.addFirst(new Evidence("ACCOUNT", "FUNCTIONAL", "functional balances do not sum to 0",
                        functional));
            }
            return Outcome.of(evidence.size(), evidence);
        }
    }
}
