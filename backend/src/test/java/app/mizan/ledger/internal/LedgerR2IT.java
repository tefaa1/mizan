package app.mizan.ledger.internal;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.ledger.ChartOfAccounts;
import app.mizan.ledger.FxRates;
import app.mizan.ledger.Periods;
import app.mizan.ledger.TestBooks;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * LED lane R2 (r2a 4, r2b 4.2/7.1/11.1, r2c 2.2): realized FX by the trading-account method (the Orbit example), manual
 * journals as ADJUSTMENT into a SOFT_CLOSED period, the period transitions, entity_seq numbering and the R2 invariant
 * rows, the idempotent chart installer.
 */
@PlatformDataTest
class LedgerR2IT {

    @Autowired
    ApplicationContext context;

    @Autowired
    BusinessEvents events;

    @Autowired
    PostEventsHandler worker;

    @Autowired
    NumberJournalsHandler numbering;

    @Autowired
    FxRates rates;

    @Autowired
    Periods periods;

    @Autowired
    ChartOfAccounts chart;

    TestBooks books;

    @BeforeEach
    void setUp() {
        books = TestBooks.install(context);
    }

    UUID submit(String type, UUID source, LocalDate date, Object payload) {
        return asSystem(books.transactions(), books.tenant(), status -> events.submit(new BusinessEventDraft(
                books.entity(), type, type + ":" + source, date, "test", "test", source, payload)));
    }

    void runWorker() {
        while (TestJobRunners.runDue(context, worker, numbering) > 0) {
            // drain
        }
    }

    String status(UUID event) {
        return owner().sql("select status || coalesce(' ' || last_error, '') from ledger.business_event where id = :id")
                .param("id", event).query(String.class).single();
    }

    long functionalOn(String systemKey, UUID event) {
        return owner().sql("""
                        select coalesce(sum(p.functional_amount_minor), 0) from ledger.posting p
                        join ledger.journal j on j.id = p.journal_id
                        join ledger.account a on a.id = p.account_id
                        where j.business_event_id = :e and a.system_key = :k
                        """).param("e", event).param("k", systemKey).query(Long.class).single();
    }

    @Test
    void orbitUsdBillPaidInEgpPostsRealizedFxThroughTheTradingAccounts() {
        asSystem(books.transactions(), books.tenant(), s -> rates.record(LocalDate.of(2026, 11, 1), "USD", "EGP",
                new BigDecimal("48"), "TEST"));
        UUID billId = Ids.newId();
        String key = "BILL:" + billId;
        UUID bill = submit("BillApproved", billId, LocalDate.of(2026, 11, 6), Map.ofEntries(
                Map.entry("billId", billId.toString()), Map.entry("number", "BILL-1"), Map.entry("kind", "INVOICE"),
                Map.entry("partyId", books.swift().toString()), Map.entry("vendorInvoiceNumber", "ORB-1"),
                Map.entry("billDate", "2026-11-06"), Map.entry("dueDate", "2026-11-06"), Map.entry("currency", "USD"),
                Map.entry("apAccountKey", "ACCOUNTS_PAYABLE"), Map.entry("openItemKey", key),
                Map.entry("totalMinor", 100_000), Map.entry("payableMinor", 100_000),
                Map.entry("lines", List.of(Map.of("lineNo", 1, "accountId", books.account("6210").toString(),
                        "netMinor", 100_000, "vatMinor", 0, "rcVatMinor", 0, "taxCode", "EG-VAT-14",
                        "vatTreatment", "STANDARD")))));
        runWorker();
        assertThat(status(bill)).isEqualTo("POSTED");
        assertThat(owner().sql("select functional_balance_minor from ledger.open_item where item_key = :k")
                .param("k", key).query(Long.class).single()).isEqualTo(-4_800_000L);

        UUID paymentId = Ids.newId();
        UUID payment = submit("PaymentReleased", paymentId, LocalDate.of(2026, 11, 20), Map.ofEntries(
                Map.entry("paymentId", paymentId.toString()), Map.entry("number", "PAY-1"),
                Map.entry("kind", "SUPPLIER"), Map.entry("method", "TRANSFER"),
                Map.entry("partyId", books.swift().toString()), Map.entry("runNumber", "RUN-1"),
                Map.entry("currency", "EGP"), Map.entry("grossMinor", 4_900_000), Map.entry("discountMinor", 0),
                Map.entry("whtMinor", 0), Map.entry("amountMinor", 4_900_000),
                Map.entry("inTransitKey", "PAY:RUN-1:PAY-1"), Map.entry("releasedOn", "2026-11-20"),
                Map.entry("allocations", List.of(Map.of("openItemKey", key, "accountKey", "ACCOUNTS_PAYABLE",
                        "currency", "USD", "amountMinor", 100_000, "discountMinor", 0, "whtMinor", 0,
                        "billId", billId.toString())))));
        runWorker();
        assertThat(status(payment)).isEqualTo("POSTED");
        assertThat(books.item(key)).isZero();
        assertThat(functionalOn("ACCOUNTS_PAYABLE", payment)).isEqualTo(4_800_000L);
        assertThat(functionalOn("CURRENCY_EXCHANGE_USD", payment)).isEqualTo(-4_800_000L);
        assertThat(functionalOn("CURRENCY_EXCHANGE_EGP", payment)).isEqualTo(4_800_000L);
        assertThat(functionalOn("REALIZED_FX", payment)).isEqualTo(100_000L);
        assertThat(books.ledgerInvariants()).allSatisfy((check, violations) ->
                assertThat(violations).as(check).isIn(0L, null));
    }

