package app.mizan.banking.internal;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.banking.MoneyAccountDetails;
import app.mizan.banking.MoneyAccountKind;
import app.mizan.banking.MoneyAccountSetup;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.web.DomainException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * R2a cash box (r2a 2.7, 6.6): the money account upsert keeps the cash balance, a withdrawal beyond it is refused
 * ({@code insufficient_cash}), and a cash count with a variance opens one CASH_VARIANCE approval, idempotently.
 */
@PlatformDataTest
class CashBoxIT {

    static final Instant AT = Instant.parse("2026-12-01T08:00:00Z");

    @Autowired
    MockMvc mvc;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    MoneyAccountService accounts;
    @Autowired
    CashBoxBalances balances;
    @Autowired
    CashCounts counts;

    TransactionTemplate transactions;
    TestSandbox sandbox;

    @BeforeEach
    void sandbox() {
        transactions = new TransactionTemplate(transactionManager);
        sandbox = TestSandbox.create(mvc);
    }

    @Test
    void theCashBoxKeepsItsBalanceRefusesOverdrawingAndACountOpensOneVarianceApproval() throws Exception {
        UUID tenant = sandbox.tenantId();
        UUID entity = sandbox.entityId();
        UUID custodian = sandbox.user(TestSandbox.TREASURER);
        UUID ledger = Ids.newId();
        owner().sql("""
                        insert into ledger.account (id, tenant_id, entity_id, code, system_key, name_en, name_ar, type,
                            normal_side, is_control, created_at)
                        values (:id, :t, :e, '1159', null, 'Petty cash', 'Petty cash', 'ASSET', 'DEBIT', false, :at)
                        """)
                .param("id", ledger).param("t", tenant).param("e", entity).param("at", Timestamp.from(AT)).update();

        MoneyAccountDetails box = asSystem(transactions, tenant, s -> accounts.upsert(Ids.newId(),
                new MoneyAccountSetup(entity, "CASH-TEST", MoneyAccountKind.CASH_BOX, "Test cash box", null, null,
                        "EGP", null, ledger, 50_000L, LocalDate.of(2026, 11, 1), null, null, null, null, null,
                        custodian, null, null), null, null));
        assertThat(box.cashBalanceMinor()).isEqualTo(50_000L);
        assertThat(box.custodianUserId()).isEqualTo(custodian);

        assertThatThrownBy(() -> asSystem(transactions, tenant, s -> balances.move(entity,
                CashBoxBalances.key("CASH-TEST"), -60_000, "EGP", "test")))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo("insufficient_cash"));
        Long after = asSystem(transactions, tenant, s -> balances.move(entity, CashBoxBalances.key("CASH-TEST"),
                -1_000, "EGP", "test"));
        assertThat(after).isEqualTo(49_000L);

        owner().sql("""
                        insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from,
                                                     state, rules)
                        values (:id, :t, :e, 'CASH_VARIANCE', 99, date '2016-01-01', 'ACTIVE',
                                cast('{"levels": [{"level": 1, "permission": "cashvariance:approve"}]}' as jsonb))
                        on conflict do nothing
                        """).param("id", Ids.newId()).param("t", tenant).param("e", entity).update();
        UUID count = cashCount(tenant, entity, sandbox.user(TestSandbox.ANALYST), "CASH-TEST", 48_500);
        Long first = asSystem(transactions, tenant, s -> counts.process(count));
        Long again = asSystem(transactions, tenant, s -> counts.process(count));
        assertThat(first).isEqualTo(-500L);
        assertThat(again).isZero();
        assertThat(owner().sql("""
                        select count(*) from approval_request
                        where tenant_id = :t and subject_type = 'CASH_VARIANCE' and subject_id = :s
                        """).param("t", tenant).param("s", count).query(Long.class).single()).isEqualTo(1);
    }

    static UUID cashCount(UUID tenant, UUID entity, UUID uploader, String code, long counted) throws Exception {
        byte[] content = ("count#" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        byte[] sha = MessageDigest.getInstance("SHA-256").digest(content);
        owner().sql("insert into document_blob (sha256, bytes, size_bytes) values (:sha, :bytes, :size) "
                        + "on conflict do nothing")
                .param("sha", sha).param("bytes", content).param("size", content.length).update();
        UUID document = Ids.newId();
        owner().sql("""
                        insert into document (id, tenant_id, entity_id, kind, subject_type, file_name, content_type,
                                              size_bytes, sha256, created_by)
                        values (:id, :t, :e, 'UPLOAD', 'intake.import_file', 'count.csv', 'text/csv', :size, :sha,
                                :user)
                        """)
                .param("id", document).param("t", tenant).param("e", entity).param("size", content.length)
                .param("sha", sha).param("user", uploader).update();
        UUID file = Ids.newId();
        owner().sql("""
                        insert into intake.import_file (id, tenant_id, entity_id, file_name, content_type, size_bytes,
                            sha256, document_id, kind, state, uploaded_by, uploaded_at, state_changed_at)
                        values (:id, :t, :e, 'count.csv', 'text/csv', :size, :sha, :document, 'CASH_COUNT',
                                'UPLOADED', :user, :at, :at)
                        """)
                .param("id", file).param("t", tenant).param("e", entity).param("size", content.length)
                .param("sha", sha).param("document", document).param("user", uploader)
                .param("at", Timestamp.from(AT)).update();
        UUID id = Ids.newId();
        LocalDate day = LocalDate.of(2026, 11, 30);
        owner().sql("""
                        insert into intake.statement (id, tenant_id, entity_id, import_file_id, kind, statement_ref,
                            statement_key, period_start, period_end, statement_date, account_ref, revision, state,
                            oracle_method, currency, computed_net_minor, computed_totals, line_count, lines_hash,
                            published_at, state_changed_at, created_at)
                        values (:id, :t, :e, :file, 'CASH_COUNT', 'CC-1', :key, :d, :d, :d, :code, 1, 'PUBLISHED',
                                'ROW_IDENTITY', 'EGP', :counted, cast(:totals as jsonb), 0, :hash, :at, :at, :at)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("file", file)
                .param("key", code + ":CC-1").param("d", day).param("code", code).param("counted", counted)
                .param("totals", "{\"countedMinor\": " + counted + "}")
                .param("hash", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(id.toString().getBytes(StandardCharsets.UTF_8))))
                .param("at", Timestamp.from(AT)).update();
        return id;
    }
}
