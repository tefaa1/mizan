package app.mizan.ledger.internal;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.ledger.EgEventPayloads;
import app.mizan.ledger.TestBooks;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.settlement.RemittanceVerified;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * The posting worker (docs/spec/ledger.md 9.2): one event of every EG type, submitted with the producers' payload
 * records, posts into the expected journals and open items; a bad event fails alone; NothingToPost; reversal of a
 * bank match; late routing; batches; numbering.
 */
@PlatformDataTest
class PostingWorkerIT {

    @Autowired
    ApplicationContext context;

    @Autowired
    BusinessEvents events;

    @Autowired
    PostEventsHandler worker;

    @Autowired
    NumberJournalsHandler numbering;

    TestBooks books;
    EgEventPayloads p;

    @BeforeEach
    void setUp() {
        books = TestBooks.install(context);
        p = books.payloads();
    }

    UUID submit(String type, String key, LocalDate date, String module, UUID source, Object payload) {
        return asSystem(books.transactions(), books.tenant(), status -> events.submit(new BusinessEventDraft(
                books.entity(), type, key, date, module, "test", source, payload)));
    }

    UUID submit(String type, UUID source, Object payload) {
        return submit(type, type + ":" + source, EgEventPayloads.DAY, "test", source, payload);
    }

    void runWorker() {
        while (TestJobRunners.runDue(context, worker, numbering) > 0) {
            // drain every wake-up and re-enqueue
        }
    }

    Map<String, Object> event(UUID id) {
        return owner().sql("""
                        select e.status, e.attempts, e.last_error,
                               (select count(*) from ledger.journal j where j.business_event_id = e.id) as journals
                        from ledger.business_event e where e.id = :id
                        """).param("id", id).query().singleRow();
    }

    @Test
    void everyEgEventTypePostsWithBalancedJournalsAndOpenItems() {
        UUID ledgerBank = books.account("1110");
        List<UUID> ids = new ArrayList<>();
        ids.add(submit("OrderDelivered", Ids.newId(), p.orderDelivered(Ids.newId(), "SWFA1", 1)));
        ids.add(submit("PartialDelivery", Ids.newId(), p.partialDelivery(Ids.newId(), "SWFB1")));
        ids.add(submit("RefusalFeeCollected", Ids.newId(), p.refusalFee(Ids.newId(), "SWFC1")));
        ids.add(submit("ExchangeDelivered", Ids.newId(), p.exchange(Ids.newId(), "SWFD1")));
        ids.add(submit("ReturnPickupRefundPaidByCourier", Ids.newId(), p.returnRefund(Ids.newId(), "SWFE1")));
        ids.add(submit("CashCollected", Ids.newId(), p.cashCollected(Ids.newId(), "SWFF1")));
        // the October statement: A and B in full, plus an unknown AWB that overflows to OVERPAY
        RemittanceVerified remit = p.remittance("SWIFT:SWF-2026-11", List.of("SWFA1", "SWFB1", "SWFZ9"),
                List.of(119_000L, 57_000L, 1_000L), List.of());
        ids.add(submit("RemittanceVerified", Ids.newId(), remit));
        UUID group = Ids.newId();
        ids.add(submit("BankLineMatched", group, p.bankMatched(group, ledgerBank, "REMIT:SWIFT:SWF-2026-11",
                remit.netMinor() - 40, -40)));
        ids.add(submit("BankMatchReversed", Ids.newId(), p.bankMatchReversed(group)));
        UUID group2 = Ids.newId();
        ids.add(submit("BankLineMatched", group2, p.bankMatched(group2, ledgerBank, "REMIT:SWIFT:SWF-2026-11",
                remit.netMinor(), 0)));
        ids.add(submit("BankLineCategorized", Ids.newId(), p.bankCharges(ledgerBank)));
        ids.add(submit("StatementRevised", Ids.newId(), p.revised("SWIFT:SWF-2026-11", true, "SWFC1", -700)));
        ids.add(submit("ClaimRecovered", Ids.newId(), p.claimRecovered("REMIT:SWIFT:CN-7", "SWFG1", "SWFD1")));
        ids.add(submit("WriteOffApproved", Ids.newId(), p.writeOffCod("SWFD1", 1_000)));
        UUID feeWriteOff = submit("WriteOffApproved", Ids.newId(), p.writeOffFee("SWFD1"));

        runWorker();

        for (UUID id : ids) {
            assertThat(event(id)).as(id.toString()).containsEntry("status", "POSTED").containsEntry("journals", 1L);
        }
        assertThat(event(feeWriteOff)).containsEntry("status", "POSTED").containsEntry("journals", 0L);

        assertThat(books.item("SHIPMENT:SWFA1")).isZero();
        assertThat(books.item("SHIPMENT:SWFB1")).isZero();
        assertThat(books.item("OVERPAY:SWIFT:SWF-2026-11")).isEqualTo(-1_000L - 700L);
        assertThat(books.item("SHIPMENT:SWFE1")).isEqualTo(-57_000L);
        assertThat(books.item("SHIPMENT:SWFD1")).isEqualTo(11_400L - 1_000L);
        assertThat(books.item("REMIT:SWIFT:SWF-2026-11")).isZero();
        assertThat(books.item("REMIT:SWIFT:CN-7")).isEqualTo(43_420L);
        assertThat(books.item("FEEINV:SWIFT:2026-11")).isEqualTo(3 * 420L - 420L);

        Map<String, Object> reversal = owner().sql("""
                        select j.kind, j.reverses_journal_id is not null as reverses, j.generation
                        from ledger.journal j join ledger.business_event e on e.id = j.business_event_id
                        where e.event_type = 'BankMatchReversed' and e.entity_id = :e
                        """).param("e", books.entity()).query().singleRow();
        assertThat(reversal).containsEntry("kind", "REVERSAL").containsEntry("reverses", true)
                .containsEntry("generation", 1);

        assertThat(owner().sql("select count(*) from ledger.journal where entity_id = :e and number is null")
                .param("e", books.entity()).query(Long.class).single()).isZero();
        assertThat(owner().sql("select min(number) from ledger.journal where entity_id = :e")
                .param("e", books.entity()).query(String.class).single()).isEqualTo("EG01-2026-000001");
        assertThat(books.ledgerInvariants()).allSatisfy((check, violations) ->
                assertThat(violations).as(check).isIn(0L, null));
    }