    @Test
    void aUsdBillPaidInUsdPostsTheRateDifferenceWithoutTradingLegs() {
        asSystem(books.transactions(), books.tenant(), s -> {
            rates.record(LocalDate.of(2026, 11, 1), "USD", "EGP", new BigDecimal("48"), "TEST");
            return rates.record(LocalDate.of(2026, 11, 20), "USD", "EGP", new BigDecimal("49"), "TEST");
        });
        UUID billId = Ids.newId();
        String key = "BILL:" + billId;
        submit("BillApproved", billId, LocalDate.of(2026, 11, 6), Map.ofEntries(
                Map.entry("billId", billId.toString()), Map.entry("number", "BILL-2"), Map.entry("kind", "INVOICE"),
                Map.entry("partyId", books.swift().toString()), Map.entry("vendorInvoiceNumber", "ORB-2"),
                Map.entry("billDate", "2026-11-06"), Map.entry("dueDate", "2026-11-06"), Map.entry("currency", "USD"),
                Map.entry("apAccountKey", "ACCOUNTS_PAYABLE"), Map.entry("openItemKey", key),
                Map.entry("totalMinor", 100_000), Map.entry("payableMinor", 100_000),
                Map.entry("lines", List.of(Map.of("lineNo", 1, "accountId", books.account("6210").toString(),
                        "netMinor", 100_000, "vatMinor", 0, "rcVatMinor", 0, "taxCode", "EG-VAT-14",
                        "vatTreatment", "STANDARD")))));
        runWorker();
        UUID paymentId = Ids.newId();
        UUID payment = submit("PaymentReleased", paymentId, LocalDate.of(2026, 11, 20), Map.ofEntries(
                Map.entry("paymentId", paymentId.toString()), Map.entry("number", "PAY-2"),
                Map.entry("kind", "SUPPLIER"), Map.entry("method", "TRANSFER"),
                Map.entry("partyId", books.swift().toString()), Map.entry("runNumber", "RUN-2"),
                Map.entry("currency", "USD"), Map.entry("grossMinor", 100_000), Map.entry("discountMinor", 0),
                Map.entry("whtMinor", 0), Map.entry("amountMinor", 100_000),
                Map.entry("inTransitKey", "PAY:RUN-2:PAY-2"), Map.entry("releasedOn", "2026-11-20"),
                Map.entry("allocations", List.of(Map.of("openItemKey", key, "accountKey", "ACCOUNTS_PAYABLE",
                        "currency", "USD", "amountMinor", 100_000, "discountMinor", 0, "whtMinor", 0,
                        "billId", billId.toString())))));
        runWorker();
        assertThat(status(payment)).isEqualTo("POSTED");
        assertThat(books.item(key)).isZero();
        assertThat(functionalOn("ACCOUNTS_PAYABLE", payment)).isEqualTo(4_800_000L);
        assertThat(functionalOn("REALIZED_FX", payment)).isEqualTo(100_000L);
        assertThat(functionalOn("CURRENCY_EXCHANGE_USD", payment)).isZero();
        assertThat(functionalOn("CURRENCY_EXCHANGE_EGP", payment)).isZero();
        assertThat(books.ledgerInvariants()).allSatisfy((check, violations) ->
                assertThat(violations).as(check).isIn(0L, null));
    }

