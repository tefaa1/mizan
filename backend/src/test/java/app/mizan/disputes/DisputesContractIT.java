package app.mizan.disputes;

import static app.mizan.platform.tenancy.TestTenants.SEED_TENANT;
import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.web.SqlStateProblems;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The disputes contract (SPEC 4.4, 5.7; docs/spec/disputes.md): the migrations V70-V72, the SQL views and their SPEC
 * columns, row level security of every table, the app role's privileges, the MZ007/MZ009 guards of the allocation
 * running totals, the sandbox clone steps, and the guarded endpoints (implemented in the build phase).
 */
@PlatformDataTest
class DisputesContractIT {

    static final List<String> TABLES = List.of("claim", "claim_line", "exception_item", "recovery",
            "recovery_allocation");

    /** SPEC 4.4: the columns beyond tenant_id and entity_id, in SPEC order. */
    static final Map<String, List<String>> SPEC_VIEW_COLUMNS = Map.of(
            "v_exception", List.of("id", "type", "state", "provider_party_id", "shipment_id", "awb", "statement_id",
                    "evidence_key", "exposure_minor", "claimable_minor", "recovered_minor", "written_off_minor",
                    "currency", "trigger_date", "deadline_date", "claim_id"),
            "v_claim", List.of("id", "number", "provider_party_id", "state", "period_start", "period_end",
                    "submitted_on", "acknowledged_on", "claimable_minor", "accepted_minor", "recovered_minor",
                    "currency"),
            "v_recovery", List.of("id", "claim_id", "kind", "document_number", "document_date", "amount_minor",
                    "allocated_minor", "recorded_on"));

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    MockMvc mvc;

    TransactionTemplate transactions;

    @BeforeEach
    void setUp() {
        transactions = new TransactionTemplate(transactionManager);
    }

    // --- schema ---------------------------------------------------------------------------------------------------------

    @Test
    void flywayAppliedTheDisputesMigrations() {
        List<String> applied = owner().sql("""
                        select version from flyway_schema_history
                        where success and version in ('70', '71', '72', '73', '74', '75', '76', '77', '78', '79')
                        order by installed_rank
                        """)
                .query(String.class).list();

        assertThat(applied).containsExactly("70", "71", "72", "73");
        assertThat(relations("r")).containsExactlyInAnyOrderElementsOf(TABLES);
    }

    @Test
    void theViewsExposeTheSpecColumnsInSpecOrder() {
        SPEC_VIEW_COLUMNS.forEach((view, specColumns) -> {
            List<String> columns = columns(view);
            List<String> expectedPrefix = new ArrayList<>(List.of("tenant_id", "entity_id"));
            expectedPrefix.addAll(specColumns);

            assertThat(columns.subList(0, expectedPrefix.size())).as(view).containsExactlyElementsOf(expectedPrefix);
        });
        assertThat(relations("v")).containsExactlyInAnyOrder("v_exception", "v_claim", "v_recovery", "v_claim_line",
                "v_recovery_allocation");
    }

    @Test
    void amountsAreBigintMinorUnitsAndBusinessDatesAreDates() {
        List<Map<String, Object>> wrong = owner().sql("""
                        select table_name, column_name, data_type
                        from information_schema.columns
                        where table_schema = 'disputes'
                          and ((column_name like '%\\_minor' and data_type <> 'bigint')
                            or ((column_name like '%\\_on' or column_name like '%\\_date') and data_type <> 'date'))
                        """)
                .query().listOfRows();

        assertThat(wrong).isEmpty();
    }

    @Test
    void everyViewIsSecurityInvoker() {
        List<String> notInvoker = owner().sql("""
                        select c.relname
                        from pg_class c
                        join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname = 'disputes' and c.relkind = 'v'
                          and not exists (select 1 from unnest(c.reloptions) o where lower(o) = 'security_invoker=true')
                        """)
                .query(String.class).list();

        assertThat(notInvoker).isEmpty();
    }

    @Test
    void everyTableForcesRowLevelSecurityWithTheTenantAndEntityPolicies() {
        for (String table : TABLES) {
            Map<String, Object> rls = owner().sql("""
                            select c.relrowsecurity as enabled, c.relforcerowsecurity as forced,
                                   exists (select 1 from pg_policy p where p.polrelid = c.oid
                                             and p.polname = 'tenant_isolation' and p.polpermissive) as tenant_policy,
                                   exists (select 1 from pg_policy p where p.polrelid = c.oid
                                             and p.polname = 'entity_scope' and not p.polpermissive
                                             and pg_get_expr(p.polqual, p.polrelid) like '%platform_entity_scope()%'
                                             and pg_get_expr(p.polwithcheck, p.polrelid)
                                                 like '%platform_entity_scope()%') as entity_policy,
                                   (select count(*) from pg_policy p where p.polrelid = c.oid
                                      and p.polpermissive and p.polname <> 'tenant_isolation') as other_permissive,
                                   (select a.attnotnull from pg_attribute a where a.attrelid = c.oid
                                      and a.attname = 'entity_id') as entity_not_null
                            from pg_class c
                            join pg_namespace n on n.oid = c.relnamespace
                            where n.nspname = 'disputes' and c.relname = :table
                            """)
                    .param("table", table)
                    .query().singleRow();

            assertThat(rls).as(table).containsEntry("enabled", true).containsEntry("forced", true)
                    .containsEntry("tenant_policy", true).containsEntry("entity_policy", true)
                    .containsEntry("other_permissive", 0L).containsEntry("entity_not_null", true);
        }
    }

