package app.mizan.platform.tenancy;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.inPortal;
import static app.mizan.platform.tenancy.TestTenants.inScope;
import static app.mizan.platform.tenancy.TestTenants.inTenant;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static app.mizan.platform.tenancy.TestTenants.withoutTenant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.payables.PayablesFixture;
import app.mizan.platform.ids.Ids;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The principal kind (ADR-013, SPEC 2.3): the entity policy and the portal fence for staff, system, portal and
 * missing-principal sessions, on a tenant- and entity-scoped table with a party and a user column that the test creates
 * as the owner (the first real portal-readable tables arrive in R2a). Every session is bound through the platform's
 * helpers, so the test also proves what the tenant-aware transaction manager writes at transaction begin.
 */
@PlatformDataTest
class PrincipalIsolationIT {

    private static final String SCHEMA = "principal_it";
    private static final String TABLE = SCHEMA + ".portal_document";

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    PlatformTransactionManager transactionManager;

    TransactionTemplate transactions;
    UUID tenant;
    UUID otherTenant;
    UUID e1;
    UUID e2;
    UUID partyA = Ids.newId();
    UUID partyB = Ids.newId();
    UUID userA = Ids.newId();

    @BeforeEach
    void setUp() {
        transactions = new TransactionTemplate(transactionManager);
        tenant = createTenant("REAL");
        otherTenant = createTenant("REAL");
        e1 = createEntity(tenant, "P01");
        e2 = createEntity(tenant, "P02");
        UUID otherEntity = createEntity(otherTenant, "P01");

        JdbcClient owner = owner();
        owner.sql("drop schema if exists " + SCHEMA + " cascade").update();
        owner.sql("create schema " + SCHEMA).update();
        owner.sql("grant usage on schema " + SCHEMA + " to mizan_app").update();
        owner.sql("""
                create table principal_it.portal_document (
                    id        uuid primary key,
                    tenant_id uuid not null references tenant (id) on delete cascade,
                    entity_id uuid not null references legal_entity (id),
                    party_id  uuid null,
                    user_id   uuid null,
                    title     text not null
                )
                """).update();
        owner.sql("grant select, insert, update, delete on " + TABLE + " to mizan_app").update();
        owner.sql("select platform_enable_rls(:t)").param("t", TABLE).query().singleValue();
        owner.sql("select platform_enable_entity_rls(:t)").param("t", TABLE).query().singleValue();
        owner.sql("select platform_enable_portal_fence(:t, 'party_id', 'user_id')").param("t", TABLE)
                .query().singleValue();

        insert(tenant, e1, partyA, null, "A in P01");
        insert(tenant, e2, partyA, null, "A in P02");
        insert(tenant, e1, partyB, null, "B in P01");
        insert(tenant, e2, partyB, null, "B in P02");
        insert(tenant, e1, null, userA, "user A's own in P01");
        insert(otherTenant, otherEntity, partyA, userA, "another tenant's row, same party and user ids");
    }

    @AfterEach
    void tearDown() {
        // The drop locks the referenced tables; a purge of another live context can hold them in the other order
        for (int attempt = 1; ; attempt++) {
            try {
                owner().sql("drop schema if exists " + SCHEMA + " cascade").update();
                break;
            } catch (org.springframework.dao.PessimisticLockingFailureException e) {
                if (attempt == 5) {
                    throw e;
                }
            }
        }
        owner().sql("delete from platform_portal_table where schema_name = :s").param("s", SCHEMA).update();
    }

    @Test
    void staffSeesItsTenantsRowsInItsEntityScope() {
        assertThat(titles(() -> inScope(transactions, tenant, PrincipalKind.STAFF, List.of(e1), s -> read())))
                .containsExactly("A in P01", "B in P01", "user A's own in P01");
        assertThat(titles(() -> inScope(transactions, tenant, PrincipalKind.STAFF, List.of(e1, e2), s -> read())))
                .hasSize(5);
    }

