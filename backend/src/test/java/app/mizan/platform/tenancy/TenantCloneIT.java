package app.mizan.platform.tenancy;

import static app.mizan.platform.tenancy.RowLevelSecurityIT.sqlState;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.inScope;
import static app.mizan.platform.tenancy.TestTenants.inTenant;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.ids.Ids;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Demo sandboxes: {@code platform_clone_tenant} copies a SEED tenant into a new SANDBOX tenant with remapped ids, step by
 * step in {@code tenant_clone_step} order, and {@code platform_delete_tenant} removes a sandbox with everything it owns.
 * Both are called as {@code mizan_cloner}, the sandbox pool worker's role (V6): the application role may not.
 */
@PlatformDataTest
class TenantCloneIT {

    /** Platform tables with a tenant_id, all of which a sandbox deletion must empty. */
    static final List<String> TENANT_TABLES = List.of("app_user", "role_grant", "audit_event", "work_item",
            "business_calendar", "legal_entity", "party", "approval_policy", "approval_request", "approval_decision",
            "idempotency_key", "connector", "webhook_inbox", "document");

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    /** The sandbox pool worker's role: the only one that may clone and delete tenants (V6). */
    private final JdbcClient cloner = TestcontainersConfiguration.clonerJdbc();

    UUID seed;
    UUID entity;
    UUID calendar;
    UUID system;
    UUID ownerUser;
    UUID clerkUser;
    UUID ownerGrant;
    UUID clerkGrant;
    UUID emptyGrant;
    UUID party;
    UUID policy;
    UUID request;
    UUID decision;
    UUID connector;
    UUID inbox;
    UUID document;
    UUID entityEvent;
    byte[] sha;