    @Test
    void theAppRoleNeverDeletesAndUpdatesOnlyWorkflowColumns() {
        for (String table : TABLES) {
            assertThat(tablePrivilege(table, "SELECT")).as(table).isTrue();
            assertThat(tablePrivilege(table, "INSERT")).as(table).isTrue();
            assertThat(tablePrivilege(table, "DELETE")).as(table + " delete").isFalse();
            assertThat(tablePrivilege(table, "TRUNCATE")).as(table + " truncate").isFalse();
            assertThat(tablePrivilege(table, "UPDATE")).as(table + " table-wide update").isFalse();
        }
        assertThat(updatableColumns("recovery_allocation")).isEmpty();
        assertThat(updatableColumns("exception_item")).contains("state", "version", "written_off_minor")
                .doesNotContain("id", "tenant_id", "entity_id", "type", "evidence_key", "provider_party_id",
                        "exposure_minor", "claimable_minor", "recovered_minor", "evidence", "deadline_date");
        assertThat(updatableColumns("recovery")).containsExactlyInAnyOrder("state", "approval_request_id", "version",
                "updated_at");
        assertThat(updatableColumns("claim_line")).contains("decision", "accepted_minor", "released")
                .doesNotContain("claim_id", "exception_id", "claimed_minor");
        assertThat(updatableColumns("claim")).contains("state", "version")
                .doesNotContain("id", "entity_id", "number", "provider_party_id", "currency");
        for (String view : SPEC_VIEW_COLUMNS.keySet()) {
            assertThat(tablePrivilege(view, "SELECT")).as(view).isTrue();
            assertThat(tablePrivilege(view, "INSERT")).as(view).isFalse();
            assertThat(tablePrivilege(view, "UPDATE")).as(view).isFalse();
        }
    }

    @Test
    void theCloneStepsAreRegisteredInForeignKeyOrder() {
        List<String> steps = owner().sql("""
                        select ordinal || ':' || clone_fn from tenant_clone_step where module = 'disputes' order by ordinal
                        """)
                .query(String.class).list();

        assertThat(steps).containsExactly("7000:clone_disputes_exception_item", "7100:clone_disputes_claim",
                "7200:clone_disputes_claim_line", "7300:clone_disputes_recovery",
                "7400:clone_disputes_recovery_allocation");
    }

    // --- the running totals ------------------------------------------------------------------------------------------

    @Nested
    class RunningTotals {

        UUID tenant;
        UUID entity;
        UUID user;
        UUID provider;
        UUID exception;
        UUID claim;

        @BeforeEach
        void setUp() {
            tenant = createTenant("REAL");
            entity = createEntity(tenant, "EG01");
            user = createUser(tenant, "analyst", "Ali Analyst");
            provider = insertProvider(tenant, "SWIFT");
            // exposure 2,632.00 capped at 2,000.00 (the R1 tour's SW40320058)
            exception = asSystem(transactions, tenant, status -> insertException(jdbc, tenant, entity, provider,
                    "DELIVERED_NOT_REMITTED:SWIFT:SW40320058", "IN_CLAIM", 263200, 200000));
            claim = asSystem(transactions, tenant, status -> insertClaim(jdbc, tenant, entity, provider, 1, "DRAFT",
                    null));
            asSystem(transactions, tenant, status -> insertLine(jdbc, tenant, entity, claim, exception, 1, 200000,
                    null, 0));
        }

        @Test
        void allocationsMoveTheRunningTotalsUpToTheClaimableAmount() {
            UUID creditNote = asSystem(transactions, tenant, status -> insertRecovery(jdbc, tenant, entity, claim,
                    provider, "CREDIT_NOTE", "CN-1", 150000));
            asSystem(transactions, tenant, status -> allocate(jdbc, tenant, entity, creditNote, claim, exception,
                    120000));
            UUID transfer = asSystem(transactions, tenant, status -> insertRecovery(jdbc, tenant, entity, claim,
                    provider, "BANK_TRANSFER", "TRF-1", 80000));
            asSystem(transactions, tenant, status -> allocate(jdbc, tenant, entity, transfer, claim, exception,
                    80000));

            assertThat(recovered(exception)).isEqualTo(200000);
            assertThat(allocated(creditNote)).isEqualTo(120000);
            assertThat(allocated(transfer)).isEqualTo(80000);
            List<Long> viewTotals = asSystem(transactions, tenant, status -> jdbc.sql("""
                            select (select recovered_minor from disputes.v_exception where id = :exception),
                                   (select recovered_minor from disputes.v_claim where id = :claim),
                                   (select claimable_minor from disputes.v_claim where id = :claim)
                            """)
                    .param("exception", exception).param("claim", claim)
                    .query((rs, n) -> List.of(rs.getLong(1), rs.getLong(2), rs.getLong(3))).single());
            assertThat(viewTotals).containsExactly(200000L, 200000L, 200000L);
        }

