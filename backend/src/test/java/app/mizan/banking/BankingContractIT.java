package app.mizan.banking;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.TestTenants;
import io.swagger.v3.oas.annotations.Operation;
import java.lang.reflect.Method;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * The banking contract (docs/spec/banking.md): V60 migrates, the SQL contract of SPEC 4.4 exists with its columns,
 * every banking table is under forced row level security (tenant and entity policies) with the grants the design
 * allows, the database guards replay the R1 tour's transitions and refuse the illegal ones, the clone steps copy a
 * seed's banking rows with remapped ids, and the REST surface of SPEC 5.6 is mapped and protected.
 */
@PlatformDataTest
class BankingContractIT {

    static final List<String> TABLES = List.of("money_account", "bank_rule", "match_group", "bank_line", "match_item");

    /** SPEC 4.4 columns of each banking view (beyond tenant_id and entity_id). */
    static final Map<String, List<String>> SPEC_VIEW_COLUMNS = Map.of(
            "v_money_account", List.of("id", "code", "kind", "name", "bank_name", "currency", "iban_last4",
                    "ledger_account_id", "opening_balance_minor", "opening_date"),
            "v_bank_line", List.of("id", "money_account_id", "statement_id", "statement_line_id", "value_date",
                    "booking_date", "amount_minor", "currency", "narration", "narration_normalized", "reference",
                    "state", "category", "match_group_id"),
            "v_match_group", List.of("id", "state", "actor_kind", "strategy", "rule_version", "ambiguous",
                    "proposed_by", "approved_by", "proposed_at", "approved_at", "amount_minor", "difference_minor"),
            "v_match_item", List.of("match_group_id", "side", "bank_line_id", "open_item_key", "amount_minor"));

    /** The REST surface: SPEC 5.6's endpoints plus claiming a specific proposal, with their permissions. */
    static final Map<String, String> ENDPOINTS = Map.ofEntries(
            Map.entry("GET /api/money-accounts", "banking:read"),
            Map.entry("GET /api/bank-lines", "banking:read"),
            Map.entry("GET /api/bank-lines/{id}/candidates", "banking:read"),
            Map.entry("POST /api/match-groups", "matches:propose"),
            Map.entry("GET /api/match-groups/{id}", "banking:read"),
            Map.entry("POST /api/match-groups/claim-next", "matches:approve"),
            Map.entry("POST /api/match-groups/{id}/claim", "matches:approve"),
            Map.entry("POST /api/match-groups/{id}/release", "matches:approve"),
            Map.entry("POST /api/match-groups/{id}/reverse", "matches:approve"),
            Map.entry("GET /api/bank-rules", "banking:read"),
            Map.entry("POST /api/bank-rules", "bankrules:manage"),
            Map.entry("POST /api/bank-rules/{id}/activate", "bankrules:manage"),
            Map.entry("GET /api/reconciliation-statement", "banking:read"),
            // R2a contracts phase (docs/spec/r2a.md 6.6 K3, K4)
            Map.entry("PUT /api/money-accounts/{id}", "moneyaccounts:manage"),
            Map.entry("POST /api/bank-lines/{id}/coding", "banklines:code"));

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    MockMvc mvc;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping handlerMapping;

    TransactionTemplate transactions;

    UUID seed;
    UUID entity;
    UUID systemUser;
    UUID analyst;
    UUID financeManager;
    UUID bank;

