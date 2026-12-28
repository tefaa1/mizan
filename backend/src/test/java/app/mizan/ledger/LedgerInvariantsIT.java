package app.mizan.ledger;

import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The database invariants of V13 (docs/spec/ledger.md 7): every SQLSTATE the triggers and constraints raise, on rows
 * written directly (as the owner, so nothing but the database guards them), and break-the-guard: with the balance
 * trigger disabled inside a rolled-back transaction, the invariant report sees the unbalanced journal.
 */
@PlatformDataTest
class LedgerInvariantsIT {

    @Autowired
    ApplicationContext context;

    TestBooks books;
    UUID november;
    UUID cash;
    UUID sales;
    UUID cashAtCourier;
    UUID header;

    @BeforeEach
    void setUp() {
        books = TestBooks.install(context);
        november = period("2026-11");
        cash = books.account("1110");
        sales = books.account("4100");
        cashAtCourier = books.account("1200");
        header = books.account("1000");
    }

    UUID period(String code) {
        return owner().sql("select id from ledger.fiscal_period where entity_id = :e and code = :c")
                .param("e", books.entity()).param("c", code).query(UUID.class).single();
    }

    /** A posting line: account, currency, transaction amount, functional amount, key. */
    record L(UUID account, String currency, long txn, long functional, String key) {

        static L egp(UUID account, long amount) {
            return new L(account, "EGP", amount, amount, null);
        }
    }

    /** Inserts a journal and its lines in one statement (as the triggers expect) and returns the journal id. */
    UUID journal(JdbcClient jdbc, UUID period, String kind, UUID event, Integer generation, UUID reverses,
            List<L> lines) {
        UUID id = Ids.newId();
        List<String> ids = new ArrayList<>();
        List<String> accounts = new ArrayList<>();
        List<String> currencies = new ArrayList<>();
        List<Long> txns = new ArrayList<>();
        List<Long> functionals = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (L l : lines) {
            ids.add(Ids.newId().toString());
            accounts.add(l.account().toString());
            currencies.add(l.currency());
            txns.add(l.txn());
            functionals.add(l.functional());
            keys.add(l.key());
        }
        jdbc.sql("""
                        with j as (
                            insert into ledger.journal (id, tenant_id, entity_id, period_id, document_date, kind,
                                                        source_module, source_type, business_event_id, generation,
                                                        reverses_journal_id, description, created_at)
                            values (:id, :tenant, :entity, :period, :date, :kind, 'test', 'test', :event, :generation,
                                    :reverses, 'invariant test', now())
                            returning id
                        )
                        insert into ledger.posting (id, tenant_id, entity_id, journal_id, line_no, account_id,
                                                    txn_currency, txn_amount_minor, functional_amount_minor,
                                                    open_item_key, line_kind, document_date, period_id, created_at)
                        select u.id, :tenant, :entity, (select id from j), u.n, u.account, u.ccy, u.txn, u.fn, u.key,
                               'NORMAL', :date, :period, now()
                        from unnest(cast(:ids as uuid[]), cast(:accounts as uuid[]), cast(:ccys as text[]),
                                    cast(:txns as bigint[]), cast(:fns as bigint[]), cast(:keys as text[]))
                             with ordinality as u(id, account, ccy, txn, fn, key, n)
                        """)
                .param("id", id).param("tenant", books.tenant()).param("entity", books.entity())
                .param("period", period).param("date", dateOf(period)).param("kind", kind).param("event", event)
                .param("generation", generation).param("reverses", reverses)
                .param("ids", ids.toArray(String[]::new)).param("accounts", accounts.toArray(String[]::new))
                .param("ccys", currencies.toArray(String[]::new)).param("txns", txns.toArray(Long[]::new))
                .param("fns", functionals.toArray(Long[]::new)).param("keys", keys.toArray(String[]::new))
                .update();
        return id;
    }

    LocalDate dateOf(UUID period) {
        return owner().sql("select start_date from ledger.fiscal_period where id = :id").param("id", period)
                .query(LocalDate.class).single();
    }

