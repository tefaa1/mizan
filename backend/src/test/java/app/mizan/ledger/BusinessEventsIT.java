package app.mizan.ledger;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.inScope;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.PrincipalKind;
import app.mizan.platform.web.DomainException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link BusinessEvents#submit} (SPEC 4.3, docs/spec/ledger.md 8.1): stores the event once per tenant and key, wakes the
 * posting worker with one {@code ledger.post-events} job, joins the caller's transaction and refuses entities outside
 * the scope.
 */
@PlatformDataTest
class BusinessEventsIT {

    @Autowired
    BusinessEvents businessEvents;

    @Autowired
    PlatformTransactionManager transactionManager;

    TransactionTemplate transactions;
    UUID tenant;
    UUID eg01;
    UUID eg02;

    @BeforeEach
    void setUp() {
        transactions = new TransactionTemplate(transactionManager);
        tenant = createTenant("REAL");
        eg01 = createEntity(tenant, "EG01");
        eg02 = createEntity(tenant, "EG02");
    }

    @Test
    void submitStoresAPendingEventAndWakesThePostingWorker() {
        UUID shipment = Ids.newId();
        UUID id = asSystem(transactions, tenant, status -> businessEvents.submit(delivered(eg01, shipment, 125_050)));

        Map<String, Object> row = owner().sql("""
                        select tenant_id, entity_id, event_type, event_key, document_date, source_module, source_type,
                               source_id, status, attempts, last_error, posted_at, payload ->> 'awb' as awb,
                               (payload ->> 'codFinalMinor')::bigint as cod, created_at is not null as stamped
                        from ledger.business_event where id = :id
                        """).param("id", id).query().singleRow();
        assertThat(row).containsEntry("tenant_id", tenant)
                .containsEntry("entity_id", eg01)
                .containsEntry("event_type", "OrderDelivered")
                .containsEntry("event_key", "OrderDelivered:" + shipment)
                .containsEntry("source_module", "commerce")
                .containsEntry("source_type", "shipment")
                .containsEntry("source_id", shipment)
                .containsEntry("status", "PENDING")
                .containsEntry("attempts", 0)
                .containsEntry("awb", "AWB-1")
                .containsEntry("cod", 125_050L)
                .containsEntry("stamped", true);
        assertThat(row.get("last_error")).isNull();
        assertThat(row.get("posted_at")).isNull();
        assertThat(row.get("document_date").toString()).isEqualTo("2026-11-05");

        assertThat(postEventJobs()).containsExactly(tenant + "|" + tenant + " READY {}");
    }

    @Test
    void aRetryWithTheSameKeyReturnsTheStoredEventAndEnqueuesNoSecondJob() {
        UUID shipment = Ids.newId();
        UUID first = asSystem(transactions, tenant, status -> businessEvents.submit(delivered(eg01, shipment, 1000)));
        // a retry with another payload: the first submission wins
        UUID second = asSystem(transactions, tenant, status -> businessEvents.submit(delivered(eg01, shipment, 9999)));
        UUID other = asSystem(transactions, tenant, status -> businessEvents.submit(delivered(eg01, Ids.newId(), 5)));

        assertThat(second).isEqualTo(first);
        assertThat(other).isNotEqualTo(first);
        assertThat(owner().sql("select count(*) from ledger.business_event where tenant_id = :t")
                .param("t", tenant).query(Long.class).single()).isEqualTo(2);
        assertThat(owner().sql("select (payload ->> 'codFinalMinor')::bigint from ledger.business_event where id = :id")
                .param("id", first).query(Long.class).single()).isEqualTo(1000L);
        assertThat(postEventJobs()).hasSize(1);
    }

    @Test
    void theSameKeyInAnotherTenantIsAnotherEvent() {
        UUID otherTenant = createTenant("REAL");
        UUID otherEntity = createEntity(otherTenant, "EG01");
        UUID shipment = Ids.newId();
        UUID mine = asSystem(transactions, tenant, status -> businessEvents.submit(delivered(eg01, shipment, 10)));
        UUID theirs = asSystem(transactions, otherTenant,
                status -> businessEvents.submit(delivered(otherEntity, shipment, 10)));
        assertThat(theirs).isNotEqualTo(mine);
    }

    @Test
    void recordPayloadsAreStoredAsJsonObjects() {
        GoLiveApproved payload = new GoLiveApproved(eg01, LocalDate.of(2026, 11, 1), List.of(
                new GoLiveApproved.Line("1200", OpenItemKeys.shipment("SWF100"), null, 25_000, "SWF100",
                        LocalDate.of(2026, 10, 8)),
                new GoLiveApproved.Line("3900", null, null, -25_000, "offset", null)));
        UUID id = asSystem(transactions, tenant, status -> businessEvents.submit(new BusinessEventDraft(eg01,
                BusinessEventTypes.GO_LIVE_APPROVED, BusinessEventTypes.key(BusinessEventTypes.GO_LIVE_APPROVED, eg01),
                LocalDate.of(2026, 10, 31), "ledger", "legal_entity", eg01, payload)));

        Map<String, Object> row = owner().sql("""
                        select payload ->> 'entityId' as entity, payload ->> 'cutOverDate' as cut_over,
                               jsonb_array_length(payload -> 'lines') as lines,
                               payload -> 'lines' -> 0 ->> 'openItemKey' as item_key,
                               (payload -> 'lines' -> 1 ->> 'amountMinor')::bigint as offset_minor,
                               payload -> 'lines' -> 0 ->> 'openedOn' as opened_on
                        from ledger.business_event where id = :id
                        """).param("id", id).query().singleRow();
        assertThat(row).containsEntry("entity", eg01.toString())
                .containsEntry("cut_over", "2026-11-01")
                .containsEntry("lines", 2)
                .containsEntry("item_key", "SHIPMENT:SWF100")
                .containsEntry("offset_minor", -25_000L)
                .containsEntry("opened_on", "2026-10-08");
    }

