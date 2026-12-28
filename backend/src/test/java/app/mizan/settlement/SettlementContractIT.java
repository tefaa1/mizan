package app.mizan.settlement;

import static app.mizan.platform.tenancy.TestTenants.SEED_TENANT;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.inScope;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.PrincipalKind;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The settlement module's SQL contract (SPEC 4.4, 5.5, docs/spec/settlement.md): Flyway creates the schema, the views
 * expose SPEC 4.4's columns first and in order, every table forces row level security with the tenant and entity
 * policies, the application role cannot rewrite history, the database enforces the contract-version chain and the
 * settlement-line lifecycle, the lag view falls back to the contract below 30 samples, and the clone steps copy every
 * row into a sandbox with remapped ids.
 */
@PlatformDataTest
class SettlementContractIT {

    static final List<String> TABLES = List.of("provider_contract", "rate_card_line", "settlement_line");

    /** SPEC 4.4, column for column. */
    static final Map<String, List<String>> SPEC_VIEW_COLUMNS = specViewColumns();

    static final LocalDate AS_OF = LocalDate.of(2026, 12, 2);

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    TransactionTemplate transactions;
    UUID seed;
    UUID entity;
    UUID calendar;
    UUID financeManager;
    UUID swift;
    UUID nile;
    UUID shiphub;

    @BeforeEach
    void createSeedWorld() {
        transactions = new TransactionTemplate(transactionManager);
        seed = createTenant("Settlement test seed", "SEED", "{}");
        entity = createEntity(seed, "EG01");
        calendar = owner().sql("select calendar_id from legal_entity where id = :id").param("id", entity)
                .query(UUID.class).single();
        financeManager = createUser(seed, "finance_manager", "Fatma Finance");
        swift = provider(seed, "SWIFT");
        nile = provider(seed, "NILE");
        shiphub = provider(seed, "SHIPHUB");
    }

    // --- schema ------------------------------------------------------------------------------------------------------

    @Test
    void flywayCreatesTheSchemaWithItsTablesAndViews() {
        assertThat(owner().sql("""
                        select c.relname || ':' || c.relkind::text
                        from pg_class c join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname = 'settlement' and c.relkind in ('r', 'v')
                        order by c.relname
                        """).query(String.class).list())
                .containsExactly("provider_contract:r", "rate_card_line:r", "settlement_line:r",
                        "v_contract_schedule:v", "v_contract_terms:v", "v_order_charge:v", "v_provider_lag:v",
                        "v_settlement_line:v"); // + R2c v_contract_schedule, v_order_charge (V59_7)
        assertThat(owner().sql("""
                        select version from flyway_schema_history where success and version in ('50', '51') order by 1
                        """).query(String.class).list()).containsExactly("50", "51");
    }

    @Test
    void theViewsExposeTheSpecColumnsFirstAndInOrder() {
        SPEC_VIEW_COLUMNS.forEach((view, specColumns) -> {
            List<String> columns = owner().sql("""
                            select column_name from information_schema.columns
                            where table_schema = 'settlement' and table_name = :view order by ordinal_position
                            """).param("view", view).query(String.class).list();
            assertThat(columns).as(view).startsWith(specColumns.toArray(String[]::new));
            assertThat(columns).as(view + " carries the row's scope").contains("tenant_id", "entity_id");
        });
    }

    @Test
    void everyTableForcesRowLevelSecurityWithTheTenantAndEntityPolicies() {
        for (String table : TABLES) {
            Map<String, Object> row = owner().sql("""
                            select c.relrowsecurity as rls,
                                   c.relforcerowsecurity as forced,
                                   exists (select 1 from pg_policy p
                                           where p.polrelid = c.oid and p.polname = 'tenant_isolation'
                                             and p.polpermissive and p.polcmd = '*'
                                             and pg_get_expr(p.polqual, p.polrelid) like '%app.tenant_id%'
                                             and pg_get_expr(p.polwithcheck, p.polrelid) like '%app.tenant_id%')
                                       as tenant_policy,
                                   exists (select 1 from pg_policy p
                                           where p.polrelid = c.oid and p.polname = 'entity_scope'
                                             and not p.polpermissive and p.polcmd = '*'
                                             and pg_get_expr(p.polqual, p.polrelid) like '%platform_entity_scope()%'
                                             and pg_get_expr(p.polwithcheck, p.polrelid) like '%platform_entity_scope()%')
                                       as entity_policy,
                                   (select count(*) from pg_policy p where p.polrelid = c.oid) as policies,
                                   (select a.attnotnull from pg_attribute a
                                    where a.attrelid = c.oid and a.attname = 'entity_id') as entity_required
                            from pg_class c
                            where c.oid = cast(:table as regclass)
                            """).param("table", "settlement." + table).query().singleRow();
            assertThat(row).as(table)
                    .containsEntry("rls", true)
                    .containsEntry("forced", true)
                    .containsEntry("tenant_policy", true)
                    .containsEntry("entity_policy", true)
                    .containsEntry("policies", 3L) // tenant_isolation, entity_scope, portal_deny (R2a V9_3)
                    .containsEntry("entity_required", true);
        }
    }