        @Test
        void anAllocationBeyondTheClaimableAmountRaisesMz007WithTheExceptionId() {
            UUID creditNote = asSystem(transactions, tenant, status -> insertRecovery(jdbc, tenant, entity, claim,
                    provider, "CREDIT_NOTE", "CN-2", 263200));
            asSystem(transactions, tenant, status -> allocate(jdbc, tenant, entity, creditNote, claim, exception,
                    150000));
            UUID second = asSystem(transactions, tenant, status -> insertRecovery(jdbc, tenant, entity, claim,
                    provider, "BANK_TRANSFER", "TRF-2", 60000));

            Throwable failure = catchThrowable(() -> asSystem(transactions, tenant, status -> allocate(jdbc, tenant,
                    entity, second, claim, exception, 50001)));

            assertThat(sqlState(failure)).isEqualTo("MZ007");
            ProblemDetail problem = SqlStateProblems.problemFor(failure).orElseThrow();
            assertThat(problem.getStatus()).isEqualTo(409);
            assertThat(problem.getProperties()).containsEntry("code", "over_recovery")
                    .containsEntry("exceptionId", exception.toString());
            assertThat(recovered(exception)).isEqualTo(150000);
            assertThat(allocated(second)).isZero();
        }

        @Test
        void anAllocationBeyondTheRecoveryAmountRaisesMz009() {
            UUID small = asSystem(transactions, tenant, status -> insertRecovery(jdbc, tenant, entity, claim,
                    provider, "CREDIT_NOTE", "CN-3", 5000));

            Throwable failure = catchThrowable(() -> asSystem(transactions, tenant, status -> allocate(jdbc, tenant,
                    entity, small, claim, exception, 6000)));

            assertThat(sqlState(failure)).isEqualTo("MZ009");
            assertThat(SqlStateProblems.problemFor(failure).orElseThrow().getProperties())
                    .containsEntry("code", "allocation_exceeds_open_amount");
            assertThat(recovered(exception)).isZero();
        }

        @Test
        void theAppRoleCannotMoveTheTotalsOrRemoveAllocations() {
            UUID creditNote = asSystem(transactions, tenant, status -> insertRecovery(jdbc, tenant, entity, claim,
                    provider, "CREDIT_NOTE", "CN-4", 10000));
            UUID allocation = asSystem(transactions, tenant, status -> allocate(jdbc, tenant, entity, creditNote,
                    claim, exception, 10000));

            assertThat(sqlState(catchThrowable(() -> asSystem(transactions, tenant, status -> jdbc.sql(
                    "update disputes.exception_item set recovered_minor = 0 where id = :id").param("id", exception)
                    .update())))).isEqualTo("42501");
            assertThat(sqlState(catchThrowable(() -> asSystem(transactions, tenant, status -> jdbc.sql(
                    "update disputes.recovery_allocation set amount_minor = 1 where id = :id").param("id", allocation)
                    .update())))).isEqualTo("42501");
            assertThat(sqlState(catchThrowable(() -> asSystem(transactions, tenant, status -> jdbc.sql(
                    "delete from disputes.recovery_allocation where id = :id").param("id", allocation)
                    .update())))).isEqualTo("42501");
            assertThat(recovered(exception)).isEqualTo(10000);
        }

        @Test
        void theOverRecoveryConstraintBacksTheTrigger() {
            assertThatThrownBy(() -> owner().sql("""
                            update disputes.exception_item set recovered_minor = claimable_minor + 1 where id = :id
                            """)
                    .param("id", exception).update())
                    .satisfies(failure -> assertThat(SqlStateProblems.problemFor(failure).orElseThrow()
                            .getProperties()).containsEntry("code", "over_recovery")
                            .containsEntry("constraint", "exception_item_recovered_check"));
        }

        @Test
        void anExceptionIsHeldByOneClaimAtATime() {
            UUID other = asSystem(transactions, tenant, status -> insertClaim(jdbc, tenant, entity, provider, 2,
                    "DRAFT", null));

            Throwable failure = catchThrowable(() -> asSystem(transactions, tenant, status -> insertLine(jdbc,
                    tenant, entity, other, exception, 1, 200000, null, 0)));

            assertThat(sqlState(failure)).isEqualTo("23505");
            asSystem(transactions, tenant, status -> jdbc.sql("""
                            update disputes.claim_line set released = 'WITHDRAWN', released_on = date '2026-12-02'
                            where claim_id = :claim
                            """)
                    .param("claim", claim).update());
            asSystem(transactions, tenant, status -> insertLine(jdbc, tenant, entity, other, exception, 1, 200000,
                    null, 0));
        }

