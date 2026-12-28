package app.mizan.ledger;

import static app.mizan.platform.tenancy.TestTenants.SEED_TENANT;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.sql.ResultSetMetaData;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Contract of lane A's schemas (ledger, posting, tax): Flyway migrated them, the SPEC 4.4 views exist with their
 * columns, every table is protected by FORCE RLS and its policies, the application role has exactly the writes it needs,
 * and the clone steps copy every table into a sandbox with remapped ids (docs/spec/ledger.md 12).
 */
@PlatformDataTest
class LedgerContractIT {

    /** Lane A's tables, in clone order, with whether they are entity-owned. */
    static final Map<String, Boolean> TABLES = tables();

    private static Map<String, Boolean> tables() {
        Map<String, Boolean> tables = new LinkedHashMap<>();
        tables.put("ledger.account", true);
        tables.put("ledger.fiscal_period", true);
        tables.put("ledger.fx_rate", false);
        tables.put("ledger.business_event", true);
        tables.put("ledger.journal", true);
        tables.put("ledger.posting", true);
        tables.put("ledger.open_item", true);
        tables.put("ledger.period_balance", true);
        tables.put("posting.posting_ruleset", true);
        tables.put("tax.tax_code", false);
        return tables;
    }

    /** SPEC 4.4 columns per view (beyond tenant_id/entity_id), in order. */
    static final Map<String, List<String>> SPEC_VIEWS = Map.of(
            "ledger.v_account", List.of("id", "code", "system_key", "name_en", "name_ar", "type", "normal_side",
                    "is_control", "parent_id", "is_postable"),
            "ledger.v_fiscal_period", List.of("id", "code", "kind", "start_date", "end_date", "status"),
            "ledger.v_journal", List.of("id", "number", "document_date", "period_id", "period_code", "late",
                    "source_module", "source_type", "source_id", "business_event_id", "generation",
                    "reverses_journal_id", "reversed_by_journal_id", "description", "created_at"),
            "ledger.v_posting", List.of("id", "journal_id", "line_no", "account_id", "account_code", "txn_currency",
                    "txn_amount_minor", "functional_amount_minor", "open_item_key", "document_date", "period_id"),
            "ledger.v_open_item", List.of("id", "account_id", "account_code", "account_system_key", "item_key",
                    "key_prefix", "side", "balance_minor", "original_minor", "currency", "party_id", "opened_on",
                    "last_movement_on", "closed_on"),
            "ledger.v_business_event", List.of("id", "event_type", "event_key", "document_date", "source_module",
                    "source_type", "source_id", "status", "attempts", "last_error", "journal_id", "created_at"));

    @Autowired
    JdbcClient jdbc;

    @Test
    void flywayMigratedTheLaneRange() {
        List<String> versions = owner().sql("""
                        select version from flyway_schema_history
                        where success and version is not null
                          and version::text in ('10', '11', '12', '20', '25')
                        order by installed_rank
                        """)
                .query(String.class).list();
        assertThat(versions).containsExactly("10", "11", "12", "20", "25");
    }