    @Test
    void systemSeesEveryEntityOfItsTenant() {
        assertThat(titles(() -> asSystem(transactions, tenant, s -> read()))).hasSize(5);
        assertThat(titles(() -> asSystem(transactions, otherTenant, s -> read())))
                .containsExactly("another tenant's row, same party and user ids");
    }

    @Test
    void aPortalSessionSeesOnlyItsOwnPartysOrUsersRows() {
        assertThat(titles(() -> inPortal(transactions, tenant, List.of(e1, e2), partyA, null, s -> read())))
                .containsExactly("A in P01", "A in P02");
        assertThat(titles(() -> inPortal(transactions, tenant, List.of(e1), partyB, null, s -> read())))
                .as("the entity policy still applies").containsExactly("B in P01");
        assertThat(titles(() -> inPortal(transactions, tenant, List.of(e1, e2), null, userA, s -> read())))
                .containsExactly("user A's own in P01");
        assertThat(titles(() -> inPortal(transactions, tenant, List.of(e1, e2), partyB, userA, s -> read())))
                .containsExactly("B in P01", "B in P02", "user A's own in P01");
    }

    @Test
    void aPortalSessionWithoutItsPartySeesNothing() {
        assertThat(titles(() -> inScope(transactions, tenant, PrincipalKind.PORTAL, List.of(e1, e2), s -> read())))
                .isEmpty();
    }

    @Test
    void aSessionWithoutAPrincipalKindSeesNothing() {
        assertThat(titles(() -> inTenant(transactions, tenant, s -> read()))).isEmpty();
        assertThat(titles(() -> withoutTenant(transactions, s -> read()))).isEmpty();
    }