        @Test
        void anotherTenantSeesNoneOfIt() {
            UUID stranger = createTenant("REAL");
            createEntity(stranger, "EG01");

            List<Long> counts = asSystem(transactions, stranger, status -> Stream.concat(
                            TABLES.stream().map(table -> "disputes." + table),
                            Stream.of("disputes.v_exception", "disputes.v_claim", "disputes.v_recovery",
                                    "disputes.v_claim_line", "disputes.v_recovery_allocation"))
                    .map(relation -> jdbc.sql("select count(*) from " + relation).query(Long.class).single())
                    .toList());

            assertThat(counts).containsOnly(0L);
        }

        private long recovered(UUID exceptionId) {
            return owner().sql("select recovered_minor from disputes.exception_item where id = :id")
                    .param("id", exceptionId).query(Long.class).single();
        }

        private long allocated(UUID recoveryId) {
            return owner().sql("select allocated_minor from disputes.recovery where id = :id")
                    .param("id", recoveryId).query(Long.class).single();
        }
    }

    // --- sandbox cloning ---------------------------------------------------------------------------------------------

    @Test
    void cloningTheSeedTenantCopiesEveryDisputesTable() {
        UUID sandbox = Ids.newId();
        TestcontainersConfiguration.clonerJdbc().sql("select platform_clone_tenant(:seed, :target, 'Disputes clone check')")
                .param("seed", SEED_TENANT).param("target", sandbox).query().singleValue();
        try {
            for (String table : TABLES) {
                assertThat(count(table, sandbox)).as(table).isEqualTo(count(table, SEED_TENANT));
            }
        } finally {
            TestcontainersConfiguration.clonerJdbc().sql("select platform_delete_tenant(:t)")
                    .param("t", sandbox).query().singleValue();
        }
    }

