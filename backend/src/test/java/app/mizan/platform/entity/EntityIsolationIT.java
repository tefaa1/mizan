package app.mizan.platform.entity;

import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static app.mizan.platform.tenancy.TestTenants.SEED_ENTITY;
import static app.mizan.platform.tenancy.TestTenants.SEED_TENANT;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.inScope;
import static app.mizan.platform.tenancy.TestTenants.inTenant;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.party.PartyKind;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.PrincipalKind;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.SqlStateProblems;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Legal entities inside one tenant (ADR-013): a transaction scoped to one entity reads and writes no row of another
 * entity, in every table with {@code entity_id}; the request's entity comes from {@code X-Mizan-Entity} within the
 * session's scope; go-live moves by compare-and-set.
 */
@PlatformDataTest
class EntityIsolationIT {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    EntityContext entityContext;

    @Autowired
    LegalEntities legalEntities;

    @Autowired
    Parties parties;

    @Autowired
    AuditLog auditLog;

    TransactionTemplate transactions;
    UUID tenant;
    UUID eg01;
    UUID eg02;
    UUID maker;
    UUID checker;

    @BeforeEach
    void setUp() throws Exception {
        transactions = new TransactionTemplate(transactionManager);
        tenant = createTenant("REAL");
        eg01 = createEntity(tenant, "EG01");
        eg02 = createEntity(tenant, "EG02");
        maker = createUser(tenant, "accountant", "Nadia Helmy");
        checker = createUser(tenant, "finance_manager", "Tarek Mansour");
        byte[] content = ("evidence " + tenant).getBytes(StandardCharsets.UTF_8);
        byte[] sha = MessageDigest.getInstance("SHA-256").digest(content);
        owner().sql("insert into document_blob (sha256, bytes, size_bytes) values (:sha, :bytes, :size)")
                .param("sha", sha).param("bytes", content).param("size", content.length).update();
        for (UUID entity : new UUID[] {eg01, eg02, null}) {
            insertRows(entity, sha, content.length);
        }
    }

    @Test
    void aScopeOfOneEntityReadsNoRowOfAnotherInAnyEntityTable() {
        List<String> entityTables = owner().sql("""
                        select format('%I.%I', n.nspname, c.relname)
                        from pg_class c
                        join pg_namespace n on n.oid = c.relnamespace
                        join pg_attribute a on a.attrelid = c.oid and a.attname = 'entity_id' and a.attnum > 0
                                               and not a.attisdropped
                        where c.relkind in ('r', 'p') and n.nspname not in ('pg_catalog', 'information_schema')
                          and n.nspname not like 'pg\\_%'
                          and has_table_privilege('mizan_app', c.oid, 'SELECT')
                        order by 1
                        """)
                .query(String.class).list();
        assertThat(entityTables).contains("public.approval_decision", "public.approval_policy",
                "public.approval_request", "public.audit_event", "public.document");

        for (UUID[] pair : new UUID[][] {{eg01, eg02}, {eg02, eg01}}) {
            UUID mine = pair[0];
            Map<String, Long> others = new TreeMap<>();
            Map<String, Long> own = new TreeMap<>();
            inScope(transactions, tenant, PrincipalKind.STAFF, List.of(mine), status -> {
                for (String table : entityTables) {
                    others.put(table, jdbc.sql("select count(*) from " + table + " where entity_id <> :mine")
                            .param("mine", mine).query(Long.class).single());
                    own.put(table, jdbc.sql("select count(*) from " + table + " where entity_id = :mine")
                            .param("mine", mine).query(Long.class).single());
                }
                return null;
            });

            assertThat(others).as("rows of another entity").allSatisfy((table, rows) -> assertThat(rows).as(table)
                    .isZero());
            assertThat(own).containsEntry("public.approval_decision", 1L)
                    .containsEntry("public.approval_policy", 1L)
                    .containsEntry("public.approval_request", 1L)
                    .containsEntry("public.audit_event", 1L)
                    .containsEntry("public.document", 1L);
        }
    }

    @Test
    void theSeedsEntityRowsAreInvisibleToAScopeThatDoesNotNameIt() {
        long seedPolicies = inScope(transactions, SEED_TENANT, PrincipalKind.STAFF, List.of(SEED_ENTITY),
                status -> jdbc.sql("select count(*) from approval_policy").query(Long.class).single());
        long withAnotherEntity = inScope(transactions, SEED_TENANT, PrincipalKind.STAFF, List.of(eg01),
                status -> jdbc.sql("select count(*) from approval_policy").query(Long.class).single());

        assertThat(seedPolicies).isPositive();
        assertThat(withAnotherEntity).isZero();
    }

