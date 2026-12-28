package app.mizan.platform.tenancy;

import static app.mizan.platform.tenancy.TestTenants.SEED_ENTITY;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.inScope;
import static app.mizan.platform.tenancy.TestTenants.inTenant;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.withoutTenant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.db.TenantAwareJpaTransactionManager;
import app.mizan.platform.ids.Ids;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Row Level Security as the application sees it: connected as {@code mizan_app}, through the tenant-aware transaction
 * manager. Covers every relation the app role can read (SPEC 2.3, ADR-013): tables and partitions have forced RLS and
 * the tenant policy, tables with {@code entity_id} also the restrictive entity policy, views are
 * {@code security_invoker}, no materialized or foreign table is readable. Writes {@code target/artifacts/rls-coverage.json}.
 */
@PlatformDataTest
class RowLevelSecurityIT {

    /** Readable relations deliberately without the tenant policy, with the reason the Proof page shows. */
    static final Map<String, String> EXCEPTIONS = Map.of(
            "public.tenant", "read-only to the app role: the platform reads a tenant before one is bound (sign-in, "
                    + "demo sessions); its few writes go through narrow SECURITY DEFINER functions",
            "public.work_item", "the cross-tenant work queue: the claim must see every tenant's due work; each job "
                    + "then runs bound to its own tenant");

    static final Path ARTIFACT = Path.of("target", "artifacts", "rls-coverage.json");

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @PersistenceContext
    EntityManager entityManager;

    TransactionTemplate transactions;
    UUID tenantA;
    UUID tenantB;
    UUID userA;
    UUID userB;

    @BeforeEach
    void setUp() {
        transactions = new TransactionTemplate(transactionManager);
        tenantA = createTenant("REAL");
        tenantB = createTenant("REAL");
        userA = createUser(tenantA, "owner", "Amira A");
        userB = createUser(tenantB, "owner", "Bassem B");
        insertAuditEvent(tenantA, "a-event");
        insertAuditEvent(tenantB, "b-event");
    }

    @Test
    void theApplicationConnectsAsTheUnprivilegedRole() {
        Map<String, Object> role = jdbc.sql("""
                        select current_user as name, r.rolsuper, r.rolbypassrls
                        from pg_roles r where r.rolname = current_user
                        """)
                .query().singleRow();

        assertThat(role).containsEntry("name", "mizan_app")
                .containsEntry("rolsuper", false)
                .containsEntry("rolbypassrls", false);
        assertThat(transactionManager).isInstanceOf(TenantAwareJpaTransactionManager.class);
    }