    @Test
    void cloningASeedWithDisputesRemapsEveryIdAndRebuildsTheRunningTotals() throws Exception {
        UUID seed = createTenant("Disputes clone fixture", "SEED", "{}");
        UUID entity = createEntity(seed, "EG01");
        UUID analyst = createUser(seed, "analyst", "Ali Analyst");
        UUID manager = createUser(seed, "finance_manager", "Fatma Manager");
        UUID swift = insertProvider(seed, "SWIFT");
        UUID nile = insertProvider(seed, "NILE");
        UUID pack = insertDocument(seed, entity, "EVIDENCE_PACK", "pack.html", "text/html");
        UUID csv = insertDocument(seed, entity, "EVIDENCE_CSV", "evidence.csv", "text/csv");
        UUID email = insertDocument(seed, entity, "EMAIL", "claim.eml", "message/rfc822");
        UUID lineA = Ids.newId();
        UUID lineB = Ids.newId();
        JdbcClient o = owner();

        // the R1 tour's claim after step 11, before the rejection is accepted
        UUID recovered = insertException(o, seed, entity, swift, "DELIVERED_NOT_REMITTED:SWIFT:SW40319948",
                "RECOVERED", 90600, 90600);
        UUID rejected = insertException(o, seed, entity, swift, "DELIVERED_NOT_REMITTED:SWIFT:SW40320058",
                "REJECTED", 263200, 200000);
        UUID writtenOff = insertException(o, seed, entity, nile, "FEE_OVERCHARGE:NILE:NE7204107783:DELIVERY",
                "EXPIRED", 1710, 1710);
        o.sql("""
                        update disputes.exception_item
                        set statement_line_ids = array[cast(:a as uuid), cast(:b as uuid)], component = 'FEE',
                            fee_type = 'DELIVERY', exposure_vat_minor = 210, state = 'WRITTEN_OFF',
                            written_off_minor = 1710,
                            written_off_on = date '2026-12-16', write_off_prior_state = 'EXPIRED',
                            write_off_requested_minor = 1710, write_off_reason = 'Claim window passed',
                            write_off_requested_by = :analyst, expired_on = date '2026-12-07'
                        where id = :id
                        """)
                .param("a", lineA).param("b", lineB).param("analyst", analyst).param("id", writtenOff).update();
        UUID reopened = insertException(o, seed, entity, swift, "DELIVERED_NOT_REMITTED:SWIFT:SW40320533", "OPEN",
                72800, 72800);
        UUID settled = insertClaim(o, seed, entity, swift, 1, "SETTLED", new UUID[] {pack, csv, email});
        UUID withdrawn = insertClaim(o, seed, entity, swift, 2, "WITHDRAWN", null);
        insertLine(o, seed, entity, settled, recovered, 1, 90600, "ACCEPTED", 90600);
        insertLine(o, seed, entity, settled, rejected, 2, 200000, "REJECTED", 0);
        insertLine(o, seed, entity, withdrawn, reopened, 1, 72800, null, 0);
        o.sql("""
                        update disputes.claim_line set released = 'WITHDRAWN', released_on = date '2026-12-01'
                        where claim_id = :claim
                        """)
                .param("claim", withdrawn).update();
        UUID creditNote = insertRecovery(o, seed, entity, settled, swift, "CREDIT_NOTE", "SWC-2026-1187", 90600);
        allocate(o, seed, entity, creditNote, settled, recovered, 90600);
        UUID lumpSum = Ids.newId();
        o.sql("""
                        insert into disputes.recovery (id, tenant_id, entity_id, claim_id, provider_party_id, kind, state,
                                                       document_number, document_date, currency, net_minor,
                                                       amount_minor, receivable_key, proposed_allocations,
                                                       recorded_on, recorded_by)
                        values (:id, :t, :e, :claim, :provider, 'LUMP_SUM', 'PENDING_APPROVAL', 'LS-1',
                                date '2026-12-02', 'EGP', 50000, 50000, 'REMIT:SWIFT:CLM-CLM-2026-0001',
                                jsonb_build_array(jsonb_build_object('exceptionId', cast(:rejected as text),
                                                                     'amountMinor', 50000, 'vatMinor', 0)),
                                date '2026-12-02', :manager)
                        """)
                .param("id", lumpSum).param("t", seed).param("e", entity).param("claim", settled)
                .param("provider", swift).param("rejected", rejected).param("manager", manager).update();

        UUID sandbox = Ids.newId();
        TestcontainersConfiguration.clonerJdbc().sql("select platform_clone_tenant(:seed, :target, 'Disputes sandbox')")
                .param("seed", seed).param("target", sandbox).query().singleValue();
        try {
            Map<String, Long> seedCounts = new LinkedHashMap<>();
            Map<String, Long> sandboxCounts = new LinkedHashMap<>();
            for (String table : TABLES) {
                seedCounts.put(table, count(table, seed));
                sandboxCounts.put(table, count(table, sandbox));
            }
            assertThat(seedCounts).containsEntry("exception_item", 4L).containsEntry("claim", 2L)
                    .containsEntry("claim_line", 3L).containsEntry("recovery", 2L)
                    .containsEntry("recovery_allocation", 1L);
            assertThat(sandboxCounts).isEqualTo(seedCounts);

            assertThat(o.sql("""
                            select recovered_minor from disputes.exception_item where id = remap_id(:id, :t)
                            """)
                    .param("id", recovered).param("t", sandbox).query(Long.class).single())
                    .as("the running total rebuilt by the allocation trigger").isEqualTo(90600);
            assertThat(o.sql("select allocated_minor from disputes.recovery where id = remap_id(:id, :t)")
                    .param("id", creditNote).param("t", sandbox).query(Long.class).single()).isEqualTo(90600);
            assertThat(o.sql("""
                            select tenant_id = :t and entity_id = remap_id(:e, :t)
                                   and statement_line_ids = array[remap_id(:a, :t), remap_id(:b, :t)]
                                   and write_off_requested_by = remap_id(:analyst, :t)
                            from disputes.exception_item where id = remap_id(:id, :t)
                            """)
                    .param("t", sandbox).param("e", entity).param("a", lineA).param("b", lineB)
                    .param("analyst", analyst).param("id", writtenOff).query(Boolean.class).single()).isTrue();
            assertThat(o.sql("""
                            select evidence_pack_document_id = remap_id(:pack, :t)
                                   and exists (select 1 from document d where d.id = c.evidence_pack_document_id
                                                 and d.tenant_id = :t)
                            from disputes.claim c where c.id = remap_id(:id, :t)
                            """)
                    .param("pack", pack).param("t", sandbox).param("id", settled).query(Boolean.class).single())
                    .isTrue();
            assertThat(o.sql("""
                            select proposed_allocations -> 0 ->> 'exceptionId'
                            from disputes.recovery where id = remap_id(:id, :t)
                            """)
                    .param("id", lumpSum).param("t", sandbox).query(String.class).single())
                    .isEqualTo(o.sql("select remap_id(:id, :t)::text").param("id", rejected).param("t", sandbox)
                            .query(String.class).single());
            assertThat(o.sql("""
                            select count(*) from disputes.v_exception
                            where tenant_id = :t and claim_id is not null
                            """)
                    .param("t", sandbox).query(Long.class).single())
                    .as("the withdrawn claim no longer holds its exception").isEqualTo(2);
        } finally {
            TestcontainersConfiguration.clonerJdbc().sql("select platform_delete_tenant(:t)")
                    .param("t", sandbox).query().singleValue();
            o.sql("delete from tenant where id = :t").param("t", seed).update();
        }
        for (String table : TABLES) {
            assertThat(count(table, sandbox)).as(table + " after deleting the sandbox").isZero();
        }
    }