    @Test
    void withoutAnEntityScopeOnlyTenantWideRowsAreVisible() {
        Map<String, Long> counts = inTenant(transactions, tenant, status -> Map.of(
                "approval_request", jdbc.sql("select count(*) from approval_request").query(Long.class).single(),
                "approval_policy", jdbc.sql("select count(*) from approval_policy").query(Long.class).single(),
                "approval_decision", jdbc.sql("select count(*) from approval_decision").query(Long.class).single(),
                "audit_event", jdbc.sql("select count(*) from audit_event").query(Long.class).single(),
                "document", jdbc.sql("select count(*) from document").query(Long.class).single(),
                "legal_entity", jdbc.sql("select count(*) from legal_entity").query(Long.class).single()));

        assertThat(counts).containsEntry("approval_request", 0L)
                .containsEntry("approval_policy", 0L)
                .containsEntry("approval_decision", 0L)
                .containsEntry("audit_event", 1L)
                .containsEntry("document", 1L)
                .containsEntry("legal_entity", 2L);
    }

    @Test
    void theScopeFailsClosedForAnUnknownPrincipalOrAMalformedList() {
        Map<String, Long> visible = new TreeMap<>();
        Map<String, String[]> settings = Map.of(
                "a staff scope", new String[] {"staff", "{" + eg01 + "}"},
                "an upper-case principal", new String[] {"STAFF", "{" + eg01 + "}"},
                "a system scope", new String[] {"system", "{" + eg01 + "," + eg02 + "}"},
                "an unknown principal", new String[] {"visitor", "{" + eg01 + "}"},
                "no principal", new String[] {"", "{" + eg01 + "}"},
                "a malformed list", new String[] {"staff", eg01.toString()},
                "a list with garbage", new String[] {"staff", "{" + eg01 + ",garbage}"},
                "an empty list", new String[] {"staff", "{}"});
        settings.forEach((label, values) -> visible.put(label, inScope(transactions, tenant, PrincipalKind.STAFF,
                List.of(eg01), status -> {
                    jdbc.sql("select set_config('app.principal_kind', :kind, true), "
                                    + "set_config('app.entity_ids', :ids, true)")
                            .param("kind", values[0]).param("ids", values[1]).query().singleRow();
                    return jdbc.sql("select count(*) from approval_request").query(Long.class).single();
                })));

        assertThat(visible).containsEntry("a staff scope", 1L)
                .containsEntry("an upper-case principal", 1L)
                .containsEntry("a system scope", 2L)
                .containsEntry("an unknown principal", 0L)
                .containsEntry("no principal", 0L)
                .containsEntry("a malformed list", 0L)
                .containsEntry("a list with garbage", 0L)
                .containsEntry("an empty list", 0L);
    }