    /** Fix M6: a cut-over starts a month and the OPENING period ends the day before, so no period overlaps OPENING. */
    @Test
    void aCutOverStartsAMonthAndTheOpeningPeriodEndsTheDayBefore() {
        UUID entity = createEntity(createTenant("REAL"), "CO01");
        String update = "update legal_entity set cut_over_date = :cut, opening_period_end = :end where id = :id";
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> owner().sql(update)
                        .param("cut", LocalDate.of(2026, 11, 15)).param("end", LocalDate.of(2026, 11, 14))
                        .param("id", entity).update())
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                .hasMessageContaining("legal_entity_cut_over_month_start_check");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> owner().sql(update)
                        .param("cut", LocalDate.of(2026, 11, 1)).param("end", LocalDate.of(2026, 10, 15))
                        .param("id", entity).update())
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(owner().sql(update).param("cut", LocalDate.of(2026, 11, 1)).param("end", LocalDate.of(2026, 10, 31))
                .param("id", entity).update()).isEqualTo(1);
    }

    @Test
    void theSpecViewsExposeTheirColumnsInOrder() {
        SPEC_VIEWS.forEach((view, columns) -> {
            List<String> actual = columnsOf(view);
            assertThat(actual).as(view).startsWith("tenant_id", "entity_id");
            assertThat(actual).as(view).containsSubsequence(columns);
        });
        assertThat(columnsOf("ledger.v_fx_rate")).startsWith("tenant_id", "id", "base_currency", "quote_currency",
                "rate_date", "kind", "rate", "source");
        assertThat(columnsOf("posting.v_posting_ruleset")).startsWith("tenant_id", "entity_id", "id", "code",
                "version_no");
        assertThat(columnsOf("tax.v_tax_code")).startsWith("tenant_id", "id", "country_pack", "code", "name_en",
                "name_ar", "rate_bp", "kind", "effective_from", "effective_to", "source", "last_verified");
    }

    @Test
    void fnAccountBalancesReturnsTheSpecColumnsAndRunsAsTheCaller() {
        List<String> columns = owner().sql("select * from ledger.fn_account_balances(null::uuid, null::date) where false")
                .query(rs -> {
                    ResultSetMetaData meta = rs.getMetaData();
                    List<String> names = new ArrayList<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        names.add(meta.getColumnLabel(i));
                    }
                    return names;
                });
        assertThat(columns).startsWith("account_id", "account_code", "debit_minor", "credit_minor", "balance_minor");
        assertThat(owner().sql("""
                        select p.prosecdef from pg_proc p join pg_namespace n on n.oid = p.pronamespace
                        where n.nspname = 'ledger' and p.proname = 'fn_account_balances'
                        """).query(Boolean.class).single()).isFalse();
    }

    @Test
    void everyViewOfTheLaneRunsAsTheCaller() {
        List<String> notInvoker = owner().sql("""
                        select n.nspname || '.' || c.relname
                        from pg_class c join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname in ('ledger', 'posting', 'tax') and c.relkind = 'v'
                          and not coalesce('security_invoker=true' = any (c.reloptions), false)
                        """).query(String.class).list();
        assertThat(notInvoker).isEmpty();
        assertThat(owner().sql("""
                        select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname in ('ledger', 'posting', 'tax') and c.relkind = 'v'
                        """).query(Long.class).single()).isGreaterThanOrEqualTo(9);
    }

    @Test
    void everyTableHasForcedRlsTheTenantPolicyAndTheEntityPolicyWhenEntityOwned() {
        record Protection(String table, boolean rls, boolean forced, boolean tenantPolicy, boolean entityPolicy,
                boolean hasEntityId, long permissivePolicies) {
        }
        List<Protection> rows = owner().sql("""
                        select n.nspname || '.' || c.relname as table_name, c.relrowsecurity, c.relforcerowsecurity,
                               exists (select 1 from pg_policy p
                                       where p.polrelid = c.oid and p.polname = 'tenant_isolation'
                                         and p.polpermissive) as tenant_policy,
                               exists (select 1 from pg_policy p
                                       where p.polrelid = c.oid and p.polname = 'entity_scope'
                                         and not p.polpermissive) as entity_policy,
                               exists (select 1 from pg_attribute a
                                       where a.attrelid = c.oid and a.attname = 'entity_id'
                                         and not a.attisdropped) as has_entity_id,
                               (select count(*) from pg_policy p where p.polrelid = c.oid and p.polpermissive)
                                   as permissive_policies
                        from pg_class c join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname in ('ledger', 'posting', 'tax') and c.relkind in ('r', 'p')
                          -- R2 tax tables (V120, V126) belong to the TAX lane's own checks
                          and not (n.nspname = 'tax' and c.relname in ('e_invoice_document', 'vat_return'))
                        order by 1
                        """)
                .query((rs, n) -> new Protection(rs.getString("table_name"), rs.getBoolean("relrowsecurity"),
                        rs.getBoolean("relforcerowsecurity"), rs.getBoolean("tenant_policy"),
                        rs.getBoolean("entity_policy"), rs.getBoolean("has_entity_id"),
                        rs.getLong("permissive_policies")))
                .list();
        assertThat(rows).extracting(Protection::table).containsExactlyInAnyOrderElementsOf(TABLES.keySet());
        for (Protection row : rows) {
            assertThat(row.rls() && row.forced()).as(row.table() + " FORCE RLS").isTrue();
            assertThat(row.tenantPolicy()).as(row.table() + " tenant policy").isTrue();
            assertThat(row.permissivePolicies()).as(row.table() + " permissive policies").isEqualTo(1);
            assertThat(row.hasEntityId()).as(row.table() + " entity_id").isEqualTo(TABLES.get(row.table()));
            assertThat(row.entityPolicy()).as(row.table() + " entity policy").isEqualTo(row.hasEntityId());
        }
    }

    @Test
    void theApplicationRoleHasOnlyTheWritesItNeeds() {
        // append-only tables
        for (String table : List.of("ledger.posting", "ledger.fx_rate", "ledger.journal")) {
            assertThat(privilege(table, "INSERT")).as(table + " insert").isTrue();
            assertThat(privilege(table, "UPDATE")).as(table + " update").isFalse();
            assertThat(privilege(table, "DELETE")).as(table + " delete").isFalse();
        }
        // journal: only the numbering columns, through the numbering job
        for (String column : List.of("number", "number_year", "number_seq", "numbered_at")) {
            assertThat(columnPrivilege("ledger.journal", column, "UPDATE")).as("journal." + column).isTrue();
        }
        for (String column : List.of("period_id", "document_date", "business_event_id", "generation",
                "reverses_journal_id", "description")) {
            assertThat(columnPrivilege("ledger.journal", column, "UPDATE")).as("journal." + column).isFalse();
        }
        // business events: immutable except the processing columns
        assertThat(columnPrivilege("ledger.business_event", "status", "UPDATE")).isTrue();
        assertThat(columnPrivilege("ledger.business_event", "payload", "UPDATE")).isFalse();
        assertThat(columnPrivilege("ledger.business_event", "event_key", "UPDATE")).isFalse();
        // accounts: type, side, control flag and code never change
        assertThat(columnPrivilege("ledger.account", "name_en", "UPDATE")).isTrue();
        assertThat(columnPrivilege("ledger.account", "type", "UPDATE")).isFalse();
        assertThat(columnPrivilege("ledger.account", "is_control", "UPDATE")).isFalse();
        // no table of the lane can be deleted from, except the derived period balances
        for (String table : TABLES.keySet()) {
            assertThat(privilege(table, "DELETE")).as(table + " delete").isEqualTo(table.equals("ledger.period_balance"));
            assertThat(privilege(table, "TRUNCATE")).as(table + " truncate").isFalse();
            assertThat(privilege(table, "SELECT")).as(table + " select").isTrue();
        }
    }

    @Test
    void theCloneStepsAreRegisteredInOrderAndOnlyTheOwnerRunsThem() {
        List<String> steps = owner().sql("""
                        select ordinal || ' ' || module || ' ' || clone_fn from tenant_clone_step
                        where module in ('ledger', 'postingrules', 'tax') and ordinal < 10000 order by ordinal
                        """).query(String.class).list();
        assertThat(steps).containsExactly(
                "1000 ledger clone_ledger_account",
                "1010 ledger clone_ledger_fiscal_period",
                "1020 ledger clone_ledger_fx_rate",
                "1030 ledger clone_ledger_business_event",
                "1040 ledger clone_ledger_journal",
                "1050 ledger clone_ledger_posting",
                "1060 ledger clone_ledger_open_item",
                "1070 ledger clone_ledger_period_balance",
                "1080 ledger clone_ledger_period_status",
                "2000 postingrules clone_postingrules_posting_ruleset",
                "2500 tax clone_tax_tax_code");
        for (String step : steps) {
            String function = step.substring(step.lastIndexOf(' ') + 1);
            assertThat(owner().sql("select has_function_privilege('mizan_app', :f || '(uuid,uuid)', 'EXECUTE')")
                    .param("f", function).query(Boolean.class).single()).as(function).isFalse();
        }
    }

    @Test
    void aSandboxCloneCopiesEveryTableWithRemappedIdsAndRestoredPeriodStatus() {
        UUID seed = createTenant("Ledger clone seed", "SEED", "{}");
        UUID entity = createEntity(seed, "EG01");
        MiniLedger books = MiniLedger.insert(seed, entity, createUser(seed, "accountant", "Amira Accountant"));
        Map<String, Long> seedCounts = counts(seed);
        assertThat(seedCounts.values()).allMatch(count -> count > 0);

        UUID sandbox = Ids.newId();
        cloneAsCloner(seed, sandbox);

        assertThat(counts(sandbox)).isEqualTo(seedCounts);
        // ids and references are remapped
        assertThat(owner().sql("select count(*) from ledger.account where tenant_id = :t and id = :id")
                .param("t", sandbox).param("id", Ids.remap(books.cashAtCourier(), sandbox))
                .query(Long.class).single()).isOne();
        assertThat(owner().sql("""
                        select count(*) from ledger.posting p
                        join ledger.journal j on j.id = p.journal_id and j.tenant_id = p.tenant_id
                        join ledger.account a on a.id = p.account_id and a.tenant_id = p.tenant_id
                        where p.tenant_id = :t and p.entity_id = :e
                        """).param("t", sandbox).param("e", Ids.remap(entity, sandbox))
                .query(Long.class).single()).isEqualTo(seedCounts.get("ledger.posting"));
        assertThat(owner().sql("""
                        select reverses_journal_id from ledger.journal where tenant_id = :t and id = :id
                        """).param("t", sandbox).param("id", Ids.remap(books.reversal(), sandbox))
                .query(UUID.class).single()).isEqualTo(Ids.remap(books.firstGeneration(), sandbox));
        // period statuses are restored after the postings were copied into OPEN periods
        assertThat(owner().sql("select code || ':' || status from ledger.fiscal_period where tenant_id = :t order by code")
                .param("t", sandbox).query(String.class).list()).containsExactly("2026-11:OPEN", "OPENING:CLOSED");
        // event keys and payload ids point at the sandbox's rows
        assertThat(owner().sql("select event_key from ledger.business_event where tenant_id = :t and id = :id")
                .param("t", sandbox).param("id", Ids.remap(books.deliveredEvent(), sandbox))
                .query(String.class).single())
                .isEqualTo("OrderDelivered:" + Ids.remap(books.shipment(), sandbox));
        assertThat(owner().sql("""
                        select payload ->> 'shipmentId' || ' ' || (payload ->> 'awb') || ' ' || (payload ->> 'codFinalMinor')
                        from ledger.business_event where tenant_id = :t and id = :id
                        """).param("t", sandbox).param("id", Ids.remap(books.deliveredEvent(), sandbox))
                .query(String.class).single())
                .isEqualTo(Ids.remap(books.shipment(), sandbox) + " AWB2 50000");
        // views read the clone like the seed
        assertThat(owner().sql("""
                        select reversed_by_journal_id from ledger.v_journal where tenant_id = :t and id = :id
                        """).param("t", sandbox).param("id", Ids.remap(books.firstGeneration(), sandbox))
                .query(UUID.class).single()).isEqualTo(Ids.remap(books.reversal(), sandbox));
        assertThat(owner().sql("select journal_id from ledger.v_business_event where tenant_id = :t and id = :id")
                .param("t", sandbox).param("id", Ids.remap(books.deliveredEvent(), sandbox))
                .query(UUID.class).single()).isEqualTo(Ids.remap(books.secondGeneration(), sandbox));

        TestcontainersConfiguration.clonerJdbc().sql("select platform_delete_tenant(:t)")
                .param("t", sandbox).query().singleValue();
        assertThat(counts(sandbox).values()).allMatch(count -> count == 0);
    }

    @Test
    void cloningTheSeedTenantCopiesEveryRowOfTheLaneTables() {
        Map<String, Long> seedCounts = counts(SEED_TENANT);
        UUID sandbox = Ids.newId();
        cloneAsCloner(SEED_TENANT, sandbox);
        try {
            assertThat(counts(sandbox)).isEqualTo(seedCounts);
        } finally {
            TestcontainersConfiguration.clonerJdbc().sql("select platform_delete_tenant(:t)")
                    .param("t", sandbox).query().singleValue();
        }
    }

    @Test
    void fnAccountBalancesCombinesFrozenAndLiveBalances() {
        UUID tenant = createTenant("Ledger balances", "SEED", "{}");
        UUID entity = createEntity(tenant, "EG01");
        MiniLedger books = MiniLedger.insert(tenant, entity, createUser(tenant, "accountant", "Amira Accountant"));
        List<Map.Entry<String, Long>> balances = owner().sql("""
                        select account_code, balance_minor from ledger.fn_account_balances(:e, :asOf)
                        where balance_minor <> 0 order by account_code
                        """)
                .param("e", entity).param("asOf", LocalDate.of(2026, 12, 2))
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getLong(2))).list();
        // OPENING (frozen): 1110 +100000, 1200 +25000, 3900 -125000; November (live): 1200 +52000, 4100 -52000
        assertThat(balances).containsExactly(Map.entry("1110", 100_000L), Map.entry("1200", 77_000L),
                Map.entry("3900", -125_000L), Map.entry("4100", -52_000L));
        assertThat(owner().sql("""
                        select sum(balance_minor) from ledger.fn_account_balances(:e, date '2026-10-31')
                        """).param("e", entity).query(Long.class).single()).isZero();
        assertThat(owner().sql("""
                        select balance_minor from ledger.fn_account_balances(:e, date '2026-10-31')
                        where account_id = :a
                        """).param("e", entity).param("a", books.cashAtCourier()).query(Long.class).single())
                .isEqualTo(25_000L);
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    private void cloneAsCloner(UUID seed, UUID target) {
        TestcontainersConfiguration.clonerJdbc().sql("select platform_clone_tenant(:seed, :target, :name)")
                .param("seed", seed).param("target", target).param("name", "Ledger clone " + target)
                .query().singleValue();
    }

    private static Map<String, Long> counts(UUID tenant) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : TABLES.keySet()) {
            counts.put(table, owner().sql("select count(*) from " + table + " where tenant_id = :t")
                    .param("t", tenant).query(Long.class).single());
        }
        return counts;
    }

    private static List<String> columnsOf(String relation) {
        String[] parts = relation.split("\\.");
        return owner().sql("""
                        select column_name from information_schema.columns
                        where table_schema = :s and table_name = :r order by ordinal_position
                        """)
                .param("s", parts[0]).param("r", parts[1]).query(String.class).list();
    }

    private static boolean privilege(String table, String privilege) {
        return owner().sql("select has_table_privilege('mizan_app', :t, :p)")
                .param("t", table).param("p", privilege).query(Boolean.class).single();
    }

    private static boolean columnPrivilege(String table, String column, String privilege) {
        return owner().sql("select has_column_privilege('mizan_app', :t, :c, :p)")
                .param("t", table).param("c", column).param("p", privilege).query(Boolean.class).single();
    }

    /**
     * A small but complete set of books written as the owner, valid under the posting invariants of
     * docs/spec/ledger.md 5 (balanced journals, postings only into OPEN periods, one live journal per event,
     * reversal before regeneration): the go-live journal in the OPENING period (then CLOSED with frozen balances), a
     * delivery journal reversed and reposted as generation 2, a pending event, an FX rate, both system rulesets and a
     * tax code.
     */
    record MiniLedger(UUID cashAtCourier, UUID shipment, UUID deliveredEvent, UUID firstGeneration, UUID reversal,
            UUID secondGeneration) {

        static MiniLedger insert(UUID tenant, UUID entity, UUID user) {
            OffsetDateTime at = OffsetDateTime.of(2026, 12, 1, 9, 0, 0, 0, ZoneOffset.UTC);
            JdbcClient db = owner();
            UUID header = Ids.newId();
            UUID bank = Ids.newId();
            UUID cash = Ids.newId();
            UUID clearing = Ids.newId();
            UUID sales = Ids.newId();
            db.sql("""
                            insert into ledger.account (id, tenant_id, entity_id, code, system_key, name_en, name_ar, type,
                                                        normal_side, is_control, parent_id, is_postable, exportable,
                                                        created_at)
                            values (:header, :t, :e, '1000', null, 'Assets', 'الأصول', 'ASSET', 'DEBIT', false, null,
                                    false, true, :at),
                                   (:bank, :t, :e, '1110', null, 'PCB current account', 'حساب جاري', 'ASSET', 'DEBIT',
                                    false, :header, true, true, :at),
                                   (:cash, :t, :e, '1200', 'CASH_AT_COURIER', 'Cash at courier',
                                    'نقدية لدى شركات الشحن', 'ASSET', 'DEBIT', true, :header, true, true, :at),
                                   (:clearing, :t, :e, '3900', 'OPENING_BALANCE_CLEARING', 'Opening balance clearing',
                                    'حساب وسيط الأرصدة الافتتاحية', 'EQUITY', 'CREDIT', false, null, true, false, :at),
                                   (:sales, :t, :e, '4100', 'SALES', 'Sales', 'المبيعات', 'INCOME', 'CREDIT', false,
                                    null, true, true, :at)
                            """)
                    .param("header", header).param("bank", bank).param("cash", cash).param("clearing", clearing)
                    .param("sales", sales).param("t", tenant).param("e", entity).param("at", at).update();

            UUID opening = Ids.newId();
            UUID november = Ids.newId();
            db.sql("""
                            insert into ledger.fiscal_period (id, tenant_id, entity_id, code, kind, fiscal_year, start_date,
                                                              end_date, status, created_at)
                            values (:opening, :t, :e, 'OPENING', 'OPENING', 2026, date '2026-10-01', date '2026-10-31',
                                    'OPEN', :at),
                                   (:november, :t, :e, '2026-11', 'REGULAR', 2026, date '2026-11-01', date '2026-11-30',
                                    'OPEN', :at)
                            """)
                    .param("opening", opening).param("november", november).param("t", tenant).param("e", entity)
                    .param("at", at).update();

            db.sql("""
                            insert into ledger.fx_rate (id, tenant_id, base_currency, quote_currency, rate_date, kind, rate,
                                                        source, created_at)
                            values (:id, :t, 'USD', 'EGP', date '2026-11-02', 'SPOT', 48.5, 'SEED', :at)
                            """).param("id", Ids.newId()).param("t", tenant).param("at", at).update();

            UUID standardRuleset = Ids.newId();
            db.sql("""
                            insert into posting.posting_ruleset (id, tenant_id, entity_id, code, version_no, name_en, name_ar,
                                                                 country_pack, kind, purpose, state, effective_from,
                                                                 definition, definition_sha256, created_at)
                            values (:standard, :t, :e, 'EG-SYSTEM', 1, 'EG system ruleset', 'قواعد الترحيل - مصر', 'EG',
                                    'SYSTEM', 'STANDARD', 'ACTIVE', date '2026-10-01', '{"format": 1, "rules": []}',
                                    repeat('a', 64), :at),
                                   (:openingRuleset, :t, :e, 'OPENING', 1, 'Opening balances', 'الأرصدة الافتتاحية', 'EG',
                                    'SYSTEM', 'OPENING', 'ACTIVE', date '2026-10-01', '{"format": 1, "rules": []}',
                                    repeat('b', 64), :at)
                            """)
                    .param("standard", standardRuleset).param("openingRuleset", Ids.newId()).param("t", tenant)
                    .param("e", entity).param("at", at).update();
            db.sql("""
                            insert into tax.tax_code (id, tenant_id, country_pack, code, name_en, name_ar, rate_bp, kind,
                                                      effective_from, source, last_verified, verify_note, created_at)
                            values (:id, :t, 'EG', 'EG-VAT-14', 'VAT 14%', 'ضريبة القيمة المضافة 14%', 1400, 'OUTPUT',
                                    date '2017-07-01', 'Law 67/2016', date '2026-11-01', 'verify per client', :at)
                            """).param("id", Ids.newId()).param("t", tenant).param("at", at).update();

            UUID goLiveEvent = Ids.newId();
            UUID deliveredEvent = Ids.newId();
            UUID shipment = Ids.newId();
            UUID pendingShipment = Ids.newId();
            db.sql("""
                            insert into ledger.business_event (id, tenant_id, entity_id, event_type, event_key, document_date,
                                                               source_module, source_type, source_id, payload, status,
                                                               attempts, posted_at, created_at)
                            values (:golive, :t, :e, 'GoLiveApproved', 'GoLiveApproved:' || :e, date '2026-10-31',
                                    'ledger', 'legal_entity', :e,
                                    jsonb_build_object('entityId', :e, 'cutOverDate', '2026-11-01', 'lines', '[]'::jsonb),
                                    'POSTED', 1, :at, :at),
                                   (:delivered, :t, :e, 'OrderDelivered', 'OrderDelivered:' || :shipment,
                                    date '2026-11-05', 'commerce', 'shipment', :shipment,
                                    jsonb_build_object('shipmentId', :shipment, 'awb', 'AWB2', 'codFinalMinor', 50000),
                                    'POSTED', 2, :at, :at),
                                   (:pending, :t, :e, 'OrderDelivered', 'OrderDelivered:' || :pendingShipment,
                                    date '2026-11-28', 'commerce', 'shipment', :pendingShipment,
                                    jsonb_build_object('shipmentId', :pendingShipment, 'awb', 'AWB3'), 'PENDING', 0,
                                    null, :at)
                            """)
                    .param("golive", goLiveEvent).param("delivered", deliveredEvent).param("pending", Ids.newId())
                    .param("shipment", shipment).param("pendingShipment", pendingShipment)
                    .param("t", tenant).param("e", entity).param("at", at).update();

            UUID openingJournal = Ids.newId();
            UUID first = Ids.newId();
            UUID reversal = Ids.newId();
            UUID second = Ids.newId();
            db.sql("""
                            insert into ledger.journal (id, tenant_id, entity_id, period_id, document_date, late, kind,
                                                        source_module, source_type, source_id, business_event_id,
                                                        generation, reverses_journal_id, ruleset_id, ruleset_version,
                                                        rule_id, description, number, number_year, number_seq,
                                                        numbered_at, posted_by, created_at)
                            values (:opening, :t, :e, :openingPeriod, date '2026-10-31', false, 'RULE', 'ledger',
                                    'legal_entity', :e, :golive, 1, null, :ruleset, 1, 'opening', 'Opening balances',
                                    'EG01-2026-000001', 2026, 1, :at, :user, :at),
                                   (:first, :t, :e, :november, date '2026-11-05', false, 'RULE', 'commerce', 'shipment',
                                    :shipment, :delivered, 1, null, :ruleset, 1, 'order-delivered', 'COD delivery AWB2',
                                    null, null, null, null, null, :at),
                                   (:reversal, :t, :e, :november, date '2026-11-20', false, 'REVERSAL', 'postingrules',
                                    'repost', :shipment, null, null, :first, null, null, null,
                                    'Reversal of COD delivery AWB2', null, null, null, null, null, :at),
                                   (:second, :t, :e, :november, date '2026-11-05', false, 'RULE', 'commerce', 'shipment',
                                    :shipment, :delivered, 2, null, :ruleset, 1, 'order-delivered', 'COD delivery AWB2',
                                    null, null, null, null, null, :at)
                            """)
                    .param("opening", openingJournal).param("first", first).param("reversal", reversal)
                    .param("second", second).param("openingPeriod", opening).param("november", november)
                    .param("golive", goLiveEvent).param("delivered", deliveredEvent).param("shipment", shipment)
                    .param("ruleset", standardRuleset).param("user", user).param("t", tenant).param("e", entity)
                    .param("at", at).update();

            db.sql("""
                            insert into ledger.posting (id, tenant_id, entity_id, journal_id, line_no, account_id, txn_currency,
                                                        txn_amount_minor, functional_amount_minor, open_item_key,
                                                        line_kind, document_date, period_id, created_at)
                            select gen_random_uuid(), :t, :e, l.journal_id, l.line_no, l.account_id, 'EGP', l.amount,
                                   l.amount, l.item_key, 'NORMAL', l.document_date, l.period_id, :at
                            from (values (:opening, 1, :bank, 100000, null::text, date '2026-10-31', :openingPeriod),
                                         (:opening, 2, :cash, 25000, 'SHIPMENT:AWB1', date '2026-10-31', :openingPeriod),
                                         (:opening, 3, :clearing, -125000, null, date '2026-10-31', :openingPeriod),
                                         (:first, 1, :cash, 50000, 'SHIPMENT:AWB2', date '2026-11-05', :november),
                                         (:first, 2, :sales, -50000, null, date '2026-11-05', :november),
                                         (:reversal, 1, :cash, -50000, 'SHIPMENT:AWB2', date '2026-11-20', :november),
                                         (:reversal, 2, :sales, 50000, null, date '2026-11-20', :november),
                                         (:second, 1, :cash, 52000, 'SHIPMENT:AWB2', date '2026-11-05', :november),
                                         (:second, 2, :sales, -52000, null, date '2026-11-05', :november))
                                     as l(journal_id, line_no, account_id, amount, item_key, document_date, period_id)
                            """)
                    .param("opening", openingJournal).param("first", first).param("reversal", reversal)
                    .param("second", second).param("bank", bank).param("cash", cash).param("clearing", clearing)
                    .param("sales", sales).param("openingPeriod", opening).param("november", november)
                    .param("t", tenant).param("e", entity).param("at", at).update();

            db.sql("""
                            insert into ledger.open_item (id, tenant_id, entity_id, account_id, item_key, side, currency,
                                                          balance_minor, functional_balance_minor, original_minor,
                                                          opened_on, last_movement_on, closed_on, posting_count, created_at)
                            values (:a, :t, :e, :cash, 'SHIPMENT:AWB1', 'DEBIT', 'EGP', 25000, 25000, 25000,
                                    date '2026-10-08', date '2026-10-31', null, 1, :at),
                                   (:b, :t, :e, :cash, 'SHIPMENT:AWB2', 'DEBIT', 'EGP', 52000, 52000, 102000,
                                    date '2026-11-05', date '2026-11-20', null, 3, :at)
                            """)
                    .param("a", Ids.newId()).param("b", Ids.newId()).param("cash", cash).param("t", tenant)
                    .param("e", entity).param("at", at).update();

            // close the OPENING period with its frozen balances
            db.sql("""
                            insert into ledger.period_balance (id, tenant_id, entity_id, period_id, account_id, txn_currency,
                                                               txn_debit_minor, txn_credit_minor, debit_minor,
                                                               credit_minor, posting_count, computed_at)
                            values (gen_random_uuid(), :t, :e, :p, :bank, 'EGP', 100000, 0, 100000, 0, 1, :at),
                                   (gen_random_uuid(), :t, :e, :p, :cash, 'EGP', 25000, 0, 25000, 0, 1, :at),
                                   (gen_random_uuid(), :t, :e, :p, :clearing, 'EGP', 0, 125000, 0, 125000, 1, :at)
                            """)
                    .param("p", opening).param("bank", bank).param("cash", cash).param("clearing", clearing)
                    .param("t", tenant).param("e", entity).param("at", at).update();
            db.sql("""
                            update ledger.fiscal_period
                            set status = 'CLOSED', closed_at = :at, closed_by = :user, close_count = 1
                            where id = :p
                            """).param("p", opening).param("user", user).param("at", at).update();
            return new MiniLedger(cash, shipment, deliveredEvent, first, reversal, second);
        }
    }
}