    @Test
    void everyViewReadsWithTheCallersRights() {
        assertThat(owner().sql("""
                        select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname = 'settlement' and c.relkind = 'v'
                          and not coalesce('security_invoker=true' = any (c.reloptions), false)
                        """).query(String.class).list()).isEmpty();
    }

    @Test
    void theApplicationRoleCannotRewriteHistory() {
        for (String table : TABLES) {
            String name = "settlement." + table;
            assertThat(privilege(name, "SELECT")).as(name).isTrue();
            assertThat(privilege(name, "INSERT")).as(name).isTrue();
            assertThat(privilege(name, "UPDATE")).as(name + " has no table-wide UPDATE").isFalse();
            assertThat(privilege(name, "DELETE")).as(name).isFalse();
            assertThat(privilege(name, "TRUNCATE")).as(name).isFalse();
        }
        List<String> updatable = owner().sql("""
                        select a.attname from pg_attribute a
                        where a.attrelid = 'settlement.settlement_line'::regclass and a.attnum > 0
                          and not a.attisdropped
                          and has_column_privilege('mizan_app', a.attrelid, a.attnum, 'UPDATE')
                        order by a.attname
                        """).query(String.class).list();
        assertThat(updatable).as("only the lifecycle moves").containsExactly("status", "superseded_by_statement_id");
        for (String view : SPEC_VIEW_COLUMNS.keySet()) {
            assertThat(privilege("settlement." + view, "SELECT")).as(view).isTrue();
            assertThat(privilege("settlement." + view, "INSERT")).as(view).isFalse();
        }
        assertThat(owner().sql("select has_schema_privilege('mizan_app', 'settlement', 'USAGE')")
                .query(Boolean.class).single()).isTrue();
        assertThat(owner().sql("select has_schema_privilege('mizan_app', 'settlement', 'CREATE')")
                .query(Boolean.class).single()).isFalse();
    }

    // --- database rules ----------------------------------------------------------------------------------------------

    @Test
    void theDatabaseAcceptsOnlyWellFormedTermsWithoutARateCard() {
        String nileTerms = ContractTermsTest.seedContract("NILE");

        assertThatThrownBy(() -> owner().sql("""
                        insert into settlement.provider_contract (id, tenant_id, entity_id, provider_party_id, kind,
                                                                  version, effective_from, currency, calendar_id, terms)
                        values (:id, :t, :e, :p, 'COURIER', 1, date '2026-11-01', 'EGP', :cal, cast(:terms as jsonb))
                        """)
                .param("id", Ids.newId()).param("t", seed).param("e", entity).param("p", nile).param("cal", calendar)
                .param("terms", nileTerms).update())
                .as("the rate card belongs in rate_card_line")
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23514"));

        for (String broken : List.of(
                "jsonb_set(t, '{tolerance,minor}', '\"100\"')",
                "jsonb_set(t, '{lag,expectedBd}', '4.5')",
                "jsonb_set(t, '{vatRateBp}', '10001')",
                "jsonb_set(t, '{rounding,mode}', '\"CEILING\"')",
                "jsonb_set(t, '{codFee,minMinor}', '999999')",
                "jsonb_set(t, '{claimWindowsBd,FEE_OVERCHARGE}', '-1')",
                "t - 'liability' || '{\"liability\": {\"LOST_PARCEL\": {\"rule\": \"FULL_EXPOSURE\"}}}'",
                "jsonb_set(t, '{currency}', '\"USD\"')")) {
            assertThat(termsAccepted("(select " + broken + " from (select cast(:terms as jsonb) - 'rateCard' as t) s)",
                    nileTerms)).as(broken).isFalse();
        }
        assertThat(termsAccepted("cast(:terms as jsonb) - 'rateCard'", nileTerms)).isTrue();
    }