    @Test
    void anEntityOutsideTheScopeIsRefused() {
        assertThatThrownBy(() -> inScope(transactions, tenant, PrincipalKind.STAFF, List.of(eg01),
                status -> businessEvents.submit(delivered(eg02, Ids.newId(), 10))))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("entity_out_of_scope");
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                });
        assertThat(eventCount()).isZero();
        assertThat(postEventJobs()).isEmpty();
    }

    @Test
    void aKeyTakenByAnotherTypeOrAnInvisibleEntityIsAConflict() {
        UUID shipment = Ids.newId();
        asSystem(transactions, tenant, status -> businessEvents.submit(delivered(eg02, shipment, 10)));

        // same key, other event type
        assertThatThrownBy(() -> asSystem(transactions, tenant, status -> businessEvents.submit(
                new BusinessEventDraft(eg02, BusinessEventTypes.CASH_COLLECTED, "OrderDelivered:" + shipment,
                        LocalDate.of(2026, 11, 5), "commerce", "shipment", shipment, Map.of()))))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("business_event_key_conflict");
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                });
        // same key, submitted for an entity whose scope cannot see the stored event
        assertThatThrownBy(() -> inScope(transactions, tenant, PrincipalKind.STAFF, List.of(eg01),
                status -> businessEvents.submit(delivered(eg01, shipment, 10))))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo("business_event_key_conflict"));
        assertThat(eventCount()).isOne();
    }

    @Test
    void theEventAndItsWakeUpRollBackWithTheCallersTransaction() {
        assertThatThrownBy(() -> asSystem(transactions, tenant, status -> {
            businessEvents.submit(delivered(eg01, Ids.newId(), 10));
            throw new IllegalStateException("the producer's business change failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(eventCount()).isZero();
        assertThat(postEventJobs()).isEmpty();
    }

    @Test
    void aPayloadThatIsNotAJsonObjectIsRefused() {
        assertThatThrownBy(() -> asSystem(transactions, tenant, status -> businessEvents.submit(
                new BusinessEventDraft(eg01, BusinessEventTypes.CASH_COLLECTED, "CashCollected:" + Ids.newId(),
                        LocalDate.of(2026, 11, 5), "commerce", "shipment", Ids.newId(), List.of(1, 2)))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(eventCount()).isZero();
    }

    /**
     * The wake-up is race-free: while a producer's transaction is open, the posting drain cannot take the tenant's
     * post-events lock (it would otherwise read before the event commits and finish DONE, suppressing nothing but
     * missing the event).
     */
    @Test
    void anOpenSubmissionHoldsThePostEventsLockAgainstTheDrain() throws Exception {
        CountDownLatch submitted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<UUID> producer = CompletableFuture.supplyAsync(() -> asSystem(transactions, tenant, status -> {
            UUID id = businessEvents.submit(delivered(eg01, Ids.newId(), 10));
            submitted.countDown();
            await(release);
            return id;
        }));
        assertThat(submitted.await(30, TimeUnit.SECONDS)).isTrue();
        try {
            assertThat(tryDrainLock()).as("drain lock while the producer is open").isFalse();
        } finally {
            release.countDown();
        }
        producer.get(30, TimeUnit.SECONDS);
        assertThat(tryDrainLock()).as("drain lock after the producer committed").isTrue();
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    private static BusinessEventDraft delivered(UUID entity, UUID shipment, long codMinor) {
        return BusinessEventDraft.of(entity, BusinessEventTypes.ORDER_DELIVERED, LocalDate.of(2026, 11, 5), "commerce",
                "shipment", shipment, Map.of("shipmentId", shipment, "awb", "AWB-1", "codFinalMinor", codMinor));
    }

    private long eventCount() {
        return owner().sql("select count(*) from ledger.business_event where tenant_id = :t")
                .param("t", tenant).query(Long.class).single();
    }

    /** The tenant's ledger.post-events jobs as "dedupe_key status payload". */
    private List<String> postEventJobs() {
        return owner().sql("""
                        select dedupe_key || ' ' || status || ' ' || payload::text
                        from work_item where tenant_id = :t and type = 'ledger.post-events' order by created_at
                        """).param("t", tenant).query(String.class).list();
    }

    /**
     * Tries the drain's exclusive lock from another session, as the drain does (transaction-scoped; the autocommit
     * statement releases it at once).
     */
    private boolean tryDrainLock() {
        return owner().sql("select pg_try_advisory_xact_lock(hashtextextended(:name, 0))")
                .param("name", LedgerJobs.postEventsLockName(tenant))
                .query(Boolean.class).single();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