    @Test
    void periodsSoftCloseTakesAdjustmentsThenCloseNumbersWithEntitySeq() {
        UUID nov = owner().sql("select id from ledger.fiscal_period where entity_id = :e and code = '2026-11'")
                .param("e", books.entity()).query(UUID.class).single();
        int v = owner().sql("select version from ledger.fiscal_period where id = :id").param("id", nov)
                .query(Integer.class).single();
        Periods.PeriodView soft = asSystem(books.transactions(), books.tenant(),
                s -> periods.softClose(nov, v, null, "month end"));
        assertThat(soft.status().name()).isEqualTo("SOFT_CLOSED");

        UUID mj = Ids.newId();
        UUID manual = submit("ManualJournalApproved", mj, LocalDate.of(2026, 11, 30), Map.of(
                "approvalRequestId", mj.toString(), "documentDate", "2026-11-30", "description", "Accrue audit fee",
                "currency", "EGP",
                "lines", List.of(
                        Map.of("accountCode", "6210", "side", "DEBIT", "amountMinor", 500_000),
                        Map.of("accountCode", "2140", "side", "CREDIT", "amountMinor", 500_000))));
        UUID order = submit("OrderDelivered", Ids.newId(), LocalDate.of(2026, 11, 29),
                books.payloads().orderDelivered(Ids.newId(), "LEDR2A", 1));
        runWorker();
        assertThat(status(manual)).isEqualTo("POSTED");
        Map<String, Object> adj = owner().sql("""
                        select j.kind, j.late, fp.code from ledger.journal j
                        join ledger.fiscal_period fp on fp.id = j.period_id where j.business_event_id = :e
                        """).param("e", manual).query().singleRow();
        assertThat(adj).containsEntry("kind", "ADJUSTMENT").containsEntry("late", false)
                .containsEntry("code", "2026-11");
        Map<String, Object> late = owner().sql("""
                        select j.late, fp.code from ledger.journal j
                        join ledger.fiscal_period fp on fp.id = j.period_id where j.business_event_id = :e
                        """).param("e", order).query().singleRow();
        assertThat(late).containsEntry("late", true);

        Periods.Closed closed = asSystem(books.transactions(), books.tenant(),
                s -> periods.close(nov, soft.version(), null, "closed"));
        assertThat(closed.period().status().name()).isEqualTo("CLOSED");
        assertThat(owner().sql("select count(*) from ledger.journal where entity_id = :e and entity_seq is null")
                .param("e", books.entity()).query(Long.class).single()).isZero();
        assertThat(books.ledgerInvariants()).containsKeys("entity_seq_gapless", "frozen_balances_match")
                .allSatisfy((check, violations) -> assertThat(violations).as(check).isIn(0L, null));
        asSystem(books.transactions(), books.tenant(), s -> {
            periods.checkReopenable(nov);
            return null;
        });
    }

    @Test
    void chartInstallIsIdempotent() {
        int again = asSystem(books.transactions(), books.tenant(), s -> chart.install(books.entity(), "EG"));
        assertThat(again).isZero();
    }
}