    @Test
    void aBadEventFailsAloneOnTheSlowPathAndARetryIsANoOp() {
        UUID good = submit("OrderDelivered", Ids.newId(), p.orderDelivered(Ids.newId(), "SWFH1", 1));
        // an unknown provider party: the posting statement fails on the party foreign key
        UUID bad = submit("OrderDelivered", Ids.newId(),
                new EgEventPayloads(Ids.newId()).orderDelivered(Ids.newId(), "SWFH2", 1));
        UUID after = submit("CashCollected", Ids.newId(), p.cashCollected(Ids.newId(), "SWFH3"));
        runWorker();
        assertThat(event(good)).containsEntry("status", "POSTED");
        assertThat(event(after)).containsEntry("status", "POSTED");
        Map<String, Object> failed = event(bad);
        assertThat(failed).containsEntry("status", "FAILED").containsEntry("journals", 0L).containsEntry("attempts", 1);
        assertThat((String) failed.get("last_error")).startsWith("reference_missing:").doesNotContain("insert");
        assertThat(owner().sql("""
                        select count(*) from audit_event where tenant_id = :t and action = 'ledger.business_event_failed'
                        """).param("t", books.tenant()).query(Long.class).single()).isEqualTo(1L);
        runWorker();
        assertThat(event(bad)).containsEntry("attempts", 1);
    }

    @Test
    void ruleAndChartFailuresFailTheEventWithTheirCode() {
        submit("OrderDelivered", Ids.newId(), p.orderDelivered(Ids.newId(), "SWFN1", 1));
        // fix M2: writing off more than the parcel still owes closes its item and sends the excess to SUSPENSE (the
        // write-off rule has an overflow), so a courier remitting in between can no longer FAIL the event
        UUID crossing = submit("WriteOffApproved", Ids.newId(), p.writeOffCod("SWFN1", 200_000));
        UUID reverseMissing = submit("BankMatchReversed", Ids.newId(), p.bankMatchReversed(Ids.newId()));
        runWorker();
        assertThat(event(crossing)).containsEntry("status", "POSTED").containsEntry("journals", 1L);
        assertThat(books.item("SHIPMENT:SWFN1")).isZero();
        assertThat((String) event(reverseMissing).get("last_error")).startsWith("reversal_target_missing:");
        assertThat(books.ledgerInvariants()).allSatisfy((check, violations) ->
                assertThat(violations).as(check).isIn(0L, null));
    }

    @Test
    void lateAndFutureDatesAreRouted() {
        // a pre-cut-over delivery: never the OPENING period, the first REGULAR month, late
        UUID early = submit("CashCollected", "CashCollected:" + Ids.newId(), LocalDate.of(2026, 10, 20), "test",
                Ids.newId(), p.cashCollected(Ids.newId(), "SWFL1"));
        UUID future = submit("CashCollected", "CashCollected:" + Ids.newId(), LocalDate.of(2027, 2, 3), "test",
                Ids.newId(), p.cashCollected(Ids.newId(), "SWFL2"));
        runWorker();
        Map<String, Object> e = owner().sql("""
                        select fp.code, j.late, op.code as original
                        from ledger.journal j join ledger.fiscal_period fp on fp.id = j.period_id
                        left join ledger.fiscal_period op on op.id = j.original_period_id
                        where j.business_event_id = :id
                        """).param("id", early).query().singleRow();
        assertThat(e).containsEntry("code", "2026-11").containsEntry("late", true)
                .containsEntry("original", "OPENING");
        assertThat(owner().sql("""
                        select fp.code from ledger.journal j join ledger.fiscal_period fp on fp.id = j.period_id
                        where j.business_event_id = :id
                        """).param("id", future).query(String.class).single()).isEqualTo("2027-02");
        assertThat(owner().sql("select count(*) from ledger.fiscal_period where entity_id = :e and code = '2027-01'")
                .param("e", books.entity()).query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void fourHundredFiftyEventsPostInThreeBatches() {
        for (int i = 0; i < 450; i++) {
            submit("CashCollected", Ids.newId(), p.cashCollected(Ids.newId(), "SWFM" + i));
        }
        int runs = 0;
        while (TestJobRunners.runDue(context, worker) > 0) {
            runs++;
        }
        assertThat(runs).isEqualTo(3);
        assertThat(owner().sql("""
                        select count(*) from ledger.business_event where entity_id = :e and status = 'POSTED'
                        """).param("e", books.entity()).query(Long.class).single()).isEqualTo(450L);
        TestJobRunners.runDue(context, numbering);
        assertThat(owner().sql("select max(number_seq) - count(*) from ledger.journal where entity_id = :e")
                .param("e", books.entity()).query(Long.class).single()).isZero();
    }
}