    @BeforeEach
    void createSeed() {
        transactions = new TransactionTemplate(transactionManager);
        seed = createTenant("Banking seed", "SEED", "{}");
        entity = createEntity(seed, "EG01");
        systemUser = createUser(seed, "system", "Mizan platform");
        analyst = createUser(seed, "analyst", "Amir Analyst");
        financeManager = createUser(seed, "finance_manager", "Tarek Finance");
        bank = Ids.newId();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar)
                        values (:id, :t, 'BANK', 'PCB', 'Pyramid Commercial Bank', 'بنك الهرم التجاري')
                        """)
                .param("id", bank).param("t", seed).update();
    }

    // --- schema ---------------------------------------------------------------------------------------------------------

    @Test
    void flywayAppliedTheBankingMigration() {
        assertThat(owner().sql("""
                        select count(*) from flyway_schema_history
                        where version = '60' and success and script = 'V60__banking.sql'
                        """).query(Long.class).single()).isEqualTo(1);
        assertThat(owner().sql("""
                        select table_name from information_schema.tables
                        where table_schema = 'banking' and table_type = 'BASE TABLE' order by 1
                        """).query(String.class).list())
                .containsExactlyInAnyOrderElementsOf(TABLES);
    }

    @Test
    void theViewsOfTheSqlContractHaveTheSpecColumns() {
        SPEC_VIEW_COLUMNS.forEach((view, specColumns) -> {
            List<String> columns = owner().sql("""
                            select column_name from information_schema.columns
                            where table_schema = 'banking' and table_name = :view order by ordinal_position
                            """)
                    .param("view", view).query(String.class).list();
            assertThat(columns).as(view).containsAll(specColumns).contains("tenant_id", "entity_id");
        });
        assertThat(owner().sql("""
                        select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname = 'banking' and c.relkind = 'v'
                          and not exists (select 1 from unnest(c.reloptions) o where o = 'security_invoker=true')
                        """).query(String.class).list())
                .as("banking views without security_invoker").isEmpty();
        assertThat(owner().sql("""
                        select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname = 'banking' and c.relkind = 'v' and c.relname = 'v_money_account_position'
                        """).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void everyBankingTableForcesRowLevelSecurityWithTenantAndEntityPolicies() {
        for (String table : TABLES) {
            Map<String, Object> rls = owner().sql("""
                            select c.relrowsecurity as rls, c.relforcerowsecurity as forced,
                                   exists (select 1 from pg_policy p where p.polrelid = c.oid
                                           and p.polname = 'tenant_isolation' and p.polpermissive) as tenant_policy,
                                   exists (select 1 from pg_policy p where p.polrelid = c.oid
                                           and p.polname = 'entity_scope' and not p.polpermissive
                                           and pg_get_expr(p.polqual, p.polrelid) like '%platform_entity_scope()%')
                                       as entity_policy,
                                   (select count(*) from pg_policy p where p.polrelid = c.oid) as policies,
                                   (select a.attnotnull from pg_attribute a
                                    where a.attrelid = c.oid and a.attname = 'entity_id') as entity_not_null
                            from pg_class c join pg_namespace n on n.oid = c.relnamespace
                            where n.nspname = 'banking' and c.relname = :table
                            """)
                    .param("table", table).query().singleRow();
            assertThat(rls).as(table)
                    .containsEntry("rls", true)
                    .containsEntry("forced", true)
                    .containsEntry("tenant_policy", true)
                    .containsEntry("entity_policy", true)
                    .containsEntry("policies", 3L) // tenant_isolation, entity_scope, portal_deny (R2a V9_3)
                    .containsEntry("entity_not_null", true);
        }
    }

    @Test
    void theApplicationRoleGetsOnlyTheWritesTheDesignAllows() {
        Map<String, String> privileges = new TreeMap<>();
        owner().sql("""
                        select c.relname,
                               concat_ws(',',
                                   case when has_table_privilege('mizan_app', c.oid, 'SELECT') then 'SELECT' end,
                                   case when has_table_privilege('mizan_app', c.oid, 'INSERT') then 'INSERT' end,
                                   case when has_table_privilege('mizan_app', c.oid, 'UPDATE') then 'UPDATE' end,
                                   case when has_table_privilege('mizan_app', c.oid, 'DELETE') then 'DELETE' end,
                                   case when has_table_privilege('mizan_app', c.oid, 'TRUNCATE') then 'TRUNCATE' end)
                                   as privileges
                        from pg_class c join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname = 'banking' and c.relkind in ('r', 'v')
                        """)
                .query(rs -> {
                    privileges.put(rs.getString("relname"), rs.getString("privileges"));
                });

        assertThat(privileges).containsEntry("money_account", "SELECT,INSERT,UPDATE")
                .containsEntry("bank_rule", "SELECT,INSERT,UPDATE")
                .containsEntry("match_group", "SELECT,INSERT,UPDATE")
                .containsEntry("bank_line", "SELECT,INSERT,UPDATE")
                .containsEntry("match_item", "SELECT,INSERT")
                .containsEntry("v_money_account", "SELECT")
                .containsEntry("v_bank_line", "SELECT")
                .containsEntry("v_match_group", "SELECT")
                .containsEntry("v_match_item", "SELECT")
                .containsEntry("v_money_account_position", "SELECT");
    }

    @Test
    void theCloneStepsAreRegisteredInTheBankingRangeInDependencyOrder() {
        List<String> steps = owner().sql("""
                        select ordinal || ' ' || clone_fn from tenant_clone_step where module = 'banking' order by ordinal
                        """).query(String.class).list();

        assertThat(steps).containsExactly("6000 clone_banking_money_account", "6100 clone_banking_bank_rule",
                "6200 clone_banking_match_group", "6300 clone_banking_bank_line", "6400 clone_banking_match_item");
    }

    // --- the R1 tour through the database guards -----------------------------------------------------------------------

    @Test
    void theTourTransitionsReplayThroughTheDatabaseGuards() {
        Tour tour = replayTour(seed);

        assertThat(lineStates(seed)).containsEntry("UNMATCHED", 0L)
                .containsEntry("PROPOSED", 2L)
                .containsEntry("MATCHED", 4L)
                .containsEntry("CATEGORIZED", 4L);
        assertThat(groupStates(seed)).containsEntry("APPROVED", 4L)
                .containsEntry("PROPOSED", 2L)
                .containsEntry("REVERSED", 1L);
        Map<String, Object> manual = owner().sql("""
                        select state, actor_kind, strategy, proposed_by, approved_by, claimed_by
                        from banking.match_group where id = :id
                        """).param("id", tour.manualGroup).query().singleRow();
        assertThat(manual).containsEntry("state", "APPROVED").containsEntry("actor_kind", "HUMAN")
                .containsEntry("strategy", "MANUAL").containsEntry("proposed_by", analyst)
                .containsEntry("approved_by", financeManager);
        assertThat(manual.get("claimed_by")).as("the lease ends with the decision").isNull();
        assertThat(owner().sql("select count(*) from banking.v_bank_line where match_group_id = :g")
                .param("g", tour.reversedGroup).query(Long.class).single()).as("a reversed group holds no line").isZero();

        Map<String, Object> position = owner().sql("""
                        select unmatched_count, proposed_count, matched_count, categorized_count
                        from banking.v_money_account_position where money_account_id = :id
                        """).param("id", tour.account).query().singleRow();
        assertThat(position).containsEntry("unmatched_count", 0L).containsEntry("proposed_count", 2L)
                .containsEntry("matched_count", 4L).containsEntry("categorized_count", 4L);
    }

    @Test
    void theDatabaseRefusesWhatTheStateMachinesForbid() {
        Tour tour = replayTour(seed);

        // the checker is never the proposer
        Throwable selfApproval = catchThrowable(() -> system(() -> jdbc.sql("""
                        update banking.match_group
                        set state = 'APPROVED', approved_by = :analyst, approved_at = now(), claimed_by = null,
                            claim_expires_at = null
                        where id = :id
                        """).param("analyst", analyst).param("id", tour.pendingGroup).update()));
        assertThat(sqlState(selfApproval)).isEqualTo("23514");
        assertThat(constraintOf(selfApproval)).isEqualTo("match_group_no_self_approval");

        // a reversed group stays reversed
        Throwable reapprove = catchThrowable(() -> system(() -> jdbc.sql("""
                        update banking.match_group set state = 'APPROVED' where id = :id
                        """).param("id", tour.reversedGroup).update()));
        assertThat(sqlState(reapprove)).isEqualTo("23514");
        assertThat(constraintOf(reapprove)).isEqualTo("match_group_transition_check");

        // what was proposed never changes
        Throwable rewrite = catchThrowable(() -> system(() -> jdbc.sql("""
                        update banking.match_group set note = 'edited' where id = :id
                        """).param("id", tour.manualGroup).update()));
        assertThat(sqlState(rewrite)).isEqualTo("MZ008");

        // a categorized line is final, and a statement snapshot never changes
        Throwable uncategorize = catchThrowable(() -> system(() -> jdbc.sql("""
                        update banking.bank_line set state = 'UNMATCHED', category = null, category_reference = null,
                            bank_rule_id = null, bank_rule_version = null, categorized_at = null
                        where id = :id
                        """).param("id", tour.lines.get(1)).update()));
        assertThat(sqlState(uncategorize)).isEqualTo("MZ008");
        Throwable editAmount = catchThrowable(() -> system(() -> jdbc.sql("""
                        update banking.bank_line set amount_minor = amount_minor + 1 where id = :id
                        """).param("id", tour.lines.get(7)).update()));
        assertThat(sqlState(editAmount)).isEqualTo("MZ008");

        // match items are append-only for the application
        Throwable editItem = catchThrowable(() -> system(() -> jdbc.sql("""
                        update banking.match_item set amount_minor = 1 where match_group_id = :g
                        """).param("g", tour.manualGroup).update()));
        assertThat(sqlState(editItem)).isEqualTo("42501");

        // a group must balance at commit: lines = allocations + difference
        UUID orphanLine = Ids.newId();
        Throwable unbalanced = catchThrowable(() -> system(() -> {
            insertLine(orphanLine, tour.account, tour.statement, 11, LocalDate.of(2026, 11, 30), 100_00,
                    "تحويل وارد", null);
            UUID group = insertGroup(tour.account, "HUMAN", "MANUAL", null, false, 100_00, 90_00, analyst,
                    LocalDate.of(2026, 11, 30));
            insertBankItem(group, orphanLine, 100_00);
            insertOpenItem(group, "REMIT:NILE:NE-20261101", 80_00);
            assignLine(orphanLine, group, "PROPOSED");
            return null;
        }));
        assertThat(sqlState(unbalanced)).isEqualTo("23514");
        assertThat(constraintOf(unbalanced)).isEqualTo("match_group_balance_check");

        // a line cannot skip the review
        UUID fresh = Ids.newId();
        system(() -> {
            insertLine(fresh, tour.account, tour.statement, 12, LocalDate.of(2026, 11, 30), 77_00, "تحويل وارد", null);
            return null;
        });
        Throwable skip = catchThrowable(() -> system(() -> jdbc.sql("""
                        update banking.bank_line set state = 'MATCHED', match_group_id = :g where id = :id
                        """).param("g", tour.manualGroup).param("id", fresh).update()));
        assertThat(sqlState(skip)).isEqualTo("23514");
        assertThat(constraintOf(skip)).isEqualTo("bank_line_transition_check");
    }

    // --- sandbox cloning ------------------------------------------------------------------------------------------------

    @Test
    void cloningASeedCopiesEveryBankingRowWithRemappedIdsAndNoLeases() {
        Tour tour = replayTour(seed);
        UUID sandbox = Ids.newId();

        owner().sql("select platform_clone_tenant(:seed, :target, 'Banking sandbox')")
                .param("seed", seed).param("target", sandbox).query().singleRow();

        assertThat(rowCounts(sandbox)).isEqualTo(rowCounts(seed));
        assertThat(rowCounts(seed)).containsEntry("money_account", 1L).containsEntry("bank_rule", 4L)
                .containsEntry("match_group", 7L).containsEntry("bank_line", 10L).containsEntry("match_item", 16L);

        Map<String, Object> group = owner().sql("""
                        select entity_id, money_account_id, proposed_by, claimed_by, claim_expires_at, state
                        from banking.match_group where id = :id
                        """).param("id", Ids.remap(tour.pendingGroup, sandbox)).query().singleRow();
        assertThat(group).containsEntry("entity_id", Ids.remap(entity, sandbox))
                .containsEntry("money_account_id", Ids.remap(tour.account, sandbox))
                .containsEntry("proposed_by", Ids.remap(analyst, sandbox))
                .containsEntry("state", "PROPOSED");
        assertThat(group.get("claimed_by")).as("a sandbox starts without review leases").isNull();
        assertThat(group.get("claim_expires_at")).isNull();
        assertThat(owner().sql("select count(*) from banking.match_group where tenant_id = :t and claimed_by is not null")
                .param("t", seed).query(Long.class).single()).as("the seed's lease is untouched").isEqualTo(1);

        assertThat(owner().sql("select match_group_id from banking.bank_line where id = :id")
                .param("id", Ids.remap(tour.lines.get(8), sandbox)).query(UUID.class).single())
                .isEqualTo(Ids.remap(tour.manualGroup, sandbox));
        assertThat(owner().sql("""
                        select count(*) from banking.match_item i
                        join banking.bank_line l on l.id = i.bank_line_id
                        where i.tenant_id = :t and l.tenant_id = :t
                        """).param("t", sandbox).query(Long.class).single()).as("one line item per group").isEqualTo(7);

        owner().sql("select platform_delete_tenant(:t)").param("t", sandbox).query().singleRow();
        assertThat(rowCounts(sandbox).values()).as("deleting the sandbox removes its banking rows").containsOnly(0L);
        assertThat(rowCounts(seed).get("bank_line")).isEqualTo(10L);
    }

    @Test
    void cloningTheSeedTenantKeepsItsBankingRowCounts() {
        UUID sandbox = Ids.newId();

        owner().sql("select platform_clone_tenant(:seed, :target, 'Banking seed clone')")
                .param("seed", TestTenants.SEED_TENANT).param("target", sandbox).query().singleRow();
        try {
            assertThat(rowCounts(sandbox)).isEqualTo(rowCounts(TestTenants.SEED_TENANT));
        } finally {
            owner().sql("select platform_delete_tenant(:t)").param("t", sandbox).query().singleRow();
        }
    }

    // --- REST surface ---------------------------------------------------------------------------------------------------

    @Test
    void theRestSurfaceIsMappedWithItsPermissionsAndSummaries() {
        Map<String, String> mapped = new TreeMap<>();
        handlerMapping.getHandlerMethods().forEach((RequestMappingInfo info, HandlerMethod handler) -> {
            if (!handler.getBeanType().getPackageName().equals("app.mizan.banking.web")) {
                return;
            }
            Method method = handler.getMethod();
            PreAuthorize preAuthorize = method.getAnnotation(PreAuthorize.class);
            Operation operation = method.getAnnotation(Operation.class);
            assertThat(operation).as(method.toString()).isNotNull();
            assertThat(operation.summary()).as(method.toString()).isNotBlank();
            for (var httpMethod : info.getMethodsCondition().getMethods()) {
                for (String path : info.getPatternValues()) {
                    mapped.put(httpMethod.name() + " " + path, preAuthorize == null ? null : preAuthorize.value());
                }
            }
        });

        Map<String, String> expected = new TreeMap<>();
        ENDPOINTS.forEach((endpoint, permission) -> expected.put(endpoint, "hasAuthority('" + permission + "')"));
        assertThat(mapped).isEqualTo(expected);
    }

    @Test
    void theOpenApiDocumentDescribesTheBankingEndpoints() throws Exception {
        var result = mvc.perform(get("/api/openapi")).andExpect(status().isOk());
        for (String endpoint : ENDPOINTS.keySet()) {
            String method = endpoint.substring(0, endpoint.indexOf(' ')).toLowerCase();
            String path = endpoint.substring(endpoint.indexOf(' ') + 1);
            result.andExpect(jsonPath("$.paths['" + path + "']." + method).exists())
                    .andExpect(jsonPath("$.paths['" + path + "']." + method + ".tags[0]").value("Banking"));
        }
    }

    @Test
    void everyEndpointRefusesASessionWithoutItsPermission() throws Exception {
        UUID user = createUser(seed, "auditor", "Aya Auditor");
        for (MockHttpServletRequestBuilder request : contractRequests()) {
            mvc.perform(request.with(session(seed, user, List.of(entity), "audit:read")).with(xsrf()))
                    .andExpect(status().isForbidden());
        }
    }

    // --- fixtures -------------------------------------------------------------------------------------------------------

    /** Ids of the replayed tour. */
    record Tour(UUID account, UUID statement, List<UUID> lines, UUID manualGroup, UUID pendingGroup,
            UUID reversedGroup) {
    }

    /**
     * The PCB statement of the R1 tour (docs/spec/generator.md 7.4) replayed as the build phase will write it, through
     * the application role in a system scope: process-statement creates ten UNMATCHED lines, ACTIVE rules categorize
     * four, the engine auto-approves four matches (exact reference, subset-sum, exact reference, amount and date) and
     * leaves one ambiguous proposal, the analyst proposes the leftover, the finance manager claims and approves it, the
     * amount-and-date match is reversed and its line proposed again by the analyst and claimed by the finance manager.
     */
    private Tour replayTour(UUID tenant) {
        UUID account = Ids.newId();
        UUID statement = Ids.newId();
        List<UUID> lines = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            lines.add(Ids.newId());
        }
        UUID chargesRule = Ids.newId();
        UUID transferRule = Ids.newId();
        UUID sorRule = Ids.newId();

        // configuration: the account and three ACTIVE rules (and a DRAFT second version of the charges rule)
        system(() -> {
            jdbc.sql("""
                            insert into banking.money_account (id, tenant_id, entity_id, code, kind, name, bank_party_id,
                                bank_name, currency, iban_last4, account_ref, ledger_account_id, opening_balance_minor,
                                opening_date)
                            values (:id, :t, :e, 'PCB-EGP', 'BANK', 'PCB current account', :bank,
                                'Pyramid Commercial Bank', 'EGP', '5601', '1002-3344-5566-01', :ledger, 38002509,
                                date '2026-10-31')
                            """)
                    .param("id", account).param("t", tenant).param("e", entity).param("bank", bank)
                    .param("ledger", Ids.newId()).update();
            insertRule(chargesRule, "BANK-CHARGES", 1, "ACTIVE", "OUT", "array['عموله', 'مصاريف']", null,
                    "BANK_CHARGES", null);
            insertRule(Ids.newId(), "BANK-CHARGES", 2, "DRAFT", "OUT", "array['عموله', 'مصاريف', 'رسوم']", null,
                    "BANK_CHARGES", null);
            insertRule(transferRule, "OWN-TRANSFER", 1, "ACTIVE", "ANY", "cast('{}' as text[])", "XFER-",
                    "OWN_TRANSFER", "XFER-");
            insertRule(sorRule, "RENT", 1, "ACTIVE", "OUT", "array['ايجار']", null, "SYSTEM_OF_RECORD", null);
            return null;
        });

        // banking.process-statement: the snapshot of the ten statement lines
        system(() -> {
            insertLine(lines.get(0), account, statement, 1, LocalDate.of(2026, 11, 2), 81_171_43,
                    "تحويل وارد من سويفت كورير - تسوية SWF-2026-09", null);
            insertLine(lines.get(1), account, statement, 2, LocalDate.of(2026, 11, 3), -45_000_00,
                    "خصم إيجار مخزن العبور عن شهر نوفمبر 2026", null);
            insertLine(lines.get(2), account, statement, 3, LocalDate.of(2026, 11, 12), -150_000_00,
                    "تحويل إلى حساب الشركة لدى بنك دلتا ترست XFER-20261112", "XFER-20261112");
            insertLine(lines.get(3), account, statement, 4, LocalDate.of(2026, 11, 12), -25_00,
                    "عمولة تحويل XFER-20261112", null);
            insertLine(lines.get(4), account, statement, 5, LocalDate.of(2026, 11, 16), 36_109_76,
                    "حوالة واردة - نايل إكسبريس للشحن", null);
            insertLine(lines.get(5), account, statement, 6, LocalDate.of(2026, 11, 19), 76_191_05,
                    "تحويل وارد من سويفت كورير - تسوية SWF-2026-10", null);
            insertLine(lines.get(6), account, statement, 7, LocalDate.of(2026, 11, 24), 28_309_38,
                    "حوالة واردة - نايل إكسبريس للشحن", null);
            insertLine(lines.get(7), account, statement, 8, LocalDate.of(2026, 11, 29), 39_465_50,
                    "حوالة واردة - نايل إكسبريس للشحن", null);
            insertLine(lines.get(8), account, statement, 9, LocalDate.of(2026, 11, 30), 5_325_24,
                    "حواله وارده - نيل اكسبرس للشحن", null);
            insertLine(lines.get(9), account, statement, 10, LocalDate.of(2026, 11, 30), -150_00,
                    "مصاريف إدارة حساب عن شهر نوفمبر 2026", null);
            jdbc.sql("""
                            update banking.money_account
                            set last_statement_id = :s, last_statement_end_date = date '2026-11-30',
                                last_closing_balance_minor = 45142245, version = version + 1
                            where id = :id
                            """).param("s", statement).param("id", account).update();
            return null;
        });

        // ACTIVE bank rules categorize: UNMATCHED -> CATEGORIZED
        system(() -> {
            categorize(lines.get(1), sorRule, "SYSTEM_OF_RECORD", null);
            categorize(lines.get(2), transferRule, "OWN_TRANSFER", "XFER-20261112");
            categorize(lines.get(3), chargesRule, "BANK_CHARGES", null);
            categorize(lines.get(9), chargesRule, "BANK_CHARGES", null);
            return null;
        });

        // banking.auto-match: four RULE matches auto-approved under the ceiling, one ambiguous proposal
        UUID[] autoGroups = new UUID[4];
        system(() -> {
            autoGroups[0] = ruleMatch(account, lines.get(0), 81_171_43, LocalDate.of(2026, 11, 2), "EXACT_REFERENCE",
                    Map.of("REMIT:SWIFT:SWF-2026-09", 81_171_43L));
            autoGroups[1] = ruleMatch(account, lines.get(4), 36_109_76, LocalDate.of(2026, 11, 16), "SUBSET_SUM",
                    orderedMap("REMIT:NILE:NE-20261104", 10_100_69L, "REMIT:NILE:NE-20261108", 18_526_98L,
                            "REMIT:NILE:NE-20261111", 7_482_09L));
            autoGroups[2] = ruleMatch(account, lines.get(5), 76_191_05, LocalDate.of(2026, 11, 19), "EXACT_REFERENCE",
                    Map.of("REMIT:SWIFT:SWF-2026-10", 76_191_05L));
            autoGroups[3] = ruleMatch(account, lines.get(7), 39_465_50, LocalDate.of(2026, 11, 29), "AMOUNT_DATE",
                    Map.of("REMIT:NILE:NE-20261122", 39_465_50L));
            for (UUID group : autoGroups) {
                approve(group, null);
            }
            UUID ambiguous = insertGroup(account, "RULE", "AMOUNT_DATE", "match-engine/1", true, 28_309_38,
                    28_309_38, null, LocalDate.of(2026, 11, 24));
            insertBankItem(ambiguous, lines.get(6), 28_309_38);
            insertOpenItem(ambiguous, "REMIT:NILE:NE-20261115", 28_309_38);
            assignLine(lines.get(6), ambiguous, "PROPOSED");
            return null;
        });

        // the analyst proposes the leftover (line 9) by hand; the finance manager claims and approves it
        UUID manual = system(() -> {
            UUID group = insertGroup(account, "HUMAN", "MANUAL", null, false, 5_325_24, 5_325_24, analyst,
                    LocalDate.of(2026, 11, 30));
            insertBankItem(group, lines.get(8), 5_325_24);
            insertOpenItem(group, "REMIT:NILE:NE-20261101", 5_325_24);
            assignLine(lines.get(8), group, "PROPOSED");
            return group;
        });
        system(() -> claim(manual, financeManager));
        system(() -> {
            approve(manual, financeManager);
            return null;
        });

        // reversal: the amount-and-date match goes back, its line returns to UNMATCHED
        system(() -> {
            jdbc.sql("""
                            update banking.match_group
                            set state = 'REVERSED', reversed_by = :fm, reversed_at = now(),
                                reversal_reason = 'Paid NE-20261122 twice', version = version + 1
                            where id = :id
                            """).param("fm", financeManager).param("id", autoGroups[3]).update();
            jdbc.sql("""
                            update banking.bank_line set state = 'UNMATCHED', match_group_id = null, version = version + 1
                            where id = :id
                            """).param("id", lines.get(7)).update();
            return null;
        });

        // the analyst proposes it again; the finance manager holds the review lease
        UUID pending = system(() -> {
            UUID group = insertGroup(account, "HUMAN", "MANUAL", null, false, 39_465_50, 39_465_50, analyst,
                    LocalDate.of(2026, 11, 29));
            insertBankItem(group, lines.get(7), 39_465_50);
            insertOpenItem(group, "REMIT:NILE:NE-20261122", 39_465_50);
            assignLine(lines.get(7), group, "PROPOSED");
            return group;
        });
        system(() -> claim(pending, financeManager));

        return new Tour(account, statement, lines, manual, pending, autoGroups[3]);
    }

    private UUID ruleMatch(UUID account, UUID line, long amount, LocalDate valueDate, String strategy,
            Map<String, Long> allocations) {
        UUID group = insertGroup(account, "RULE", strategy, "match-engine/1", false, amount, amount, null, valueDate);
        insertBankItem(group, line, amount);
        allocations.forEach((key, allocation) -> insertOpenItem(group, key, allocation));
        assignLine(line, group, "PROPOSED");
        return group;
    }

    private void insertRule(UUID id, String code, int ruleVersion, String state, String direction, String tokens,
            String referencePrefix, String category, String transferPrefix) {
        boolean active = !state.equals("DRAFT");
        jdbc.sql("""
                        insert into banking.bank_rule (id, tenant_id, entity_id, code, rule_version, name, state, priority,
                            direction, narration_any, reference_prefix, category, transfer_reference_prefix,
                            created_by, activated_by, activated_at)
                        values (:id, :t, :e, :code, :ruleVersion, :code, :state, 100, :direction, %s, :referencePrefix,
                            :category, :transferPrefix, :fm, :activatedBy, :activatedAt)
                        """.formatted(tokens))
                .param("id", id).param("t", seed).param("e", entity).param("code", code)
                .param("ruleVersion", ruleVersion).param("state", state).param("direction", direction)
                .param("referencePrefix", referencePrefix).param("category", category)
                .param("transferPrefix", transferPrefix).param("fm", financeManager)
                .param("activatedBy", active ? financeManager : null)
                .param("activatedAt", active ? Timestamp.from(Instant.now()) : null)
                .update();
    }

    private void insertLine(UUID id, UUID account, UUID statement, int lineNo, LocalDate date, long amount,
            String narration, String reference) {
        jdbc.sql("""
                        insert into banking.bank_line (id, tenant_id, entity_id, money_account_id, statement_id,
                            statement_line_id, line_no, booking_date, value_date, amount_minor, currency, narration,
                            narration_normalized, reference, reference_normalized)
                        values (:id, :t, :e, :account, :statement, :statementLine, :lineNo, :date, :date, :amount, 'EGP',
                            :narration, :narration, :reference, :reference)
                        """)
                .param("id", id).param("t", seed).param("e", entity).param("account", account)
                .param("statement", statement).param("statementLine", Ids.newId()).param("lineNo", lineNo)
                .param("date", date).param("amount", amount).param("narration", narration)
                .param("reference", reference).update();
    }

    private void categorize(UUID line, UUID rule, String category, String reference) {
        jdbc.sql("""
                        update banking.bank_line l
                        set state = 'CATEGORIZED', category = :category, category_reference = :reference,
                            bank_rule_id = r.id, bank_rule_version = r.rule_version, categorized_at = now(),
                            version = l.version + 1
                        from banking.bank_rule r
                        where l.id = :line and r.id = :rule
                        """)
                .param("category", category).param("reference", reference).param("line", line).param("rule", rule)
                .update();
    }

    private UUID insertGroup(UUID account, String actor, String strategy, String ruleVersion, boolean ambiguous,
            long amount, long allocated, UUID proposedBy, LocalDate valueDate) {
        UUID id = Ids.newId();
        jdbc.sql("""
                        insert into banking.match_group (id, tenant_id, entity_id, money_account_id, actor_kind, strategy,
                            rule_version, ambiguous, alternatives, currency, amount_minor, allocated_minor,
                            difference_minor, difference_account_key, tolerance_minor, value_date, signature,
                            proposed_by)
                        values (:id, :t, :e, :account, :actor, :strategy, :ruleVersion, :ambiguous,
                            cast(:alternatives as jsonb), 'EGP', :amount, :allocated, :amount - :allocated,
                            case when :amount - :allocated < 0 then 'BANK_CHARGES'
                                 when :amount - :allocated > 0 then 'SUSPENSE' end,
                            100, :valueDate, encode(sha256(convert_to(cast(:id as text), 'UTF8')), 'hex'), :proposedBy)
                        """)
                .param("id", id).param("t", seed).param("e", entity).param("account", account)
                .param("actor", actor).param("strategy", strategy).param("ruleVersion", ruleVersion)
                .param("ambiguous", ambiguous)
                .param("alternatives", ambiguous
                        ? "[{\"openItems\": [{\"accountKey\": \"REMITTANCE_IN_TRANSIT\", "
                                + "\"openItemKey\": \"REMIT:NILE:NE-20261118\", \"amountMinor\": " + allocated
                                + "}], \"differenceMinor\": 0}]"
                        : "[]")
                .param("amount", amount).param("allocated", allocated).param("valueDate", valueDate)
                .param("proposedBy", proposedBy).update();
        return id;
    }

    private void insertBankItem(UUID group, UUID line, long amount) {
        jdbc.sql("""
                        insert into banking.match_item (id, tenant_id, entity_id, match_group_id, side, bank_line_id,
                            amount_minor)
                        values (:id, :t, :e, :g, 'BANK_LINE', :line, :amount)
                        """)
                .param("id", Ids.newId()).param("t", seed).param("e", entity).param("g", group).param("line", line)
                .param("amount", amount).update();
    }

    private void insertOpenItem(UUID group, String key, long amount) {
        jdbc.sql("""
                        insert into banking.match_item (id, tenant_id, entity_id, match_group_id, side, open_item_key,
                            account_key, amount_minor)
                        values (:id, :t, :e, :g, 'OPEN_ITEM', :key, 'REMITTANCE_IN_TRANSIT', :amount)
                        """)
                .param("id", Ids.newId()).param("t", seed).param("e", entity).param("g", group).param("key", key)
                .param("amount", amount).update();
    }

    private void assignLine(UUID line, UUID group, String state) {
        jdbc.sql("""
                        update banking.bank_line set state = :state, match_group_id = :g, version = version + 1
                        where id = :id
                        """).param("state", state).param("g", group).param("id", line).update();
    }

    private Object claim(UUID group, UUID checker) {
        return jdbc.sql("""
                        update banking.match_group
                        set claimed_by = :checker, claim_expires_at = now() + interval '10 minutes', version = version + 1
                        where id = :id and state = 'PROPOSED' and not ambiguous
                          and (proposed_by is null or proposed_by <> :checker)
                        returning id
                        """).param("checker", checker).param("id", group).query(UUID.class).single();
    }

    /** PROPOSED -> APPROVED (approvedBy null = auto-approved RULE proposal); its lines PROPOSED -> MATCHED. */
    private void approve(UUID group, UUID approvedBy) {
        jdbc.sql("""
                        update banking.match_group
                        set state = 'APPROVED', approved_by = :by, approved_at = now(), claimed_by = null,
                            claim_expires_at = null, version = version + 1
                        where id = :id
                        """).param("by", approvedBy).param("id", group).update();
        jdbc.sql("""
                        update banking.bank_line set state = 'MATCHED', version = version + 1
                        where match_group_id = :id and state = 'PROPOSED'
                        """).param("id", group).update();
    }

    private <T> T system(java.util.function.Supplier<T> work) {
        return asSystem(transactions, seed, status -> work.get());
    }

    private static Map<String, Long> orderedMap(Object... keysAndValues) {
        Map<String, Long> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], (Long) keysAndValues[i + 1]);
        }
        return map;
    }

    private static Map<String, Long> lineStates(UUID tenant) {
        Map<String, Long> states = new TreeMap<>(Map.of("UNMATCHED", 0L, "PROPOSED", 0L, "MATCHED", 0L,
                "RECONCILED", 0L, "CATEGORIZED", 0L));
        owner().sql("select state, count(*) as n from banking.bank_line where tenant_id = :t group by state")
                .param("t", tenant).query(rs -> {
                    states.put(rs.getString("state"), rs.getLong("n"));
                });
        return states;
    }

    private static Map<String, Long> groupStates(UUID tenant) {
        Map<String, Long> states = new TreeMap<>();
        owner().sql("select state, count(*) as n from banking.match_group where tenant_id = :t group by state")
                .param("t", tenant).query(rs -> {
                    states.put(rs.getString("state"), rs.getLong("n"));
                });
        return states;
    }

    private static Map<String, Long> rowCounts(UUID tenant) {
        Map<String, Long> counts = new TreeMap<>();
        for (String table : TABLES) {
            counts.put(table, owner().sql("select count(*) from banking." + table + " where tenant_id = :t")
                    .param("t", tenant).query(Long.class).single());
        }
        return counts;
    }

    /** The constraint a database error names (CHECK violations and the guards' RAISE ... CONSTRAINT), else null. */
    private static String constraintOf(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof PSQLException psql && psql.getServerErrorMessage() != null) {
                return psql.getServerErrorMessage().getConstraint();
            }
        }
        return null;
    }

    /** One valid request per endpoint (headers and bodies pass validation, so only authorization decides). */
    private static List<MockHttpServletRequestBuilder> contractRequests() {
        String id = UUID.randomUUID().toString();
        return List.of(
                get("/api/money-accounts"),
                get("/api/bank-lines"),
                get("/api/bank-lines/" + id + "/candidates"),
                post("/api/match-groups").contentType(MediaType.APPLICATION_JSON).content("""
                        {"bankLineIds": ["%s"], "allocations": [{"accountKey": "REMITTANCE_IN_TRANSIT",
                         "openItemKey": "REMIT:NILE:NE-20261101", "amountMinor": 532524}], "note": "NE-20261101"}
                        """.formatted(id)),
                get("/api/match-groups/" + id),
                post("/api/match-groups/claim-next"),
                post("/api/match-groups/" + id + "/claim").header("If-Match", "\"0\""),
                post("/api/match-groups/" + id + "/release").header("If-Match", "\"1\""),
                post("/api/match-groups/" + id + "/reverse").header("If-Match", "\"2\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"Matched to the wrong item\"}"),
                get("/api/bank-rules"),
                post("/api/bank-rules").contentType(MediaType.APPLICATION_JSON).content("""
                        {"code": "BANK-CHARGES", "name": "Bank charges", "priority": 10, "direction": "OUT",
                         "narrationAny": ["عموله"], "category": "BANK_CHARGES"}
                        """),
                post("/api/bank-rules/" + id + "/activate").header("If-Match", "\"0\""),
                get("/api/reconciliation-statement").param("moneyAccountId", id).param("asOf", "2026-11-30"));
    }
}