    UUID journal(UUID period, List<L> lines) {
        return journal(owner(), period, "ADJUSTMENT", null, null, null, lines);
    }

    String failure(Runnable r) {
        Throwable t = catchThrowable(r::run);
        assertThat(t).as("the database refused the rows").isNotNull();
        return sqlState(t);
    }

    String message(Runnable r) {
        return String.valueOf(catchThrowable(r::run));
    }

    UUID event() {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into ledger.business_event (id, tenant_id, entity_id, event_type, event_key, document_date,
                                                           source_module, source_type, source_id, payload, created_at)
                        values (:id, :t, :e, 'CashCollected', :key, '2026-11-01', 'test', 'test', :id, '{}', now())
                        """)
                .param("id", id).param("t", books.tenant()).param("e", books.entity())
                .param("key", "CashCollected:" + id).update();
        return id;
    }

    @Test
    void balancedJournalsAreAccepted() {
        journal(november, List.of(L.egp(cash, 100), L.egp(sales, -100)));
    }

    @Test
    void unbalancedJournalsRaiseMz002() {
        assertThat(failure(() -> journal(november, List.of(L.egp(cash, 100), L.egp(sales, -90))))).isEqualTo("MZ002");
        // functional balanced, the USD lines are not
        assertThat(failure(() -> journal(november, List.of(new L(cash, "USD", 10, 500, null),
                new L(sales, "USD", -5, -500, null))))).isEqualTo("MZ002");
        assertThat(failure(() -> journal(november, List.of(L.egp(cash, 100))))).isEqualTo("MZ002");
    }

    @Test
    void addingLinesToAnExistingJournalRaisesMz008() {
        UUID j = journal(november, List.of(L.egp(cash, 100), L.egp(sales, -100)));
        assertThat(failure(() -> owner().sql("""
                        insert into ledger.posting (id, tenant_id, entity_id, journal_id, line_no, account_id,
                                                    txn_currency, txn_amount_minor, functional_amount_minor, line_kind,
                                                    document_date, period_id, created_at)
                        select gen_random_uuid(), tenant_id, entity_id, id, v.n, :account, 'EGP', v.a, v.a, 'NORMAL',
                               document_date, period_id, now()
                        from ledger.journal, (values (9, 50), (10, -50)) v(n, a) where id = :j
                        """).param("account", cash).param("j", j).update()))
                .isEqualTo("MZ008");
    }

    @Test
    void numbersNeverChangeMz008() {
        UUID j = journal(november, List.of(L.egp(cash, 100), L.egp(sales, -100)));
        owner().sql("select ledger.fn_number_journals(:e, now())").param("e", books.entity()).query().singleRow();
        assertThat(failure(() -> owner().sql("update ledger.journal set number = 'X-1' where id = :id")
                .param("id", j).update())).isEqualTo("MZ008");
    }

    @Test
    void postingIntoAClosedPeriodRaisesMz001() {
        owner().sql("update ledger.fiscal_period set status = 'CLOSED', closed_at = now() where id = :id")
                .param("id", november).update();
        assertThat(failure(() -> journal(owner(), november, "RULE", null, null, null,
                List.of(L.egp(cash, 100), L.egp(sales, -100))))).isEqualTo("MZ001");
        owner().sql("update ledger.fiscal_period set status = 'SOFT_CLOSED', closed_at = null where id = :id")
                .param("id", november).update();
        assertThat(failure(() -> journal(owner(), november, "RULE", null, null, null,
                List.of(L.egp(cash, 100), L.egp(sales, -100))))).isEqualTo("MZ001");
        // a manual adjustment is the only kind a SOFT_CLOSED period accepts
        journal(november, List.of(L.egp(cash, 100), L.egp(sales, -100)));
    }

    @Test
    void generationsAndReversalsRaiseMz005AndMz006() {
        UUID event = event();
        List<L> lines = List.of(L.egp(cash, 100), L.egp(sales, -100));
        List<L> negated = List.of(L.egp(cash, -100), L.egp(sales, 100));
        assertThat(failure(() -> journal(owner(), november, "RULE", event, 2, null, lines))).isEqualTo("MZ005");
        UUID first = journal(owner(), november, "RULE", event, 1, null, lines);
        assertThat(failure(() -> journal(owner(), november, "RULE", event, 2, null, lines))).isEqualTo("MZ005");
        assertThat(failure(() -> journal(owner(), november, "RULE", event, 1, null, lines))).isEqualTo("23505");
        UUID reversal = journal(owner(), november, "REVERSAL", null, null, first, negated);
        journal(owner(), november, "RULE", event, 2, null, lines);
        assertThat(failure(() -> journal(owner(), november, "REVERSAL", null, null, reversal, lines)))
                .isEqualTo("MZ006");
        assertThat(failure(() -> journal(owner(), november, "REVERSAL", null, null, first, negated)))
                .isEqualTo("23505");
    }

    @Test
    void accountRulesAreCheckViolationsNamedAfterTheRule() {
        assertThat(message(() -> journal(november, List.of(L.egp(header, 100), L.egp(sales, -100)))))
                .contains("posting_account_header");
        assertThat(message(() -> journal(november, List.of(L.egp(cashAtCourier, 100), L.egp(sales, -100)))))
                .contains("posting_control_account_key");
        assertThat(message(() -> journal(november, List.of(new L(cash, "EGP", 100, 100, "SHIPMENT:X"),
                L.egp(sales, -100))))).contains("posting_key_on_plain_account");
        assertThat(failure(() -> journal(november, List.of(L.egp(header, 100), L.egp(sales, -100)))))
                .isEqualTo("23514");
        // a functional-currency line must carry one amount
        assertThat(message(() -> journal(november, List.of(new L(cash, "EGP", 100, 90, null),
                new L(sales, "EGP", -100, -90, null))))).contains("two different amounts");
    }

    @Test
    void anOpenItemCannotCrossItsSideMz003() {
        Throwable t = catchThrowable(() -> owner().sql("""
                        insert into ledger.open_item (id, tenant_id, entity_id, account_id, item_key, side, currency,
                                                      balance_minor, functional_balance_minor, original_minor,
                                                      opened_on, last_movement_on, posting_count, created_at)
                        values (:id, :t, :e, :a, 'SHIPMENT:CROSS', 'DEBIT', 'EGP', -5, -5, 10, '2026-11-01',
                                '2026-11-01', 1, now())
                        """).param("id", Ids.newId()).param("t", books.tenant()).param("e", books.entity())
                .param("a", cashAtCourier).update());
        assertThat(sqlState(t)).isEqualTo("23514");
        assertThat(String.valueOf(t)).contains("open_item_side_check");
    }

    @Test
    void breakTheGuardTheReportSeesAnUnbalancedJournal() {
        // one DataSource instance for the transaction manager and the client, so the ALTER is inside the transaction
        javax.sql.DataSource ds = TestcontainersConfiguration.ownerDataSource();
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        JdbcClient jdbc = JdbcClient.create(ds);
        assertThat(books.invariants().get("journals_balanced_functional")).isZero();
        Long seen;
        try {
            seen = tx.execute(status -> {
            jdbc.sql("alter table ledger.posting disable trigger posting_after_insert").update();
            journal(jdbc, november, "ADJUSTMENT", null, null, null, List.of(L.egp(cash, 100), L.egp(sales, -90)));
            Long violations = jdbc.sql("""
                            select violations from ledger.fn_invariant_report()
                            where tenant_id = :t and check_id = 'journals_balanced_functional'
                            """).param("t", books.tenant()).query(Long.class).single();
            status.setRollbackOnly();
            return violations;
            });
        } finally {
            // never leave the shared database without its guard, whatever happened above
            owner().sql("alter table ledger.posting enable trigger posting_after_insert").update();
        }
        assertThat(seen).isEqualTo(1L);
        assertThat(books.invariants().get("journals_balanced_functional")).isZero();
        // the guard is back
        assertThat(failure(() -> journal(november, List.of(L.egp(cash, 100), L.egp(sales, -90))))).isEqualTo("MZ002");
    }
}