    // --- endpoints -----------------------------------------------------------------------------------------------------

    @Nested
    class Endpoints {

        static final UUID CLAIM = UUID.fromString("0190a0b0-0000-7000-8000-00000000c1a1");
        static final UUID EXCEPTION = UUID.fromString("0190a0b0-0000-7000-8000-00000000e1e1");

        UUID tenant;
        UUID user;
        UUID entity;

        @BeforeEach
        void setUp() {
            tenant = createTenant("SANDBOX");
            user = createUser(tenant, "analyst", "Ali Analyst");
            entity = createEntity(tenant, "EG01");
        }

        record Call(HttpMethod method, String path, String permission, String body, boolean ifMatch,
                boolean idempotencyKey) {

            MockHttpServletRequestBuilder request() {
                MockHttpServletRequestBuilder request = method == HttpMethod.GET ? get(path) : post(path).with(xsrf());
                if (body != null) {
                    request.contentType(MediaType.APPLICATION_JSON).content(body);
                }
                if (ifMatch) {
                    request.header(HttpHeaders.IF_MATCH, "\"0\"");
                }
                if (idempotencyKey) {
                    request.header("Idempotency-Key", "contract-check-1");
                }
                return request;
            }

            @Override
            public String toString() {
                return method + " " + path;
            }
        }