    @BeforeEach
    void createSeed() {
        seed = createTenant("Test seed", "SEED", "{\"currency\": \"EGP\"}");
        owner().sql("update tenant set ai_enabled = true, as_of_date = date '2026-12-03' where id = :t")
                .param("t", seed).update();
        entity = createEntity(seed, "EG01");
        calendar = owner().sql("select calendar_id from legal_entity where id = :id").param("id", entity)
                .query(UUID.class).single();
        system = createUser(seed, "system", "Mizan platform");
        ownerUser = createUser(seed, "owner", "Omar Owner");
        clerkUser = createUser(seed, "clerk", "Cleo Clerk");
        ownerGrant = grant(ownerUser, "owner", null);
        clerkGrant = grant(clerkUser, "accountant", "array[cast(:entity as uuid)]");
        emptyGrant = grant(clerkUser, "analyst", "cast('{}' as uuid[])");

        party = Ids.newId();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar, user_id, manager_user_id)
                        values (:id, :t, 'SUPPLIER', 'DELTA', 'Delta', 'دلتا', :user, :manager)
                        """)
                .param("id", party).param("t", seed).param("user", clerkUser).param("manager", ownerUser).update();
        policy = Ids.newId();
        owner().sql("""
                        insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from,
                                                     state, rules, proposed_by, approved_by)
                        values (:id, :t, :e, 'WRITE_OFF', 1, date '2026-11-01', 'ACTIVE',
                                '{"levels": [{"level": 1, "permission": "writeoffs:approve"}]}', :clerk, :owner)
                        """)
                .param("id", policy).param("t", seed).param("e", entity).param("clerk", clerkUser)
                .param("owner", ownerUser).update();
        request = Ids.newId();
        owner().sql("""
                        insert into approval_request (id, tenant_id, entity_id, subject_type, subject_id, maker_id,
                                                      amount_minor, currency, policy_id, policy_version,
                                                      required_levels, current_level, state, summary)
                        values (:id, :t, :e, 'WRITE_OFF', :subject, :maker, 125050, 'EGP', :policy, 1, 2, 1, 'PENDING',
                                'Write off AWB 123')
                        """)
                .param("id", request).param("t", seed).param("e", entity).param("subject", party)
                .param("maker", clerkUser).param("policy", policy).update();
        decision = Ids.newId();
        owner().sql("""
                        insert into approval_decision (id, tenant_id, entity_id, request_id, level, decided_by, decision)
                        values (:id, :t, :e, :r, 1, :owner, 'APPROVE')
                        """)
                .param("id", decision).param("t", seed).param("e", entity).param("r", request)
                .param("owner", ownerUser).update();
        connector = Ids.newId();
        owner().sql("""
                        insert into connector (id, tenant_id, kind, code, name)
                        values (:id, :t, 'SHOPIFY_MOCK', 'SHOP', 'Shop (mock)')
                        """)
                .param("id", connector).param("t", seed).update();
        inbox = Ids.newId();
        owner().sql("""
                        insert into webhook_inbox (id, tenant_id, connector_id, provider_event_id, topic, signature_ok,
                                                   payload)
                        values (:id, :t, :c, 'evt-1', 'orders/create', true, '{"id": 1}')
                        """)
                .param("id", inbox).param("t", seed).param("c", connector).update();
        byte[] content = ("evidence " + seed).getBytes(StandardCharsets.UTF_8);
        sha = sha256(content);
        owner().sql("insert into document_blob (sha256, bytes, size_bytes) values (:sha, :bytes, :size)")
                .param("sha", sha).param("bytes", content).param("size", content.length).update();
        document = Ids.newId();
        owner().sql("""
                        insert into document (id, tenant_id, entity_id, kind, subject_type, subject_id, subject_key,
                                              file_name, content_type, size_bytes, sha256, created_by)
                        values (:id, :t, :e, 'EVIDENCE_CSV', 'party', :subject, 'evidence:DELTA', 'evidence.csv',
                                'text/csv', :size, :sha, :owner)
                        """)
                .param("id", document).param("t", seed).param("e", entity).param("subject", party)
                .param("size", content.length).param("sha", sha).param("owner", ownerUser).update();
        entityEvent = Ids.newId();
        owner().sql("""
                        insert into audit_event (id, tenant_id, entity_id, actor_user_id, actor_kind, actor_role, action,
                                                 subject_type, subject_id, summary)
                        values (:id, :t, :e, :owner, 'HUMAN', 'owner', 'party.created', 'party', :subject, 'Created')
                        """)
                .param("id", entityEvent).param("t", seed).param("e", entity).param("owner", ownerUser)
                .param("subject", party.toString()).update();
        owner().sql("""
                        insert into audit_event (id, tenant_id, actor_kind, action, subject_type, subject_id, summary)
                        values (:id, :t, 'SYSTEM', 'tenant.seeded', 'tenant', :subject, 'Seeded'),
                               (:id2, :t, 'SYSTEM', 'note.added', 'note', 'N-1', 'Not a uuid')
                        """)
                .param("id", Ids.newId()).param("id2", Ids.newId()).param("t", seed).param("subject", seed.toString())
                .update();
        owner().sql("""
                        insert into idempotency_key (tenant_id, scope, key, fingerprint) values (:t, 'POST /x', 'k1', 'f')
                        """)
                .param("t", seed).update();
        owner().sql("insert into work_item (id, tenant_id, type, payload, status) values (:id, :t, 'test.noop', '{}', 'READY')")
                .param("id", Ids.newId()).param("t", seed).update();
    }

    @Test
    void theRegistryRunsThePlatformStepsInDependencyOrder() {
        List<Object> steps = owner().sql("""
                        select ordinal, clone_fn from tenant_clone_step where module = 'platform' order by ordinal
                        """)
                .query((rs, n) -> tuple(rs.getInt("ordinal"), rs.getString("clone_fn"))).list().stream()
                .map(Object.class::cast).toList();

        assertThat(steps).containsExactly(
                tuple(0, "clone_platform_app_user"),
                tuple(100, "clone_platform_business_calendar"),
                tuple(110, "clone_platform_legal_entity"),
                tuple(120, "clone_platform_party"),
                tuple(130, "clone_platform_approval_policy"),
                tuple(140, "clone_platform_approval_request"),
                tuple(150, "clone_platform_approval_decision"),
                tuple(160, "clone_platform_role_grant"),
                tuple(170, "clone_platform_connector"),
                tuple(180, "clone_platform_webhook_inbox"),
                tuple(190, "clone_platform_document"),
                tuple(195, "clone_platform_party_bank_account"),
                tuple(900, "clone_platform_audit_event"));
        assertThat(owner().sql("select count(*) from tenant_clone_step where ordinal >= 1000 and module = 'platform'")
                .query(Long.class).single()).as("platform ordinals stay below 1000").isZero();
    }

    @Test
    void cloningCopiesTheSeedIntoANewSandboxWithRemappedIds() {
        UUID sandbox = Ids.newId();

        cloneAsCloner(seed, sandbox, "Sandbox of a visitor");

        Map<String, Object> tenant = owner().sql("""
                        select name, kind, seed_tenant_id, as_of_date::text as as_of_date, ai_enabled, primary_entity_id,
                               pool_state, settings::text as settings
                        from tenant where id = :id
                        """)
                .param("id", sandbox).query().singleRow();
        assertThat(tenant).containsEntry("name", "Sandbox of a visitor")
                .containsEntry("kind", "SANDBOX")
                .containsEntry("seed_tenant_id", seed)
                .containsEntry("as_of_date", "2026-12-03")
                .containsEntry("ai_enabled", true)
                .containsEntry("primary_entity_id", Ids.remap(entity, sandbox));
        assertThat(tenant.get("pool_state")).isNull();
        assertThat(tenant.get("settings").toString()).contains("\"currency\": \"EGP\"");

        assertThat(owner().sql("select id, persona_key, display_name from app_user where tenant_id = :t").param("t", sandbox)
                .query((rs, n) -> tuple(rs.getObject("id", UUID.class), rs.getString("persona_key"),
                        rs.getString("display_name"))).list())
                .containsExactlyInAnyOrder(tuple(Ids.remap(system, sandbox), "system", "Mizan platform"),
                        tuple(Ids.remap(ownerUser, sandbox), "owner", "Omar Owner"),
                        tuple(Ids.remap(clerkUser, sandbox), "clerk", "Cleo Clerk"));
        // creation times are copied, so a sandbox lists its users in the seed's order
        assertThat(userCreationTimes(sandbox)).isEqualTo(userCreationTimes(seed));

        assertThat(owner().sql("select id, calendar_id, code from legal_entity where tenant_id = :t").param("t", sandbox)
                .query((rs, n) -> tuple(rs.getObject("id", UUID.class), rs.getObject("calendar_id", UUID.class),
                        rs.getString("code"))).list())
                .containsExactly(tuple(Ids.remap(entity, sandbox), Ids.remap(calendar, sandbox), "EG01"));
        assertThat(owner().sql("select id from business_calendar where tenant_id = :t").param("t", sandbox)
                .query(UUID.class).list()).containsExactly(Ids.remap(calendar, sandbox));
        assertThat(owner().sql("select id, user_id, manager_user_id from party where tenant_id = :t").param("t", sandbox)
                .query((rs, n) -> tuple(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                        rs.getObject("manager_user_id", UUID.class))).list())
                .containsExactly(tuple(Ids.remap(party, sandbox), Ids.remap(clerkUser, sandbox),
                        Ids.remap(ownerUser, sandbox)));

        Map<UUID, List<UUID>> grants = new HashMap<>();
        owner().sql("select id, entity_ids from role_grant where tenant_id = :t").param("t", sandbox)
                .query(rs -> {
                    grants.put(rs.getObject("id", UUID.class), uuids(rs.getArray("entity_ids")));
                });
        assertThat(grants).containsOnlyKeys(Ids.remap(ownerGrant, sandbox), Ids.remap(clerkGrant, sandbox),
                Ids.remap(emptyGrant, sandbox));
        assertThat(grants.get(Ids.remap(ownerGrant, sandbox))).as("null = every entity, kept null").isNull();
        assertThat(grants.get(Ids.remap(clerkGrant, sandbox))).containsExactly(Ids.remap(entity, sandbox));
        assertThat(grants.get(Ids.remap(emptyGrant, sandbox))).as("no entity stays no entity").isEmpty();
        assertThat(owner().sql("select granted_by from role_grant where id = :id")
                .param("id", Ids.remap(ownerGrant, sandbox)).query(UUID.class).single())
                .isEqualTo(Ids.remap(system, sandbox));

        Map<String, Object> clonedRequest = owner().sql("""
                        select entity_id, subject_id, maker_id, policy_id, state, current_level, amount_minor
                        from approval_request where id = :id
                        """)
                .param("id", Ids.remap(request, sandbox)).query().singleRow();
        assertThat(clonedRequest).containsEntry("entity_id", Ids.remap(entity, sandbox))
                .containsEntry("subject_id", Ids.remap(party, sandbox))
                .containsEntry("maker_id", Ids.remap(clerkUser, sandbox))
                .containsEntry("policy_id", Ids.remap(policy, sandbox))
                .containsEntry("state", "PENDING")
                .containsEntry("current_level", 1)
                .containsEntry("amount_minor", 125050L);
        assertThat(owner().sql("select entity_id, request_id, decided_by from approval_decision where id = :id")
                .param("id", Ids.remap(decision, sandbox)).query().singleRow())
                .containsEntry("entity_id", Ids.remap(entity, sandbox))
                .containsEntry("request_id", Ids.remap(request, sandbox))
                .containsEntry("decided_by", Ids.remap(ownerUser, sandbox));
        assertThat(owner().sql("select entity_id, proposed_by, approved_by from approval_policy where id = :id")
                .param("id", Ids.remap(policy, sandbox)).query().singleRow())
                .containsEntry("entity_id", Ids.remap(entity, sandbox))
                .containsEntry("proposed_by", Ids.remap(clerkUser, sandbox))
                .containsEntry("approved_by", Ids.remap(ownerUser, sandbox));

        assertThat(owner().sql("select connector_id from webhook_inbox where id = :id")
                .param("id", Ids.remap(inbox, sandbox)).query(UUID.class).single())
                .isEqualTo(Ids.remap(connector, sandbox));
        Map<String, Object> clonedDocument = owner().sql("""
                        select entity_id, subject_id, subject_key, sha256, created_by from document where id = :id
                        """)
                .param("id", Ids.remap(document, sandbox)).query().singleRow();
        assertThat(clonedDocument).containsEntry("entity_id", Ids.remap(entity, sandbox))
                .containsEntry("subject_id", Ids.remap(party, sandbox))
                .containsEntry("subject_key", "evidence:DELTA")
                .containsEntry("created_by", Ids.remap(ownerUser, sandbox));
        assertThat((byte[]) clonedDocument.get("sha256")).as("the blob is shared, not copied").isEqualTo(sha);
        assertThat(owner().sql("select count(*) from document_blob where sha256 = :sha").param("sha", sha)
                .query(Long.class).single()).isEqualTo(1);

        assertThat(owner().sql("""
                        select entity_id, actor_user_id, subject_id from audit_event where id = :id
                        """).param("id", Ids.remap(entityEvent, sandbox)).query().singleRow())
                .containsEntry("entity_id", Ids.remap(entity, sandbox))
                .containsEntry("actor_user_id", Ids.remap(ownerUser, sandbox))
                .containsEntry("subject_id", Ids.remap(party, sandbox).toString());
        assertThat(owner().sql("select subject_id from audit_event where tenant_id = :t and action = 'tenant.seeded'")
                .param("t", sandbox).query(String.class).single()).isEqualTo(sandbox.toString());
        assertThat(owner().sql("select subject_id from audit_event where tenant_id = :t and action = 'note.added'")
                .param("t", sandbox).query(String.class).single()).isEqualTo("N-1");

        // working state is not cloned: idempotency keys and queued work belong to the seed's own past
        assertThat(count("idempotency_key", sandbox)).isZero();
        assertThat(count("work_item", sandbox)).isZero();

        // the seed itself is untouched
        assertThat(count("app_user", seed)).isEqualTo(3);
        assertThat(count("role_grant", seed)).isEqualTo(3);
    }

    @Test
    void theSandboxIsVisibleToItsTenantAndEntityScopeOnly() {
        UUID sandbox = Ids.newId();
        cloneAsCloner(seed, sandbox, "Visible sandbox");
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        UUID sandboxEntity = Ids.remap(entity, sandbox);

        List<String> personas = inTenant(transactions, sandbox, status -> jdbc
                .sql("select persona_key from app_user order by persona_key").query(String.class).list());
        List<UUID> grantTenants = inTenant(transactions, sandbox, status -> jdbc
                .sql("select distinct tenant_id from role_grant").query(UUID.class).list());
        long requestsWithoutScope = inTenant(transactions, sandbox, status -> jdbc
                .sql("select count(*) from approval_request").query(Long.class).single());
        List<UUID> requestsInScope = inScope(transactions, sandbox, PrincipalKind.STAFF, List.of(sandboxEntity),
                status -> jdbc.sql("select id from approval_request").query(UUID.class).list());
        long seedRequestsInScope = inScope(transactions, sandbox, PrincipalKind.STAFF, List.of(entity),
                status -> jdbc.sql("select count(*) from approval_request").query(Long.class).single());

        assertThat(personas).containsExactly("clerk", "owner", "system");
        assertThat(grantTenants).containsExactly(sandbox);
        assertThat(requestsWithoutScope).as("no entity scope bound").isZero();
        assertThat(requestsInScope).containsExactly(Ids.remap(request, sandbox));
        assertThat(seedRequestsInScope).as("the seed's entity is no entity of the sandbox").isZero();
    }

    @Test
    void sqlRemapIdMatchesTheJavaTwin() {
        UUID target = Ids.newId();
        for (UUID old : List.of(entity, ownerUser, Ids.newId(), UUID.randomUUID())) {
            UUID fromSql = jdbc.sql("select remap_id(:old, :target)").param("old", old).param("target", target)
                    .query(UUID.class).single();
            assertThat(fromSql).isEqualTo(Ids.remap(old, target));
        }
        assertThat(jdbc.sql("select remap_id(null, :target)").param("target", target).query(UUID.class).optional())
                .as("null stays null").isEmpty();
    }

    @Test
    void twoSandboxesOfTheSameSeedDoNotCollide() {
        UUID first = Ids.newId();
        UUID second = Ids.newId();

        cloneAsCloner(seed, first, "First");
        cloneAsCloner(seed, second, "Second");

        List<UUID> requestIds = owner().sql("select id from approval_request where tenant_id in (:a, :b)")
                .param("a", first).param("b", second).query(UUID.class).list();
        assertThat(requestIds).hasSize(2).doesNotHaveDuplicates();
        List<UUID> entityIds = owner().sql("select id from legal_entity where tenant_id in (:a, :b)")
                .param("a", first).param("b", second).query(UUID.class).list();
        assertThat(entityIds).hasSize(2).doesNotHaveDuplicates();
    }

    @Test
    void onlySeedTenantsCanBeCloned() {
        UUID sandbox = Ids.newId();
        cloneAsCloner(seed, sandbox, "A sandbox");
        UUID real = createTenant("REAL");

        assertThatThrownBy(() -> cloneAsCloner(sandbox, Ids.newId(), "Copy of someone's sandbox"))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> cloneAsCloner(real, Ids.newId(), "Copy of a customer"))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> cloneAsCloner(Ids.newId(), Ids.newId(), "No such seed"))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("P0002"));
        assertThatThrownBy(() -> cloneAsCloner(seed, Ids.newId(), " "))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("22004"));
        assertThatThrownBy(() -> cloneAsCloner(seed, sandbox, "Same id again"))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23505"));
    }

    @Test
    void deletingASandboxRemovesEverythingItOwns() {
        UUID sandbox = Ids.newId();
        cloneAsCloner(seed, sandbox, "Short-lived sandbox");
        owner().sql("insert into work_item (id, tenant_id, type, payload, status) values (:id, :t, 'test.noop', '{}', 'READY')")
                .param("id", Ids.newId()).param("t", sandbox).update();
        owner().sql("insert into idempotency_key (tenant_id, scope, key, fingerprint) values (:t, 'POST /x', 'k1', 'f')")
                .param("t", sandbox).update();

        cloner.sql("select platform_delete_tenant(:t)").param("t", sandbox).query().singleValue();

        assertThat(owner().sql("select count(*) from tenant where id = :t").param("t", sandbox)
                .query(Long.class).single()).isZero();
        for (String table : TENANT_TABLES) {
            assertThat(count(table, sandbox)).as(table).isZero();
        }
        assertThat(count("role_grant", seed)).isEqualTo(3);
        assertThat(owner().sql("select count(*) from document_blob where sha256 = :sha").param("sha", sha)
                .query(Long.class).single()).as("blobs are shared and outlive a sandbox").isEqualTo(1);
    }

    @Test
    void onlySandboxesCanBeDeletedAndMissingOnesAreIgnored() {
        UUID real = createTenant("REAL");

        assertThatThrownBy(() -> cloner.sql("select platform_delete_tenant(:t)").param("t", seed).query().singleValue())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> cloner.sql("select platform_delete_tenant(:t)").param("t", real).query().singleValue())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        cloner.sql("select platform_delete_tenant(:t)").param("t", Ids.newId()).query().singleValue();

        assertThat(owner().sql("select count(*) from tenant where id in (:a, :b)").param("a", seed).param("b", real)
                .query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void moduleCloneStepsRunInRegistryOrderAfterThePlatformSteps() {
        // Registered inside an owner transaction that is rolled back, so other tests never see this step.
        SingleConnectionDataSource ownerConnection = singleOwnerConnection();
        try {
            JdbcClient ownerTx = JdbcClient.create(ownerConnection);
            TransactionTemplate rollbackOnly = new TransactionTemplate(new DataSourceTransactionManager(ownerConnection));
            UUID sandbox = Ids.newId();

            List<String> calls = rollbackOnly.execute(status -> {
                status.setRollbackOnly();
                ownerTx.sql("create temporary table clone_calls (n serial, fn text) on commit drop").update();
                ownerTx.sql("""
                                create function test_clone_late(seed uuid, target uuid) returns void language plpgsql as $$
                                begin
                                    insert into clone_calls (fn)
                                    values ('late:' || (select count(*) from role_grant where tenant_id = target));
                                end $$
                                """).update();
                ownerTx.sql("""
                                create function test_clone_early(seed uuid, target uuid) returns void language plpgsql as $$
                                begin
                                    insert into clone_calls (fn)
                                    values ('early:' || (select count(*) from legal_entity where tenant_id = target));
                                end $$
                                """).update();
                ownerTx.sql("insert into tenant_clone_step (module, ordinal, clone_fn) values ('test_late', 9001, 'test_clone_late')")
                        .update();
                ownerTx.sql("insert into tenant_clone_step (module, ordinal, clone_fn) values ('test_early', 9000, 'test_clone_early')")
                        .update();

                ownerTx.sql("select platform_clone_tenant(:seed, :target, 'With module steps')")
                        .param("seed", seed).param("target", sandbox).query().singleValue();
                return ownerTx.sql("select fn from clone_calls order by n").query(String.class).list();
            });

            // the platform steps (ordinals below 1000) ran before both, so entities and grants were already there
            assertThat(calls).containsExactly("early:1", "late:3");
        } finally {
            ownerConnection.destroy();
        }
        assertThat(owner().sql("select count(*) from tenant_clone_step where module like 'test_%'")
                .query(Long.class).single()).isZero();
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    private void cloneAsCloner(UUID seedId, UUID target, String name) {
        cloner.sql("select platform_clone_tenant(:seed, :target, :name)")
                .param("seed", seedId).param("target", target).param("name", name)
                .query().singleValue();
    }

    /** A grant by the system user; {@code entitiesSql} is an SQL expression ({@code :entity} = the seed entity). */
    private UUID grant(UUID userId, String role, String entitiesSql) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into role_grant (id, tenant_id, user_id, role, entity_ids, valid_from, granted_by, state)
                        values (:id, :t, :user, :role, %s, date '2026-01-01', :system, 'ACTIVE')
                        """.formatted(entitiesSql == null ? "null" : entitiesSql))
                .param("id", id).param("t", seed).param("user", userId).param("role", role)
                .param("system", system).param("entity", entity)
                .update();
        return id;
    }

    private static long count(String table, UUID tenantId) {
        return owner().sql("select count(*) from " + table + " where tenant_id = :t").param("t", tenantId)
                .query(Long.class).single();
    }

    private static List<UUID> uuids(Array array) throws SQLException {
        return array == null ? null : Arrays.asList((UUID[]) array.getArray());
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code persona@created_at} of every user of the tenant, by persona. */
    private static List<String> userCreationTimes(UUID tenantId) {
        return owner().sql("select persona_key || '@' || created_at::text from app_user where tenant_id = :t order by persona_key")
                .param("t", tenantId).query(String.class).list();
    }

    private static SingleConnectionDataSource singleOwnerConnection() {
        var postgres = TestcontainersConfiguration.postgres();
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(postgres.getJdbcUrl(),
                postgres.getUsername(), postgres.getPassword(), true);
        dataSource.setAutoCommit(true);
        return dataSource;
    }
}