    @Test
    void rowsCannotBeWrittenIntoOrMovedToAnEntityOutsideTheScope() {
        assertThatThrownBy(() -> inScope(transactions, tenant, PrincipalKind.STAFF, List.of(eg01), status -> jdbc
                .sql("""
                        insert into audit_event (id, tenant_id, entity_id, actor_kind, action, subject_type, subject_id,
                                                 summary)
                        values (:id, :t, :e, 'SYSTEM', 'test.forged', 'test', 'x', 'forged')
                        """)
                .param("id", Ids.newId()).param("t", tenant).param("e", eg02).update()))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> inScope(transactions, tenant, PrincipalKind.STAFF, List.of(eg01), status -> jdbc
                .sql("update approval_request set entity_id = :other where entity_id = :mine")
                .param("other", eg02).param("mine", eg01).update()))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> inScope(transactions, tenant, PrincipalKind.STAFF, List.of(eg01), status -> {
            auditLog.recordForEntity(eg02, "test.forged", "test", "x", "Forged through the API", Map.of());
            return null;
        })).satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));

        int updated = inScope(transactions, tenant, PrincipalKind.STAFF, List.of(eg01), status -> jdbc
                .sql("update approval_request set summary = 'hijacked' where entity_id = :other")
                .param("other", eg02).update());
        int deleted = inScope(transactions, tenant, PrincipalKind.STAFF, List.of(eg01), status -> jdbc
                .sql("delete from document where entity_id = :other").param("other", eg02).update());
        inScope(transactions, tenant, PrincipalKind.STAFF, List.of(eg01), status -> {
            auditLog.recordForEntity(eg01, "test.recorded", "test", "y", "Inside the scope", Map.of());
            return null;
        });

        assertThat(updated).isZero();
        assertThat(deleted).isZero();
        assertThat(owner().sql("select count(*) from approval_request where tenant_id = :t and summary = 'hijacked'")
                .param("t", tenant).query(Long.class).single()).isZero();
        assertThat(owner().sql("select entity_id from audit_event where tenant_id = :t and action = 'test.recorded'")
                .param("t", tenant).query(UUID.class).single()).isEqualTo(eg01);
        assertThat(owner().sql("select count(*) from audit_event where tenant_id = :t and action = 'test.forged'")
                .param("t", tenant).query(Long.class).single()).isZero();
    }

    @Test
    void theDecisionGuardKeepsTheMakerOutAndTheDecisionOnTheRequestsEntity() {
        UUID request = owner().sql("select id from approval_request where entity_id = :e").param("e", eg01)
                .query(UUID.class).single();
        UUID secondChecker = createUser(tenant, "owner", "Laila Farouk");

        Throwable makerDecides = catchThrowable(() -> inScope(transactions, tenant, PrincipalKind.STAFF, List.of(eg01),
                status -> jdbc.sql("""
                                insert into approval_decision (id, tenant_id, entity_id, request_id, level, decided_by,
                                                               decision)
                                values (:id, :t, :e, :request, 2, :maker, 'APPROVE')
                                """)
                        .param("id", Ids.newId()).param("t", tenant).param("e", eg01).param("request", request)
                        .param("maker", maker).update()));
        Throwable wrongEntity = catchThrowable(() -> owner().sql("""
                        insert into approval_decision (id, tenant_id, entity_id, request_id, level, decided_by, decision)
                        values (:id, :t, :e, :request, 2, :checker, 'APPROVE')
                        """)
                .param("id", Ids.newId()).param("t", tenant).param("e", eg02).param("request", request)
                .param("checker", secondChecker).update());

        assertThat(sqlState(makerDecides)).isEqualTo("MZ004");
        assertThat(SqlStateProblems.problemFor(makerDecides)).get()
                .satisfies(problem -> assertThat(problem.getProperties())
                        .containsEntry("code", "segregation_of_duties")
                        .containsEntry("rule", "maker_cannot_decide"));
        assertThat(sqlState(wrongEntity)).as("a decision on another entity than its request's").isEqualTo("P0002");
    }

    @Test
    void theRequestsEntityIsTheHeaderInsideTheScopeElseThePrimaryElseTheFirstOfTheScope() {
        assertThat(entityOfRequest(List.of(eg01, eg02), null)).isEqualTo(eg01);
        assertThat(entityOfRequest(List.of(eg02, eg01), null)).as("the primary entity first").isEqualTo(eg01);
        assertThat(entityOfRequest(List.of(eg02), null)).as("the primary entity is out of scope").isEqualTo(eg02);
        assertThat(entityOfRequest(List.of(eg01, eg02), eg02.toString())).isEqualTo(eg02);
        assertThat(entityOfRequest(List.of(eg01, eg02), " " + eg02 + " ")).isEqualTo(eg02);
        assertThat(entityOfRequest(List.of(eg01, eg02), "")).isEqualTo(eg01);

        assertThat(failureOf(() -> entityOfRequest(List.of(eg01), eg02.toString())))
                .satisfies(e -> assertThat(e.code()).isEqualTo("entity_out_of_scope"))
                .satisfies(e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThat(failureOf(() -> entityOfRequest(List.of(), null)))
                .satisfies(e -> assertThat(e.code()).isEqualTo("entity_out_of_scope"));
        assertThat(failureOf(() -> entityOfRequest(List.of(eg01, eg02), "EG02")))
                .satisfies(e -> assertThat(e.code()).isEqualTo("invalid_entity"))
                .satisfies(e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));

        LegalEntity entity = inRequest(List.of(eg01, eg02), eg02.toString(), entityContext::requireEntity);
        assertThat(entity.code()).isEqualTo("EG02");
        assertThat(entity.mode()).isEqualTo(EntityMode.FINANCE_OPS);
        assertThat(entity.functionalCurrency()).isEqualTo("EGP");
        assertThat(entity.zoneId()).isEqualTo(ZoneId.of("Africa/Cairo"));
        assertThat(entity.goLiveState()).isEqualTo(GoLiveState.NOT_STARTED);
    }

    @Test
    void outsideARequestTheEntityIsThePrimaryOneInScope() throws Exception {
        UUID entity = EntityScope.callWithAll(tenant, entityContext::requireEntityId);

        assertThat(entity).isEqualTo(eg01);
    }

    @Test
    void goLiveMovesByCompareAndSetInsideTheScopeAndIsAudited() throws Exception {
        LegalEntity moved = EntityScope.callAs(tenant, PrincipalKind.STAFF, List.of(eg01),
                () -> legalEntities.setGoLiveState(eg01, GoLiveState.NOT_STARTED, GoLiveState.IMPORTED));

        assertThat(moved.goLiveState()).isEqualTo(GoLiveState.IMPORTED);
        assertThat(moved.version()).isEqualTo(1);
        assertThat(owner().sql("""
                        select entity_id::text || '|' || subject_type || '|' || subject_id || '|' || (data ->> 'from')
                               || '|' || (data ->> 'to')
                        from audit_event where tenant_id = :t and action = 'entity.golive_state_changed'
                        """)
                .param("t", tenant).query(String.class).single())
                .isEqualTo(eg01 + "|legal_entity|" + eg01 + "|NOT_STARTED|IMPORTED");

        DomainException stale = failureOf(() -> EntityScope.callAs(tenant, PrincipalKind.STAFF, List.of(eg01),
                () -> legalEntities.setGoLiveState(eg01, GoLiveState.NOT_STARTED, GoLiveState.IMPORTED)));
        assertThat(stale.code()).isEqualTo("golive_state_changed");
        assertThat(stale.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(stale.properties()).containsEntry("currentState", "IMPORTED");

        DomainException outOfScope = failureOf(() -> EntityScope.callAs(tenant, PrincipalKind.STAFF, List.of(eg01),
                () -> legalEntities.setGoLiveState(eg02, GoLiveState.NOT_STARTED, GoLiveState.IMPORTED)));
        assertThat(outOfScope.code()).isEqualTo("entity_out_of_scope");
        assertThat(owner().sql("select go_live_state from legal_entity where id = :id").param("id", eg02)
                .query(String.class).single()).isEqualTo("NOT_STARTED");

        UUID missing = Ids.newId();
        DomainException notFound = failureOf(() -> EntityScope.callAs(tenant, PrincipalKind.STAFF, List.of(missing),
                () -> legalEntities.setGoLiveState(missing, GoLiveState.NOT_STARTED, GoLiveState.IMPORTED)));
        assertThat(notFound.status()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void entitiesAndPartiesAreReadWithinTheTenant() throws Exception {
        UUID supplier = Ids.newId();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar, email, user_id)
                        values (:id, :t, 'SUPPLIER', 'DELTA-PKG', 'Delta Packaging', 'دلتا للتغليف',
                                'ap@delta.example', :user)
                        """)
                .param("id", supplier).param("t", tenant).param("user", maker).update();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar)
                        values (:id, :t, 'PROVIDER', 'SWIFT', 'Swift Couriers', 'سويفت')
                        """)
                .param("id", Ids.newId()).param("t", tenant).update();

        List<String> codes = TenantContext.callAs(tenant,
                () -> legalEntities.list().stream().map(LegalEntity::code).toList());
        LegalEntity primary = TenantContext.callAs(tenant, legalEntities::primary);
        LegalEntity seedPrimary = TenantContext.callAs(SEED_TENANT, legalEntities::primary);
        boolean foreignEntityFound = TenantContext.callAs(tenant, () -> legalEntities.find(SEED_ENTITY).isPresent());
        Party found = TenantContext.callAs(tenant, () -> parties.findByCode("DELTA-PKG").orElseThrow());
        List<String> suppliers = TenantContext.callAs(tenant,
                () -> parties.list(PartyKind.SUPPLIER).stream().map(Party::code).toList());
        List<String> all = TenantContext.callAs(tenant, () -> parties.list(null).stream().map(Party::code).toList());
        boolean seedPartyFound = TenantContext.callAs(tenant, () -> parties.findByCode("SWIFT").isPresent()
                && parties.findByCode("NILE").isPresent());

        assertThat(codes).containsExactly("EG01", "EG02");
        assertThat(primary.id()).isEqualTo(eg01);
        assertThat(seedPrimary.id()).isEqualTo(SEED_ENTITY);
        assertThat(seedPrimary.code()).isEqualTo("EG01");
        assertThat(foreignEntityFound).as("another tenant's entity").isFalse();
        assertThat(found.id()).isEqualTo(supplier);
        assertThat(found.kind()).isEqualTo(PartyKind.SUPPLIER);
        assertThat(found.nameAr()).isEqualTo("دلتا للتغليف");
        assertThat(found.userId()).isEqualTo(maker);
        assertThat(suppliers).containsExactly("DELTA-PKG");
        assertThat(all).containsExactlyInAnyOrder("DELTA-PKG", "SWIFT");
        assertThat(seedPartyFound).as("the seed's NILE party is another tenant's").isFalse();

        UUID empty = createTenant("REAL");
        DomainException noPrimary = failureOf(() -> TenantContext.callAs(empty, legalEntities::primary));
        assertThat(noPrimary.code()).isEqualTo("no_primary_entity");
        assertThat(noPrimary.status()).isEqualTo(HttpStatus.CONFLICT);
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    /** One policy, request, decision, document and audit event of the entity ({@code null} = tenant-wide audit and document). */
    private void insertRows(UUID entity, byte[] sha, int size) {
        UUID subject = Ids.newId();
        if (entity != null) {
            UUID policy = Ids.newId();
            owner().sql("""
                            insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from,
                                                         state, rules)
                            values (:id, :t, :e, 'WRITE_OFF', 1, date '2026-01-01', 'ACTIVE', '{"levels": []}')
                            """)
                    .param("id", policy).param("t", tenant).param("e", entity).update();
            UUID request = Ids.newId();
            owner().sql("""
                            insert into approval_request (id, tenant_id, entity_id, subject_type, subject_id, maker_id,
                                                          policy_id, policy_version, required_levels, state, summary)
                            values (:id, :t, :e, 'WRITE_OFF', :subject, :maker, :policy, 1, 1, 'PENDING', 'Write off')
                            """)
                    .param("id", request).param("t", tenant).param("e", entity).param("subject", subject)
                    .param("maker", maker).param("policy", policy).update();
            owner().sql("""
                            insert into approval_decision (id, tenant_id, entity_id, request_id, level, decided_by, decision)
                            values (:id, :t, :e, :request, 1, :checker, 'APPROVE')
                            """)
                    .param("id", Ids.newId()).param("t", tenant).param("e", entity).param("request", request)
                    .param("checker", checker).update();
        }
        owner().sql("""
                        insert into document (id, tenant_id, entity_id, kind, subject_type, subject_id, file_name,
                                              content_type, size_bytes, sha256, created_by)
                        values (:id, :t, :e, 'UPLOAD', 'test', :subject, 'evidence.csv', 'text/csv', :size, :sha,
                                :maker)
                        """)
                .param("id", Ids.newId()).param("t", tenant).param("e", entity).param("subject", subject)
                .param("size", size).param("sha", sha).param("maker", maker).update();
        owner().sql("""
                        insert into audit_event (id, tenant_id, entity_id, actor_kind, action, subject_type, subject_id,
                                                 summary)
                        values (:id, :t, :e, 'SYSTEM', 'test.seeded', 'test', :subject, 'seeded')
                        """)
                .param("id", Ids.newId()).param("t", tenant).param("e", entity).param("subject", subject.toString())
                .update();
    }

    private UUID entityOfRequest(List<UUID> scope, String header) {
        return inRequest(scope, header, entityContext::requireEntityId);
    }

    /** Runs {@code work} as a staff request of the tenant with the given scope and {@code X-Mizan-Entity} header. */
    private <T> T inRequest(List<UUID> scope, String header, Callable<T> work) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/anything");
        if (header != null) {
            request.addHeader(EntityContext.HEADER, header);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            return EntityScope.callAs(tenant, PrincipalKind.STAFF, scope, work);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    private static DomainException failureOf(Callable<?> work) {
        try {
            work.call();
        } catch (DomainException e) {
            return e;
        } catch (Exception e) {
            throw new AssertionError("expected a DomainException", e);
        }
        throw new AssertionError("expected a DomainException, but the call succeeded");
    }
}