        static Stream<Call> specEndpoints() {
            String claim = "/api/claims/" + CLAIM;
            return Stream.of(
                    new Call(HttpMethod.GET, "/api/exceptions?expiringWithinBusinessDays=5&state=OPEN",
                            "disputes:read", null, false, false),
                    new Call(HttpMethod.POST, "/api/exceptions/" + EXCEPTION + "/dismiss", "claims:manage",
                            "{\"reason\": \"Duplicate of a settled item\"}", true, false),
                    new Call(HttpMethod.POST, "/api/exceptions/" + EXCEPTION + "/write-off-request",
                            "writeoffs:request", "{\"reason\": \"Claim window passed\"}", true, false),
                    new Call(HttpMethod.POST, "/api/claims", "claims:manage",
                            "{\"exceptionIds\": [\"" + EXCEPTION + "\"]}", false, false),
                    new Call(HttpMethod.GET, "/api/claims?state=DRAFT", "disputes:read", null, false, false),
                    new Call(HttpMethod.GET, claim, "disputes:read", null, false, false),
                    new Call(HttpMethod.POST, claim + "/submit", "claims:manage", "{\"digits\": \"ARABIC_INDIC\"}",
                            true, false),
                    new Call(HttpMethod.POST, claim + "/acknowledge", "claims:manage",
                            "{\"acknowledgedOn\": \"2026-12-02\", \"providerReference\": \"SWC-2026-1187\"}", true,
                            false),
                    new Call(HttpMethod.POST, claim + "/recoveries", "claims:manage", """
                            {"kind": "CREDIT_NOTE", "documentNumber": "SWC-2026-1187", "documentDate": "2026-12-02",
                             "netMinor": 168300, "vatMinor": 0, "amountMinor": 168300, "currency": "EGP"}
                            """, true, true),
                    new Call(HttpMethod.POST, claim + "/lines/" + EXCEPTION + "/decision", "claims:manage",
                            "{\"acceptedMinor\": 0, \"reasonCode\": \"RTS-CONFIRMED\"}", true, false),
                    new Call(HttpMethod.POST, claim + "/lines/" + EXCEPTION + "/accept-rejection",
                            "claims:accept-rejection", "{\"note\": \"RTS confirmed by the courier feed\"}", true,
                            false),
                    new Call(HttpMethod.GET, claim + "/evidence-pack?digits=LATIN", "disputes:read", null, false,
                            false),
                    new Call(HttpMethod.GET, claim + "/evidence.csv", "disputes:read", null, false, false));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("specEndpoints")
        void passesTheGuardWithItsPermission(Call call) throws Exception {
            // build phase: with the permission the call reaches the domain (404 for the unknown ids, 409/422 for an
            // invalid command, 200 for lists), never 403 or 501
            int status = mvc.perform(call.request().with(session(tenant, user, List.of(entity), call.permission())))
                    .andReturn().getResponse().getStatus();
            assertThat(status).as(call.toString()).isNotIn(403, 501).isLessThan(500);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("specEndpoints")
        void isForbiddenWithoutItsPermission(Call call) throws Exception {
            mvc.perform(call.request().with(session(tenant, user, "audit:read")))
                    .andExpect(status().isForbidden());
        }

        @Test
        void commandsRequireIfMatch() throws Exception {
            mvc.perform(post("/api/claims/" + CLAIM + "/submit").with(xsrf())
                            .with(session(tenant, user, "claims:manage")))
                    .andExpect(status().is(428))
                    .andExpect(jsonPath("$.code").value("if_match_required"));
        }

        @Test
        void theOpenApiDocumentDescribesTheTwelveEndpoints() throws Exception {
            mvc.perform(get("/api/openapi"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.paths['/api/exceptions'].get.tags[0]").value("Disputes"))
                    .andExpect(jsonPath("$.paths['/api/exceptions/{id}/dismiss'].post").exists())
                    .andExpect(jsonPath("$.paths['/api/exceptions/{id}/write-off-request'].post").exists())
                    .andExpect(jsonPath("$.paths['/api/claims'].post").exists())
                    .andExpect(jsonPath("$.paths['/api/claims'].get").exists())
                    .andExpect(jsonPath("$.paths['/api/claims/{id}'].get").exists())
                    .andExpect(jsonPath("$.paths['/api/claims/{id}/submit'].post").exists())
                    .andExpect(jsonPath("$.paths['/api/claims/{id}/acknowledge'].post").exists())
                    .andExpect(jsonPath("$.paths['/api/claims/{id}/recoveries'].post").exists())
                    .andExpect(jsonPath("$.paths['/api/claims/{id}/lines/{exceptionId}/accept-rejection'].post")
                            .exists())
                    .andExpect(jsonPath("$.paths['/api/claims/{id}/evidence-pack'].get").exists())
                    .andExpect(jsonPath("$.paths['/api/claims/{id}/lines/{exceptionId}/decision'].post").exists())
                    .andExpect(jsonPath("$.paths['/api/claims/{id}/evidence.csv'].get").exists());
        }
    }

    // --- fixtures (explicit columns; JdbcClient of the app role inside asSystem, or the owner) --------------------------

    static UUID insertProvider(UUID tenant, String code) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar, email)
                        values (:id, :t, 'PROVIDER', :code, :code, :code, :email)
                        """)
                .param("id", id).param("t", tenant).param("code", code)
                .param("email", code.toLowerCase() + "@courier.example").update();
        return id;
    }

    /** A COD exception whose type is the evidence key's first segment and whose AWB is its third. */
    static UUID insertException(JdbcClient client, UUID tenant, UUID entity, UUID provider, String evidenceKey,
            String state, long exposure, long claimable) {
        UUID id = Ids.newId();
        String[] segments = evidenceKey.split(":");
        client.sql("""
                        insert into disputes.exception_item (id, tenant_id, entity_id, type, state, evidence_key,
                                                             provider_party_id, awb, component, currency,
                                                             exposure_minor, claimable_minor, liability_rule,
                                                             calendar_id, claim_window_bd, trigger_date, deadline_date,
                                                             raised_on, evidence)
                        values (:id, :t, :e, cast(:type as text), cast(:state as text), cast(:key as text), :provider,
                                cast(:awb as text), 'COD', 'EGP', :exposure, :claimable,
                                case when cast(:claimable as bigint) < cast(:exposure as bigint)
                                     then '{"rule": "DECLARED_VALUE_CAPPED", "capMinor": 200000}'::jsonb
                                     else '{"rule": "FULL_EXPOSURE"}'::jsonb end,
                                (select le.calendar_id from legal_entity le where le.id = :e), 60, date '2026-10-07',
                                date '2026-12-31', date '2026-12-02', '{"rows": []}'::jsonb)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("type", segments[0])
                .param("state", state).param("key", evidenceKey).param("provider", provider)
                .param("awb", segments[2]).param("exposure", exposure).param("claimable", claimable).update();
        return id;
    }

    static UUID insertClaim(JdbcClient client, UUID tenant, UUID entity, UUID provider, int seq, String state,
            UUID[] documents) {
        UUID id = Ids.newId();
        boolean submitted = documents != null;
        client.sql("""
                        insert into disputes.claim (id, tenant_id, entity_id, number, number_year, number_seq,
                                                    provider_party_id, state, currency, period_start, period_end,
                                                    created_on, submitted_on, response_time_bd, response_due_on,
                                                    settled_on, withdrawn_on, withdrawal_reason,
                                                    evidence_pack_document_id, evidence_csv_document_id,
                                                    email_document_id)
                        values (:id, :t, :e, cast(:number as text), 2026, :seq, :provider, cast(:state as text), 'EGP',
                                date '2026-10-04', date '2026-10-07', date '2026-12-02',
                                case when cast(:submitted as boolean) then date '2026-12-02' end,
                                case when cast(:submitted as boolean) then 10 end,
                                case when cast(:submitted as boolean) then date '2026-12-16' end,
                                case when cast(:state as text) = 'SETTLED' then date '2026-12-02' end,
                                case when cast(:state as text) = 'WITHDRAWN' then date '2026-12-01' end,
                                case when cast(:state as text) = 'WITHDRAWN' then 'Raised in error' end,
                                cast(:pack as uuid), cast(:csv as uuid), cast(:email as uuid))
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("number", "CLM-2026-%04d".formatted(seq))
                .param("seq", seq).param("provider", provider).param("state", state).param("submitted", submitted)
                .param("pack", submitted ? documents[0] : null).param("csv", submitted ? documents[1] : null)
                .param("email", submitted ? documents[2] : null).update();
        return id;
    }

    static UUID insertLine(JdbcClient client, UUID tenant, UUID entity, UUID claim, UUID exception, int lineNo,
            long claimed, String decision, long accepted) {
        UUID id = Ids.newId();
        client.sql("""
                        insert into disputes.claim_line (id, tenant_id, entity_id, claim_id, exception_id, line_no,
                                                         claimed_minor, decision, accepted_minor, reason_code,
                                                         decided_on, decision_source)
                        values (:id, :t, :e, :claim, :exception, :lineNo, :claimed, cast(:decision as text), :accepted,
                                case when cast(:decision as text) = 'REJECTED' then 'RTS-CONFIRMED' end,
                                case when cast(:decision as text) is not null then date '2026-12-02' end,
                                case when cast(:decision as text) is not null then 'RESPONSE_FILE' end)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("claim", claim)
                .param("exception", exception).param("lineNo", lineNo).param("claimed", claimed)
                .param("decision", decision).param("accepted", accepted).update();
        return id;
    }

    static UUID insertRecovery(JdbcClient client, UUID tenant, UUID entity, UUID claim, UUID provider, String kind,
            String number, long amount) {
        UUID id = Ids.newId();
        client.sql("""
                        insert into disputes.recovery (id, tenant_id, entity_id, claim_id, provider_party_id, kind,
                                                       state, document_number, document_date, currency, net_minor,
                                                       amount_minor, receivable_key, recorded_on)
                        values (:id, :t, :e, :claim, :provider, cast(:kind as text), 'ALLOCATED', cast(:number as text),
                                date '2026-12-02', 'EGP', :amount, :amount, 'REMIT:SWIFT:CN-' || cast(:number as text),
                                date '2026-12-02')
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("claim", claim)
                .param("provider", provider).param("kind", kind).param("number", number).param("amount", amount)
                .update();
        return id;
    }

    static UUID allocate(JdbcClient client, UUID tenant, UUID entity, UUID recovery, UUID claim, UUID exception,
            long amount) {
        UUID id = Ids.newId();
        client.sql("""
                        insert into disputes.recovery_allocation (id, tenant_id, entity_id, recovery_id, claim_id,
                                                                  exception_id, amount_minor, allocated_on)
                        values (:id, :t, :e, :recovery, :claim, :exception, :amount, date '2026-12-02')
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("recovery", recovery)
                .param("claim", claim).param("exception", exception).param("amount", amount).update();
        return id;
    }

    static UUID insertDocument(UUID tenant, UUID entity, String kind, String fileName, String contentType)
            throws NoSuchAlgorithmException {
        byte[] content = (kind + " " + tenant + " " + Ids.newId()).getBytes(StandardCharsets.UTF_8);
        byte[] sha = MessageDigest.getInstance("SHA-256").digest(content);
        owner().sql("insert into document_blob (sha256, bytes, size_bytes) values (:sha, :bytes, :size)")
                .param("sha", sha).param("bytes", content).param("size", content.length).update();
        UUID id = Ids.newId();
        owner().sql("""
                        insert into document (id, tenant_id, entity_id, kind, subject_type, file_name, content_type,
                                              size_bytes, sha256)
                        values (:id, :t, :e, :kind, 'claim', :fileName, :contentType, :size, :sha)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("kind", kind)
                .param("fileName", fileName).param("contentType", contentType).param("size", content.length)
                .param("sha", sha).update();
        return id;
    }

    // --- helpers -------------------------------------------------------------------------------------------------------

    private static List<String> relations(String relkind) {
        return owner().sql("""
                        select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname = 'disputes' and c.relkind = :kind order by 1
                        """)
                .param("kind", relkind).query(String.class).list();
    }

    private static List<String> columns(String view) {
        return owner().sql("""
                        select column_name from information_schema.columns
                        where table_schema = 'disputes' and table_name = :view order by ordinal_position
                        """)
                .param("view", view).query(String.class).list();
    }

    private static boolean tablePrivilege(String relation, String privilege) {
        return owner().sql("select has_table_privilege('mizan_app', :relation, :privilege)")
                .param("relation", "disputes." + relation).param("privilege", privilege)
                .query(Boolean.class).single();
    }

    private static List<String> updatableColumns(String table) {
        return owner().sql("""
                        select a.attname from pg_attribute a
                        where a.attrelid = cast(:table as regclass) and a.attnum > 0 and not a.attisdropped
                          and has_column_privilege('mizan_app', a.attrelid, a.attnum, 'UPDATE')
                        order by a.attnum
                        """)
                .param("table", "disputes." + table).query(String.class).list();
    }

    private static long count(String table, UUID tenant) {
        return owner().sql("select count(*) from disputes." + table + " where tenant_id = :t")
                .param("t", tenant).query(Long.class).single();
    }

}