    @Test
    void everyRelationTheApplicationCanReadIsProtected() throws IOException {
        List<Relation> readable = readableRelations();
        Map<String, Integer> byKind = new LinkedHashMap<>();
        for (String kind : List.of("table", "partition", "view", "matview", "foreign")) {
            byKind.put(kind, 0);
        }
        List<Map<String, Object>> exceptions = new ArrayList<>();
        List<Map<String, Object>> uncovered = new ArrayList<>();
        List<Map<String, Object>> covered = new ArrayList<>();
        for (Relation relation : readable) {
            byKind.merge(relation.kind(), 1, Integer::sum);
            if (EXCEPTIONS.containsKey(relation.name())) {
                exceptions.add(Map.of("relation", relation.name(), "reason", EXCEPTIONS.get(relation.name())));
                continue;
            }
            List<String> problems = relation.problems();
            if (problems.isEmpty()) {
                covered.add(Map.of("relation", relation.name(), "kind", relation.kind(),
                        "entityScoped", relation.hasEntityId()));
            } else {
                uncovered.add(Map.of("relation", relation.name(), "kind", relation.kind(), "problems", problems));
            }
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("generatedAt", Instant.now().toString());
        report.put("role", "mizan_app");
        report.put("readable", byKind);
        report.put("covered", covered.size());
        report.put("entityScoped", covered.stream().filter(c -> (boolean) c.get("entityScoped")).count());
        report.put("exceptions", exceptions);
        report.put("uncovered", uncovered);
        report.put("relations", covered);
        Files.createDirectories(ARTIFACT.getParent());
        Files.writeString(ARTIFACT, JsonMapper.builder().build().writerWithDefaultPrettyPrinter()
                .writeValueAsString(report));

        assertThat(uncovered).as("readable relations without the protection SPEC 2.3 requires").isEmpty();
        assertThat(exceptions).extracting(e -> e.get("relation"))
                .as("every exception still exists and is readable")
                .containsExactlyInAnyOrderElementsOf(EXCEPTIONS.keySet());
        assertThat(covered).extracting(c -> c.get("relation"))
                .as("the platform's own entity-owned tables")
                .contains("public.audit_event", "public.approval_policy", "public.approval_request",
                        "public.approval_decision", "public.document");
    }

    @Test
    void boundToAFreshTenantEveryRelationIsEmpty() {
        // other tenants' rows exist, including entity-owned rows of the entities this scope (wrongly) names
        UUID entityA = createEntity(tenantA, "A01");
        owner().sql("""
                        insert into audit_event (id, tenant_id, entity_id, actor_kind, action, subject_type, subject_id,
                                                 summary)
                        values (:id, :t, :e, 'SYSTEM', 'test.seeded', 'test', 'x', 'an entity event')
                        """)
                .param("id", Ids.newId()).param("t", tenantA).param("e", entityA).update();
        UUID fresh = createTenant("REAL");
        List<Relation> relations = readableRelations().stream()
                .filter(relation -> !EXCEPTIONS.containsKey(relation.name())).toList();

        Map<String, Long> nonEmpty = new TreeMap<>();
        for (PrincipalKind kind : PrincipalKind.values()) {
            inScope(transactions, fresh, kind, List.of(SEED_ENTITY, entityA), status -> {
                for (Relation relation : relations) {
                    long rows = jdbc.sql("select count(*) from " + relation.name()).query(Long.class).single();
                    if (rows > 0) {
                        nonEmpty.put(relation.name() + " as " + kind, rows);
                    }
                }
                return null;
            });
        }

        assertThat(relations).hasSizeGreaterThan(10);
        assertThat(nonEmpty).as("rows visible to a tenant that owns none").isEmpty();
    }

    @Test
    void aBoundTenantSeesOnlyItsOwnRows() {
        inTenant(transactions, tenantA, status -> {
            assertThat(jdbc.sql("select current_setting('app.tenant_id', true)").query(String.class).single())
                    .isEqualTo(tenantA.toString());
            assertThat(ids("select id from app_user where id in (:a, :b)")).containsExactly(userA);
            assertThat(jdbc.sql("select count(*) from app_user where tenant_id = :b").param("b", tenantB)
                    .query(Long.class).single()).isZero();
            assertThat(jdbc.sql("select distinct tenant_id from audit_event").query(UUID.class).list())
                    .containsExactly(tenantA);
            return null;
        });
        inTenant(transactions, tenantB, status -> {
            assertThat(ids("select id from app_user where id in (:a, :b)")).containsExactly(userB);
            return null;
        });
    }

    @Test
    void jpaAndJdbcShareTheTenantBoundConnection() {
        Object fromJpa = inTenant(transactions, tenantA, status -> entityManager
                .createNativeQuery("select current_setting('app.tenant_id', true)").getSingleResult());

        assertThat(fromJpa).isEqualTo(tenantA.toString());
    }

    @Test
    void theScopeSettingsTravelWithTheTenant() {
        UUID entityA = createEntity(tenantA, "A01");

        List<String> settings = inScope(transactions, tenantA, PrincipalKind.STAFF, List.of(entityA), status -> jdbc
                .sql("""
                        select current_setting('app.tenant_id', true) || '|' || current_setting('app.entity_ids', true)
                               || '|' || current_setting('app.principal_kind', true) || '|'
                               || platform_entity_scope()::text
                        """)
                .query(String.class).list());
        String tenantOnly = inTenant(transactions, tenantA, status -> jdbc
                .sql("select coalesce(current_setting('app.entity_ids', true), '') || '|' "
                        + "|| coalesce(current_setting('app.principal_kind', true), '') || '|' "
                        + "|| platform_entity_scope()::text")
                .query(String.class).single());

        assertThat(settings).containsExactly(tenantA + "|{" + entityA + "}|staff|{" + entityA + "}");
        assertThat(tenantOnly).isEqualTo("{}||{}");
    }

    @Test
    void withoutATenantNothingIsVisible() {
        Long inTransaction = withoutTenant(transactions,
                status -> jdbc.sql("select count(*) from app_user").query(Long.class).single());
        Long autoCommit = jdbc.sql("select count(*) from app_user").query(Long.class).single();
        Long auditRows = jdbc.sql("select count(*) from audit_event").query(Long.class).single();

        assertThat(inTransaction).isZero();
        assertThat(autoCommit).isZero();
        assertThat(auditRows).isZero();
    }

    @Test
    void rowsCannotBeWrittenIntoAnotherTenant() {
        assertThatThrownBy(() -> inTenant(transactions, tenantA, status -> insertUserAsApp(tenantB)))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> withoutTenant(transactions, status -> insertUserAsApp(tenantA)))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));

        assertThat(owner().sql("select count(*) from app_user where tenant_id in (:a, :b)")
                .param("a", tenantA).param("b", tenantB).query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void ownRowsCanBeWrittenAndOtherTenantsRowsCannotBeChanged() {
        UUID created = inTenant(transactions, tenantA, status -> insertUserAsApp(tenantA));

        int updated = inTenant(transactions, tenantA, status -> jdbc
                .sql("update app_user set display_name = 'Hijacked' where id = :b").param("b", userB).update());
        int deleted = inTenant(transactions, tenantA, status -> jdbc
                .sql("delete from app_user where id = :b").param("b", userB).update());

        assertThat(updated).isZero();
        assertThat(deleted).isZero();
        assertThat(owner().sql("select display_name from app_user where id = :b").param("b", userB)
                .query(String.class).single()).isEqualTo("Bassem B");
        assertThat(owner().sql("select tenant_id from app_user where id = :id").param("id", created)
                .query(UUID.class).single()).isEqualTo(tenantA);
    }

    @Test
    void aRowCannotBeMovedToAnotherTenant() {
        assertThatThrownBy(() -> inTenant(transactions, tenantA, status -> jdbc
                .sql("update app_user set tenant_id = :b where id = :a").param("b", tenantB).param("a", userA)
                .update()))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
    }

    @Test
    void theTenantSettingNeverOutlivesItsTransaction() {
        UUID entityA = createEntity(tenantA, "A01");
        for (int i = 0; i < 40; i++) {
            inScope(transactions, tenantA, PrincipalKind.STAFF, List.of(entityA),
                    status -> jdbc.sql("select 1").query(Integer.class).single());
        }

        for (int i = 0; i < 40; i++) {
            String inTransaction = withoutTenant(transactions, status -> jdbc
                    .sql("select coalesce(current_setting('app.tenant_id', true), '') "
                            + "|| coalesce(current_setting('app.entity_ids', true), '') "
                            + "|| coalesce(current_setting('app.principal_kind', true), '')")
                    .query(String.class).single());
            String autoCommit = jdbc.sql("select coalesce(current_setting('app.tenant_id', true), '') "
                            + "|| coalesce(current_setting('app.entity_ids', true), '')")
                    .query(String.class).single();
            assertThat(inTransaction).isEmpty();
            assertThat(autoCommit).isEmpty();
        }
    }

    @Test
    void aNewInnerTransactionRunsAsTheSameTenantAndScope() {
        UUID entityA = createEntity(tenantA, "A01");
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        String inner = inScope(transactions, tenantA, PrincipalKind.SYSTEM, List.of(entityA),
                status -> requiresNew.execute(innerStatus -> jdbc
                        .sql("select current_setting('app.tenant_id', true) || '|' "
                                + "|| current_setting('app.entity_ids', true)")
                        .query(String.class).single()));

        assertThat(inner).isEqualTo(tenantA + "|{" + entityA + "}");
    }

    @Test
    void theAuditTrailIsAppendOnlyForTheApplication() {
        assertThatThrownBy(() -> inTenant(transactions, tenantA, status -> jdbc
                .sql("update audit_event set summary = 'edited'").update()))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> inTenant(transactions, tenantA, status -> jdbc
                .sql("delete from audit_event").update()))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
    }

    @Test
    void privilegedPlatformObjectsAreOffLimits() {
        UUID target = Ids.newId();
        String seed = TestTenants.SEED_TENANT.toString();
        for (String sql : List.of(
                "select count(*) from tenant_clone_step",
                "select count(*) from document_blob",
                "select clone_platform_app_user('" + seed + "', '" + target + "')",
                "select clone_platform_legal_entity('" + seed + "', '" + target + "')",
                "select clone_platform_role_grant('" + seed + "', '" + target + "')",
                "select clone_platform_audit_event('" + seed + "', '" + target + "')",
                "select platform_enable_rls('app_user')",
                "select platform_enable_entity_rls('document')")) {
            assertThatThrownBy(() -> jdbc.sql(sql).query().singleValue())
                    .as(sql)
                    .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        }
        assertThatThrownBy(() -> jdbc.sql("""
                        insert into tenant_clone_step (module, ordinal, clone_fn) values ('evil', 99, 'pg_sleep')
                        """).update())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> jdbc.sql("insert into document_blob (sha256, bytes) values ('\\x00', '\\x00')")
                .update())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
    }

    @Test
    void tenantsAreReadOnlyForTheApplication() {
        UUID sandbox = createTenant("SANDBOX");
        owner().sql("update tenant set last_active_at = now() - interval '3 days' where id = :id")
                .param("id", sandbox).update();
        for (String sql : List.of(
                "insert into tenant (id, name, kind, as_of_date) values ('" + Ids.newId() + "', 'Forged', 'REAL', current_date)",
                "update tenant set as_of_date = as_of_date + 30 where id = '" + sandbox + "'",
                "update tenant set primary_entity_id = null where id = '" + tenantA + "'",
                "update tenant set kind = 'SEED' where id = '" + sandbox + "'",
                "update tenant set name = 'Renamed' where id = '" + tenantA + "'",
                "update tenant set settings = '{\"ai\": true}' where id = '" + tenantA + "'",
                "update tenant set last_active_at = now() - interval '30 days' where id = '" + tenantB + "'",
                "delete from tenant where id = '" + tenantB + "'")) {
            assertThatThrownBy(() -> jdbc.sql(sql).update())
                    .as(sql)
                    .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        }

        // the activity stamp goes through a function that can only say "now"
        assertThat(jdbc.sql("select platform_touch_tenant(:id)").param("id", sandbox).query(Boolean.class).single())
                .isTrue();
        assertThat(jdbc.sql("select platform_touch_tenant(:id)").param("id", Ids.newId()).query(Boolean.class)
                .single()).as("a missing tenant").isFalse();
        assertThat(owner().sql("select last_active_at > now() - interval '1 minute' from tenant where id = :id")
                .param("id", sandbox).query(Boolean.class).single()).isTrue();
        assertThat(owner().sql("select kind from tenant where id = :id").param("id", sandbox).query(String.class)
                .single()).isEqualTo("SANDBOX");
        assertThat(owner().sql("select count(*) from tenant where id in (:a, :b) and settings = '{}'::jsonb")
                .param("a", tenantA).param("b", tenantB).query(Long.class).single()).isEqualTo(2);
    }

    /**
     * Guard for later migrations: V1's default privileges let mizan_app write every new table, which is only safe where
     * row level security confines it to the bound tenant. A table without RLS must revoke what the application does
     * not need (V3 does it for tenant); the cross-tenant work queue is the one deliberate exception.
     */
    @Test
    void noTableWithoutRowLevelSecurityIsWritableByTheApplicationExceptTheWorkQueue() {
        List<String> writable = owner().sql("""
                        select format('%I.%I', n.nspname, c.relname)
                        from pg_class c
                        join pg_namespace n on n.oid = c.relnamespace
                        where c.relkind in ('r', 'p') and n.nspname not in ('pg_catalog', 'information_schema')
                          and n.nspname not like 'pg\\_%'
                          and not c.relrowsecurity
                          and (has_table_privilege('mizan_app', c.oid, 'INSERT')
                               or has_table_privilege('mizan_app', c.oid, 'UPDATE')
                               or has_table_privilege('mizan_app', c.oid, 'DELETE')
                               or has_table_privilege('mizan_app', c.oid, 'TRUNCATE'))
                        order by 1
                        """)
                .query(String.class).list();
        List<String> updatableTenantColumns = owner().sql("""
                        select a.attname
                        from pg_attribute a
                        where a.attrelid = 'tenant'::regclass and a.attnum > 0 and not a.attisdropped
                          and has_column_privilege('mizan_app', 'tenant'::regclass, a.attnum, 'UPDATE')
                        """)
                .query(String.class).list();

        assertThat(writable).as("tables without row level security that mizan_app can write")
                .containsExactly("public.work_item");
        assertThat(updatableTenantColumns).as("tenant columns mizan_app can update").isEmpty();
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    /** A relation the app role can SELECT, with what the coverage rules look at. */
    record Relation(String name, String kind, boolean rls, boolean forced, boolean hasTenantId, boolean hasEntityId,
            boolean tenantPolicy, boolean entityPolicy, List<String> otherPermissivePolicies, boolean securityInvoker) {

        List<String> problems() {
            List<String> problems = new ArrayList<>();
            switch (kind) {
                case "table", "partition" -> {
                    if (!rls || !forced) {
                        problems.add("row level security is not enabled and forced");
                    }
                    if (!hasTenantId) {
                        problems.add("no tenant_id column");
                    }
                    if (!tenantPolicy) {
                        problems.add("no tenant_isolation policy (platform_enable_rls)");
                    }
                    if (hasEntityId && !entityPolicy) {
                        problems.add("entity_id without the restrictive entity_scope policy (platform_enable_entity_rls)");
                    }
                    for (String policy : otherPermissivePolicies) {
                        problems.add("permissive policy " + policy + " widens the tenant policy");
                    }
                }
                case "view" -> {
                    if (!securityInvoker) {
                        problems.add("view without security_invoker = true reads with its owner's rights");
                    }
                }
                case "matview" -> problems.add("materialized views must not be readable by the app role");
                default -> problems.add("foreign tables cannot enforce row level security");
            }
            return problems;
        }
    }

    private static List<Relation> readableRelations() {
        return owner().sql("""
                        select format('%I.%I', n.nspname, c.relname) as name,
                               case c.relkind
                                   when 'v' then 'view'
                                   when 'm' then 'matview'
                                   when 'f' then 'foreign'
                                   else case when c.relispartition then 'partition' else 'table' end
                                   end as kind,
                               c.relrowsecurity as rls,
                               c.relforcerowsecurity as forced,
                               exists (select 1 from pg_attribute a
                                       where a.attrelid = c.oid and a.attname = 'tenant_id' and a.attnum > 0
                                         and not a.attisdropped) as has_tenant_id,
                               exists (select 1 from pg_attribute a
                                       where a.attrelid = c.oid and a.attname = 'entity_id' and a.attnum > 0
                                         and not a.attisdropped) as has_entity_id,
                               exists (select 1 from pg_policy p
                                       where p.polrelid = c.oid and p.polname = 'tenant_isolation' and p.polpermissive
                                         and p.polcmd = '*' and 0::oid = any (p.polroles)
                                         and pg_get_expr(p.polqual, p.polrelid) like '%app.tenant_id%'
                                         and pg_get_expr(p.polwithcheck, p.polrelid) like '%app.tenant_id%')
                                   as tenant_policy,
                               exists (select 1 from pg_policy p
                                       where p.polrelid = c.oid and p.polname = 'entity_scope' and not p.polpermissive
                                         and p.polcmd = '*' and 0::oid = any (p.polroles)
                                         and pg_get_expr(p.polqual, p.polrelid) like '%platform_entity_scope()%'
                                         and pg_get_expr(p.polwithcheck, p.polrelid) like '%platform_entity_scope()%')
                                   as entity_policy,
                               array(select p.polname::text from pg_policy p
                                     where p.polrelid = c.oid and p.polpermissive and p.polname <> 'tenant_isolation'
                                     order by 1) as other_permissive,
                               exists (select 1 from unnest(c.reloptions) o
                                       where lower(o) in ('security_invoker=true', 'security_invoker=on',
                                                          'security_invoker=1', 'security_invoker=yes'))
                                   as security_invoker
                        from pg_class c
                        join pg_namespace n on n.oid = c.relnamespace
                        where c.relkind in ('r', 'p', 'v', 'm', 'f')
                          and n.nspname not in ('pg_catalog', 'information_schema')
                          and n.nspname not like 'pg\\_%'
                          and has_table_privilege('mizan_app', c.oid, 'SELECT')
                        order by 1
                        """)
                .query((rs, n) -> new Relation(rs.getString("name"), rs.getString("kind"), rs.getBoolean("rls"),
                        rs.getBoolean("forced"), rs.getBoolean("has_tenant_id"), rs.getBoolean("has_entity_id"),
                        rs.getBoolean("tenant_policy"), rs.getBoolean("entity_policy"),
                        List.of((String[]) rs.getArray("other_permissive").getArray()),
                        rs.getBoolean("security_invoker")))
                .list();
    }

    private List<UUID> ids(String sql) {
        return jdbc.sql(sql).param("a", userA).param("b", userB).query(UUID.class).list();
    }

    private UUID insertUserAsApp(UUID tenantId) {
        UUID id = Ids.newId();
        jdbc.sql("""
                        insert into app_user (id, tenant_id, persona_key, display_name, title, email, app)
                        values (:id, :tenantId, :persona, 'Intruder', 'Tester', 'x@test.example', 'backoffice')
                        """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("persona", "p-" + id)
                .update();
        return id;
    }

    private static void insertAuditEvent(UUID tenantId, String subjectId) {
        owner().sql("""
                        insert into audit_event (id, tenant_id, actor_kind, action, subject_type, subject_id, summary)
                        values (:id, :tenantId, 'SYSTEM', 'test.seeded', 'test', :subjectId, 'seeded')
                        """)
                .param("id", Ids.newId())
                .param("tenantId", tenantId)
                .param("subjectId", subjectId)
                .update();
    }

    static String sqlState(Throwable failure) {
        return TestTenants.sqlState(failure);
    }
}