    @Test
    void aPortalSessionCannotWriteAnotherPartysRow() {
        assertThatThrownBy(() -> inPortal(transactions, tenant, List.of(e1), partyA, null,
                s -> insertAsApp(e1, partyB, "forged for B")))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        int moved = inPortal(transactions, tenant, List.of(e1), partyA, null, s -> jdbc
                .sql("update " + TABLE + " set title = 'hijacked' where party_id = :b").param("b", partyB).update());
        assertThat(moved).isZero();
        assertThatThrownBy(() -> inPortal(transactions, tenant, List.of(e1), partyA, null, s -> jdbc
                .sql("update " + TABLE + " set party_id = :b where party_id = :a")
                .param("a", partyA).param("b", partyB).update()))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));

        UUID own = inPortal(transactions, tenant, List.of(e1), partyA, null, s -> insertAsApp(e1, partyA, "mine"));
        assertThat(owner().sql("select party_id from " + TABLE + " where id = :id").param("id", own)
                .query(UUID.class).single()).isEqualTo(partyA);
    }

    /** PRODUCT 11 R2 exit: a supplier cannot read another supplier's bills (party RLS on payables.bill). */
    @Test
    void aSupplierCannotReadAnotherSuppliersBills() throws Exception {
        PayablesFixture f = new PayablesFixture(mvc, context);
        UUID other = f.addSupplier("NILE-PAPER");
        UUID mine = Ids.newId();
        UUID theirs = Ids.newId();
        f.createBill(mine);
        f.createBill(theirs, other);
        UUID t = f.sandbox.tenantId();
        List<UUID> entities = List.of(f.sandbox.entityId());
        String bills = "select id from payables.bill order by id";
        List<UUID> seenByMine = inPortal(transactions, t, entities, f.supplier, null,
                s -> jdbc.sql(bills).query(UUID.class).list());
        List<UUID> seenByOther = inPortal(transactions, t, entities, other, null,
                s -> jdbc.sql(bills).query(UUID.class).list());
        Long theirLines = inPortal(transactions, t, entities, f.supplier, null, s -> jdbc
                .sql("select count(*) from payables.bill_line where bill_id = :b").param("b", theirs)
                .query(Long.class).single());
        Integer hijacked = inPortal(transactions, t, entities, f.supplier, null, s -> jdbc
                .sql("update payables.bill set description = 'hijacked' where id = :b").param("b", theirs)
                .update());
        assertThat(seenByMine).containsExactly(mine);
        assertThat(seenByOther).containsExactly(theirs);
        assertThat(theirLines).isZero();
        assertThat(hijacked).isZero();
    }

    @Test
    void theTransactionCarriesThePortalSettingsOnlyForPortalSessions() {
        String portal = inPortal(transactions, tenant, List.of(e1), partyA, userA, s -> settings());
        String staff = inScope(transactions, tenant, PrincipalKind.STAFF, List.of(e1), s -> settings());
        String system = asSystem(transactions, tenant, s -> settings());

        assertThat(portal).isEqualTo("portal|" + partyA + "|" + userA + "|portal");
        assertThat(staff).isEqualTo("staff|||staff");
        assertThat(system).isEqualTo("system|||system");
    }

    @Test
    void everyRegisteredPortalTableHasTheFence() {
        assertThat(owner().sql("select count(*) from platform_portal_table where schema_name = :s")
                .param("s", SCHEMA).query(Long.class).single()).isOne();

        List<String> unfenced = owner().sql("""
                        select format('%I.%I', t.schema_name, t.table_name)
                        from platform_portal_table t
                        where t.mode = 'FENCE' -- REFERENCE tables (R2a V9_3) carry portal_ref_* policies instead
                          and not exists (select 1 from pg_policies p
                                          where p.schemaname = t.schema_name and p.tablename = t.table_name
                                            and p.policyname = 'portal_fence' and p.permissive = 'RESTRICTIVE'
                                            and p.cmd = 'ALL')
                        order by 1
                        """)
                .query(String.class).list();

        assertThat(unfenced).as("tables registered for the portal without the RESTRICTIVE portal_fence policy")
                .isEmpty();
    }

    @Test
    void theFenceIsOwnerOnlyAndNeedsTheTenantPolicyFirst() {
        owner().sql("create table " + SCHEMA + ".bare (id uuid primary key, party_id uuid)").update();
        assertThatThrownBy(() -> owner().sql("select platform_enable_portal_fence(:t, 'party_id', null)")
                .param("t", SCHEMA + ".bare").query().singleValue())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("55000"));
        assertThatThrownBy(() -> owner().sql("select platform_enable_portal_fence(:t, null, null)")
                .param("t", TABLE).query().singleValue())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("22023"));
        assertThatThrownBy(() -> owner().sql("select platform_enable_portal_fence(:t, 'title', null)")
                .param("t", TABLE).query().singleValue())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42804"));

        assertThatThrownBy(() -> jdbc.sql("select platform_enable_portal_fence(:t, 'party_id', null)")
                .param("t", TABLE).query().singleValue())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> jdbc.sql("select count(*) from platform_portal_table").query().singleValue())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    private List<String> read() {
        return jdbc.sql("select title from " + TABLE + " order by title").query(String.class).list();
    }

    private String settings() {
        return jdbc.sql("""
                        select current_setting('app.principal_kind', true) || '|'
                               || coalesce(current_setting('app.party_id', true), '') || '|'
                               || coalesce(current_setting('app.user_id', true), '') || '|'
                               || platform_principal_kind()
                        """)
                .query(String.class).single();
    }

    private UUID insertAsApp(UUID entityId, UUID partyId, String title) {
        UUID id = Ids.newId();
        jdbc.sql("insert into " + TABLE + " (id, tenant_id, entity_id, party_id, title) "
                        + "values (:id, :t, :e, :p, :title)")
                .param("id", id).param("t", tenant).param("e", entityId).param("p", partyId).param("title", title)
                .update();
        return id;
    }

    private static void insert(UUID tenantId, UUID entityId, UUID partyId, UUID userId, String title) {
        owner().sql("insert into " + TABLE + " (id, tenant_id, entity_id, party_id, user_id, title) "
                        + "values (:id, :t, :e, :p, :u, :title)")
                .param("id", Ids.newId()).param("t", tenantId).param("e", entityId).param("p", partyId)
                .param("u", userId).param("title", title)
                .update();
    }

    private static List<String> titles(java.util.function.Supplier<List<String>> read) {
        List<String> titles = read.get();
        return titles == null ? List.of() : titles;
    }
}