    @Test
    void contractVersionsFormAnUnbrokenChain() {
        UUID v1 = insertContract(seed, entity, swift, "COURIER", 1, LocalDate.of(2024, 1, 1), "SWIFT");

        assertThatThrownBy(() -> insertContract(seed, entity, swift, "COURIER", 3, LocalDate.of(2027, 1, 1), "SWIFT"))
                .as("version 3 without version 2")
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23514"))
                .hasMessageContaining("has no version 2");
        assertThatThrownBy(() -> insertContract(seed, entity, swift, "COURIER", 2, LocalDate.of(2023, 12, 31), "SWIFT"))
                .as("version 2 starting before version 1")
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23514"));
        assertThatThrownBy(() -> insertContract(seed, entity, swift, "AGGREGATOR", 2, LocalDate.of(2027, 1, 1),
                "SHIPHUB"))
                .as("the kind stays")
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23514"));
        assertThatThrownBy(() -> insertContract(seed, entity, swift, "COURIER", 1, LocalDate.of(2025, 1, 1), "SWIFT"))
                .as("two writers of the same version")
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23505"));

        UUID v2 = insertContract(seed, entity, swift, "COURIER", 2, LocalDate.of(2026, 12, 10), "SWIFT");
        UUID v3 = insertContract(seed, entity, swift, "COURIER", 3, LocalDate.of(2026, 12, 10), "SWIFT");

        List<Object> versions = owner().sql("""
                        select contract_id, version, effective_from, effective_to, tolerance_minor, tolerance_bp,
                               rounding_mode, rounding_level, expected_lag_bd, grace_bd, response_time_bd,
                               claim_windows ->> 'FEE_OVERCHARGE' as fee_window,
                               liability_rule -> 'DELIVERED_NOT_REMITTED' ->> 'capMinor' as dnr_cap,
                               provider_code, provider_kind, calendar_id, vat_rate_bp, payout_cadence
                        from settlement.v_contract_terms where provider_party_id = :p order by version
                        """).param("p", swift)
                .query((rs, n) -> tuple(rs.getObject("contract_id"), rs.getInt("version"),
                        rs.getObject("effective_from", LocalDate.class), rs.getObject("effective_to", LocalDate.class),
                        rs.getLong("tolerance_minor"), rs.getInt("tolerance_bp"), rs.getString("rounding_mode"),
                        rs.getString("rounding_level"), rs.getInt("expected_lag_bd"), rs.getInt("grace_bd"),
                        rs.getInt("response_time_bd"), rs.getString("fee_window"), rs.getString("dnr_cap"),
                        rs.getString("provider_code"), rs.getString("provider_kind"), rs.getObject("calendar_id"),
                        rs.getInt("vat_rate_bp"), rs.getString("payout_cadence")))
                .list().stream().map(Object.class::cast).toList();
        assertThat(versions).containsExactly(
                tuple(v1, 1, LocalDate.of(2024, 1, 1), LocalDate.of(2026, 12, 9), 100L, 0, "HALF_UP", "LINE", 25, 3,
                        10, "20", "200000", "SWIFT", "COURIER", calendar, 1400, "MONTHLY"),
                tuple(v2, 2, LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 9), 100L, 0, "HALF_UP", "LINE", 25, 3,
                        10, "20", "200000", "SWIFT", "COURIER", calendar, 1400, "MONTHLY"),
                tuple(v3, 3, LocalDate.of(2026, 12, 10), null, 100L, 0, "HALF_UP", "LINE", 25, 3,
                        10, "20", "200000", "SWIFT", "COURIER", calendar, 1400, "MONTHLY"));

        // at most one version is in force on any date; version 2 was replaced before it took effect
        for (LocalDate day : List.of(LocalDate.of(2023, 12, 31), LocalDate.of(2024, 1, 1), AS_OF,
                LocalDate.of(2026, 12, 9), LocalDate.of(2026, 12, 10), LocalDate.of(2030, 1, 1))) {
            List<Integer> inForce = owner().sql("""
                            select version from settlement.v_contract_terms
                            where provider_party_id = :p and effective_from <= :d
                              and (effective_to is null or effective_to >= :d)
                            """).param("p", swift).param("d", day).query(Integer.class).list();
            assertThat(inForce).as(day.toString()).hasSizeLessThanOrEqualTo(1);
            assertThat(inForce).as(day.toString()).doesNotContain(2);
        }
        assertThat(owner().sql("select count(*) from settlement.rate_card_line where contract_id = :c")
                .param("c", v3).query(Long.class).single()).isEqualTo(15);
    }

    @Test
    void settlementLinesMoveOnlyForwardAndKeepTheirAuditResult() {
        UUID contract = insertContract(seed, entity, nile, "COURIER", 1, LocalDate.of(2026, 11, 1), "NILE");
        UUID statement = Ids.newId();
        UUID line = insertLine(seed, entity, nile, contract, statement, 1, "HELD", LocalDate.of(2026, 11, 30), null);

        setStatus(line, "POSTED", null);
        assertThatThrownBy(() -> setStatus(line, "HELD", null))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("MZ008"));
        assertThatThrownBy(() -> setStatus(line, "SUPERSEDED", null))
                .as("a superseded line names its revision")
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23514"));
        UUID revision = Ids.newId();
        setStatus(line, "SUPERSEDED", revision);
        assertThatThrownBy(() -> setStatus(line, "POSTED", null))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("MZ008"));

        assertThatThrownBy(() -> owner().sql("""
                        update settlement.settlement_line set match_method = 'EXACT_AWB', shipment_id = null
                        where id = :id
                        """).param("id", line).update())
                .as("an AWB match names its shipment")
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23514"));
        assertThatThrownBy(() -> insertLine(seed, entity, nile, contract, statement, 2, "POSTED",
                LocalDate.of(2026, 11, 30), null, "not-a-key"))
                .as("statement keys are {providerCode}:{statementRef}")
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23514"));

        // the application role moves the lifecycle, never the result
        UUID held = insertLine(seed, entity, nile, contract, statement, 3, "HELD", LocalDate.of(2026, 11, 30), null);
        assertThat(asStaff(seed, entity, () -> jdbc.sql("""
                        update settlement.settlement_line set status = 'POSTED' where id = :id
                        """).param("id", held).update())).isEqualTo(1);
        assertThatThrownBy(() -> asStaff(seed, entity, () -> jdbc.sql("""
                        update settlement.settlement_line set net_minor = 0 where id = :id
                        """).param("id", held).update()))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> asStaff(seed, entity, () -> jdbc.sql("""
                        delete from settlement.settlement_line where id = :id
                        """).param("id", held).update()))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> asStaff(seed, entity, () -> jdbc.sql("""
                        update settlement.provider_contract set effective_from = date '2026-01-01' where id = :id
                        """).param("id", contract).update()))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
    }

    @Test
    void rowsAreVisibleOnlyInsideTheirTenantAndEntity() {
        UUID contract = insertContract(seed, entity, nile, "COURIER", 1, LocalDate.of(2026, 11, 1), "NILE");
        insertLine(seed, entity, nile, contract, Ids.newId(), 1, "POSTED", LocalDate.of(2026, 11, 30), 3);
        UUID otherEntity = createEntity(seed, "EG02");
        UUID otherTenant = createTenant("Settlement other tenant", "SANDBOX", "{}");

        for (String relation : List.of("provider_contract", "rate_card_line", "settlement_line", "v_contract_terms",
                "v_settlement_line", "v_provider_lag")) {
            String sql = "select count(*) from settlement." + relation;
            assertThat(asStaff(seed, entity, () -> jdbc.sql(sql).query(Long.class).single()))
                    .as(relation + " in its entity").isPositive();
            assertThat(asStaff(seed, otherEntity, () -> jdbc.sql(sql).query(Long.class).single()))
                    .as(relation + " from another entity").isZero();
            assertThat(asStaff(otherTenant, entity, () -> jdbc.sql(sql).query(Long.class).single()))
                    .as(relation + " from another tenant").isZero();
            Long withoutScope = inScope(transactions, seed, PrincipalKind.STAFF, List.of(),
                    status -> jdbc.sql(sql).query(Long.class).single());
            assertThat(withoutScope).as(relation + " without an entity scope").isZero();
        }
        String terms = ContractTermsTest.seedContract("NILE");
        assertThatThrownBy(() -> asStaff(seed, otherEntity, () -> jdbc.sql("""
                        insert into settlement.provider_contract (id, tenant_id, entity_id, provider_party_id, kind,
                                                                  version, effective_from, currency, calendar_id, terms)
                        values (:id, :t, :e, :p, 'COURIER', 2, date '2027-01-01', 'EGP', :cal,
                                cast(:terms as jsonb) - 'rateCard')
                        """).param("id", Ids.newId()).param("t", seed).param("e", entity).param("p", nile)
                .param("cal", calendar).param("terms", terms).update()))
                .as("no write outside the entity scope")
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThat(asStaff(seed, entity, () -> jdbc.sql("""
                        insert into settlement.provider_contract (id, tenant_id, entity_id, provider_party_id, kind,
                                                                  version, effective_from, currency, calendar_id, terms)
                        values (:id, :t, :e, :p, 'COURIER', 2, date '2027-01-01', 'EGP', :cal,
                                cast(:terms as jsonb) - 'rateCard')
                        """).param("id", Ids.newId()).param("t", seed).param("e", entity).param("p", nile)
                .param("cal", calendar).param("terms", terms).update()))
                .as("the same insert inside the entity scope, checked by the version chain as the app role")
                .isEqualTo(1);
    }

    // --- provider lag ------------------------------------------------------------------------------------------------

    @Test
    void theLagFallsBackToTheContractBelowThirtySamplesAndUsesHistoryFromThirty() {
        UUID contract = insertContract(seed, entity, nile, "COURIER", 1, LocalDate.of(2026, 11, 1), "NILE");
        insertContract(seed, entity, swift, "COURIER", 1, LocalDate.of(2024, 1, 1), "SWIFT");
        UUID statement = Ids.newId();
        for (int lag = 1; lag <= 29; lag++) {
            insertLine(seed, entity, nile, contract, statement, lag, "POSTED", AS_OF.minusDays(lag), lag);
        }
        // not samples: held, superseded, older than 180 days, dated after the business date, no lag
        insertLine(seed, entity, nile, contract, statement, 100, "HELD", AS_OF, 40);
        UUID superseded = insertLine(seed, entity, nile, contract, statement, 101, "POSTED", AS_OF, 40);
        setStatus(superseded, "SUPERSEDED", Ids.newId());
        insertLine(seed, entity, nile, contract, statement, 102, "POSTED", AS_OF.minusDays(180), 40);
        insertLine(seed, entity, nile, contract, statement, 103, "POSTED", AS_OF.plusDays(1), 40);
        insertLine(seed, entity, nile, contract, statement, 104, "POSTED", AS_OF, null);

        assertThat(lag(nile)).containsEntry("sample_size", 29).containsEntry("source", "CONTRACT")
                .containsEntry("p50_bd", new BigDecimal("4")).containsEntry("p90_bd", new BigDecimal("4"))
                .containsEntry("expected_lag_bd", 4).containsEntry("grace_bd", 2).containsEntry("threshold_bd", 6)
                .containsEntry("contract_id", contract).containsEntry("as_of_date", AS_OF.toString());
        assertThat(lag(swift)).as("a provider without samples")
                .containsEntry("sample_size", 0).containsEntry("source", "CONTRACT")
                .containsEntry("p90_bd", new BigDecimal("25")).containsEntry("threshold_bd", 28);

        insertLine(seed, entity, nile, contract, statement, 30, "POSTED", AS_OF.minusDays(30), 30);

        // lags 1..30: P50 = 15.5, P90 = 1 + 0.9 x 29 = 27.1, threshold = floor(27.1 + 2) = 29
        assertThat(lag(nile)).containsEntry("sample_size", 30).containsEntry("source", "HISTORY")
                .containsEntry("p50_bd", new BigDecimal("15.5")).containsEntry("p90_bd", new BigDecimal("27.1"))
                .containsEntry("threshold_bd", 29);
        assertThat(asStaff(seed, entity, () -> jdbc.sql("""
                        select provider_party_id from settlement.v_provider_lag order by sample_size desc
                        """).query(UUID.class).list())).containsExactly(nile, swift);
    }

    // --- clone steps -------------------------------------------------------------------------------------------------

    @Test
    void theCloneStepsAreRegisteredInTheSettlementRange() {
        List<Object> steps = owner().sql("""
                        select s.ordinal, s.clone_fn, to_regprocedure(s.clone_fn || '(uuid, uuid)') is not null as fn
                        from tenant_clone_step s where s.module = 'settlement' order by s.ordinal
                        """)
                .query((rs, n) -> tuple(rs.getInt("ordinal"), rs.getString("clone_fn"), rs.getBoolean("fn")))
                .list().stream().map(Object.class::cast).toList();

        assertThat(steps).containsExactly(
                tuple(5000, "clone_settlement_provider_contract", true),
                tuple(5010, "clone_settlement_rate_card_line", true),
                tuple(5020, "clone_settlement_settlement_line", true));
        assertThat(owner().sql("""
                        select count(*) from tenant_clone_step
                        where (module = 'settlement') <> (ordinal between 5000 and 5999)
                        """).query(Long.class).single()).isZero();
    }

    @Test
    void cloningASeedCopiesEveryRowWithRemappedIds() {
        UUID swiftV1 = insertContract(seed, entity, swift, "COURIER", 1, LocalDate.of(2024, 1, 1), "SWIFT");
        insertContract(seed, entity, swift, "COURIER", 2, LocalDate.of(2026, 12, 10), "SWIFT");
        UUID nileV1 = insertContract(seed, entity, nile, "COURIER", 1, LocalDate.of(2026, 11, 1), "NILE");
        insertContract(seed, entity, shiphub, "AGGREGATOR", 1, LocalDate.of(2026, 11, 1), "SHIPHUB");
        UUID statement = Ids.newId();
        UUID revision = Ids.newId();
        UUID posted = insertLine(seed, entity, swift, swiftV1, statement, 1, "POSTED", LocalDate.of(2026, 11, 9), 20);
        UUID superseded = insertLine(seed, entity, swift, swiftV1, statement, 2, "POSTED", LocalDate.of(2026, 11, 9),
                null);
        setStatus(superseded, "SUPERSEDED", revision);
        insertLine(seed, entity, nile, nileV1, Ids.newId(), 1, "HELD", LocalDate.of(2026, 11, 30), null);
        UUID sandbox = Ids.newId();

        cloneAsCloner(seed, sandbox);

        Map<String, Long> seedCounts = counts(seed);
        assertThat(seedCounts).containsEntry("provider_contract", 4L).containsEntry("rate_card_line", 45L)
                .containsEntry("settlement_line", 3L);
        assertThat(counts(sandbox)).isEqualTo(seedCounts);

        Map<String, Object> contract = owner().sql("""
                        select tenant_id, entity_id, provider_party_id, calendar_id, version, terms = (
                                   select terms from settlement.provider_contract where id = :seedId) as same_terms
                        from settlement.provider_contract where id = :id
                        """).param("id", Ids.remap(swiftV1, sandbox)).param("seedId", swiftV1).query().singleRow();
        assertThat(contract).containsEntry("tenant_id", sandbox)
                .containsEntry("entity_id", Ids.remap(entity, sandbox))
                .containsEntry("provider_party_id", Ids.remap(swift, sandbox))
                .containsEntry("calendar_id", Ids.remap(calendar, sandbox))
                .containsEntry("version", 1)
                .containsEntry("same_terms", true);
        assertThat(owner().sql("""
                        select count(*) from settlement.rate_card_line
                        where tenant_id = :t and contract_id = :c and entity_id = :e
                        """).param("t", sandbox).param("c", Ids.remap(swiftV1, sandbox))
                .param("e", Ids.remap(entity, sandbox)).query(Long.class).single()).isEqualTo(15);
        Map<String, Object> line = owner().sql("""
                        select statement_id, contract_id, provider_party_id, status, remit_lag_bd, fees
                        from settlement.settlement_line where id = :id
                        """).param("id", Ids.remap(posted, sandbox)).query().singleRow();
        assertThat(line).containsEntry("statement_id", Ids.remap(statement, sandbox))
                .containsEntry("contract_id", Ids.remap(swiftV1, sandbox))
                .containsEntry("provider_party_id", Ids.remap(swift, sandbox))
                .containsEntry("status", "POSTED").containsEntry("remit_lag_bd", 20);
        assertThat(owner().sql("select superseded_by_statement_id from settlement.settlement_line where id = :id")
                .param("id", Ids.remap(superseded, sandbox)).query(UUID.class).single())
                .isEqualTo(Ids.remap(revision, sandbox));

        // the sandbox sees its copy through the views, and deleting it removes every row
        assertThat(asStaff(sandbox, Ids.remap(entity, sandbox), () -> jdbc.sql("""
                        select count(*) from settlement.v_contract_terms
                        """).query(Long.class).single())).isEqualTo(4);
        TestcontainersConfiguration.clonerJdbc().sql("select platform_delete_tenant(:t)")
                .param("t", sandbox).query().singleValue();
        assertThat(counts(sandbox)).containsOnly(Map.entry("provider_contract", 0L), Map.entry("rate_card_line", 0L),
                Map.entry("settlement_line", 0L));
    }

    @Test
    void cloningTheDemoSeedRunsTheSettlementSteps() {
        UUID sandbox = Ids.newId();

        cloneAsCloner(SEED_TENANT, sandbox);

        assertThat(counts(sandbox)).isEqualTo(counts(SEED_TENANT));
        TestcontainersConfiguration.clonerJdbc().sql("select platform_delete_tenant(:t)")
                .param("t", sandbox).query().singleValue();
    }

    // --- helpers -----------------------------------------------------------------------------------------------------

    private static Map<String, List<String>> specViewColumns() {
        Map<String, List<String>> columns = new LinkedHashMap<>();
        columns.put("v_contract_terms", List.of("provider_party_id", "provider_code", "provider_kind", "contract_id",
                "version", "effective_from", "effective_to", "currency", "tolerance_minor", "tolerance_bp",
                "rounding_mode", "rounding_level", "expected_lag_bd", "grace_bd", "claim_windows", "liability_rule",
                "response_time_bd", "calendar_id"));
        columns.put("v_settlement_line", List.of("id", "statement_id", "statement_line_id", "shipment_id", "awb",
                "carrier_party_id", "match_method", "status", "cod_collected_minor", "expected_cod_minor", "fees",
                "variance_minor", "exception_types"));
        columns.put("v_provider_lag", List.of("provider_party_id", "sample_size", "p50_bd", "p90_bd", "source"));
        return columns;
    }

    private static UUID provider(UUID tenantId, String code) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar)
                        values (:id, :t, 'PROVIDER', :code, :code, :code)
                        """).param("id", id).param("t", tenantId).param("code", code).update();
        return id;
    }

    /** A contract version from the seed file of {@code termsOf}: terms without rateCard, the rows in rate_card_line. */
    private UUID insertContract(UUID tenantId, UUID entityId, UUID party, String kind, int version,
            LocalDate effectiveFrom, String termsOf) {
        UUID id = Ids.newId();
        String terms = ContractTermsTest.seedContract(termsOf);
        owner().sql("""
                        insert into settlement.provider_contract (id, tenant_id, entity_id, provider_party_id, kind,
                                                                  version, effective_from, currency, calendar_id,
                                                                  terms, created_by)
                        values (:id, :t, :e, :p, :kind, :version, :from, 'EGP',
                                (select calendar_id from legal_entity where id = :e),
                                cast(:terms as jsonb) - 'rateCard', :user)
                        """)
                .param("id", id).param("t", tenantId).param("e", entityId).param("p", party).param("kind", kind)
                .param("version", version).param("from", effectiveFrom).param("terms", terms)
                .param("user", tenantId.equals(seed) ? financeManager : null)
                .update();
        owner().sql("""
                        insert into settlement.rate_card_line (id, tenant_id, entity_id, contract_id, line_no, zone,
                                                               max_grams, service, fee_type, amount_minor)
                        select gen_random_uuid(), :t, :e, :c, r.n, r.row ->> 'zone', (r.row ->> 'maxGrams')::int,
                               r.row ->> 'service', r.row ->> 'feeType', (r.row ->> 'amountMinor')::bigint
                        from jsonb_array_elements(cast(:terms as jsonb) -> 'rateCard') with ordinality as r(row, n)
                        """)
                .param("t", tenantId).param("e", entityId).param("c", id).param("terms", terms).update();
        return id;
    }

    private UUID insertLine(UUID tenantId, UUID entityId, UUID party, UUID contract, UUID statement, int lineNo,
            String status, LocalDate statementDate, Integer lagBd) {
        return insertLine(tenantId, entityId, party, contract, statement, lineNo, status, statementDate, lagBd,
                "NILE:NE-20261126");
    }

    /** A matched, delivered parcel line: COD 897.00, DELIVERY 40.00 + VAT 5.60, net 851.40. */
    private UUID insertLine(UUID tenantId, UUID entityId, UUID party, UUID contract, UUID statement, int lineNo,
            String status, LocalDate statementDate, Integer lagBd, String statementKey) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into settlement.settlement_line (
                            id, tenant_id, entity_id, statement_id, statement_line_id, line_no, statement_key,
                            statement_date, provider_party_id, carrier_party_id, contract_id, line_role, match_method,
                            status, shipment_id, awb, awb_normalized, statement_status, shipment_status, currency,
                            cod_collected_minor, expected_cod_minor, fees, charged_fees_minor, expected_fees_minor,
                            charged_vat_minor, expected_vat_minor, net_minor, variance_minor, exception_types,
                            delivered_on, remit_lag_bd)
                        values (:id, :t, :e, :statement, :statementLine, :lineNo, :key, :date, :p, :p, :c, 'PARCEL',
                                'EXACT_AWB', :status, :shipment, :awb, :awb, 'DELIVERED', 'DELIVERED', 'EGP',
                                89700, 109700,
                                '{"DELIVERY": {"charged": 4000, "expected": 4000, "chargedVat": 560, "expectedVat": 560}}',
                                4000, 4000, 560, 560, 85140, 20000, array['SHORT_COLLECTION'],
                                case when cast(:lag as int) is null then null else cast(:date as date) - 1 end,
                                cast(:lag as int))
                        """)
                .param("id", id).param("t", tenantId).param("e", entityId).param("statement", statement)
                .param("statementLine", Ids.newId()).param("lineNo", lineNo).param("key", statementKey)
                .param("date", statementDate).param("p", party).param("c", contract).param("status", status)
                .param("shipment", Ids.newId()).param("awb", "NE72041" + (10_000 + lineNo)).param("lag", lagBd)
                .update();
        return id;
    }

    private static void setStatus(UUID line, String status, UUID supersededBy) {
        owner().sql("""
                        update settlement.settlement_line set status = :status, superseded_by_statement_id = :by
                        where id = :id
                        """).param("status", status).param("by", supersededBy).param("id", line).update();
    }

    private boolean termsAccepted(String termsSql, String terms) {
        return owner().sql("select settlement.contract_terms_valid(" + termsSql + ", 'EGP')")
                .param("terms", terms).query(Boolean.class).single();
    }

    private Map<String, Object> lag(UUID provider) {
        return asStaff(seed, entity, () -> jdbc.sql("""
                        select sample_size, p50_bd, p90_bd, source, contract_id, expected_lag_bd, grace_bd,
                               threshold_bd, as_of_date::text as as_of_date
                        from settlement.v_provider_lag where provider_party_id = :p
                        """).param("p", provider).query().singleRow());
    }

    private static boolean privilege(String relation, String privilege) {
        return owner().sql("select has_table_privilege('mizan_app', cast(:r as regclass), :p)")
                .param("r", relation).param("p", privilege).query(Boolean.class).single();
    }

    private static Map<String, Long> counts(UUID tenantId) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : TABLES) {
            counts.put(table, owner().sql("select count(*) from settlement." + table + " where tenant_id = :t")
                    .param("t", tenantId).query(Long.class).single());
        }
        return counts;
    }

    private void cloneAsCloner(UUID seedId, UUID target) {
        TestcontainersConfiguration.clonerJdbc().sql("select platform_clone_tenant(:seed, :target, :name)")
                .param("seed", seedId).param("target", target).param("name", "Settlement clone " + target)
                .query().singleValue();
    }

    private <T> T asStaff(UUID tenantId, UUID entityId, java.util.function.Supplier<T> work) {
        return inScope(transactions, tenantId, PrincipalKind.STAFF, List.of(entityId), status -> work.get());
    }
}
