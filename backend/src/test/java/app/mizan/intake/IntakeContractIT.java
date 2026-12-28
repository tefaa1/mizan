package app.mizan.intake;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.inTenant;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import app.mizan.TestcontainersConfiguration;
import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.template.FileFormat;
import app.mizan.intake.internal.template.TemplateSource;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Intake's database contract (docs/spec/intake.md sections 3 and 13.2): V40 is applied, the SQL views carry SPEC 4.4's columns,
 * every intake relation is fenced by row-level security, the application cannot rewrite lines or delete anything, the
 * closed value lists of the tables match the Java enums, and cloning a SEED tenant copies every intake row with
 * remapped ids.
 */
@PlatformDataTest
class IntakeContractIT {

    static final List<String> TABLES = List.of("import_file", "import_template", "statement", "statement_line");
    static final Set<String> ENTITY_OWNED = Set.of("import_file", "statement", "statement_line");
    static final List<String> VIEWS = List.of("v_import_file", "v_statement", "v_statement_line");

    /** Columns of the views: tenancy, then SPEC 4.4's list in order, then the documented additions. */
    static final Map<String, List<String>> VIEW_COLUMNS = Map.of(
            "v_import_file", List.of("id", "tenant_id", "entity_id", "file_name", "sha256_hex", "kind",
                    "counterparty_party_id", "state", "template_id", "template_version", "oracle_method", "row_count",
                    "uploaded_by", "uploaded_at", "document_id",
                    // R3 (V49_9)
                    "ai_draft_state"),
            "v_statement", List.of("id", "tenant_id", "entity_id", "import_file_id", "kind", "counterparty_party_id",
                    "statement_ref", "statement_key", "period_start", "period_end", "statement_date", "revision",
                    "supersedes_statement_id", "state", "oracle_method", "currency", "opening_balance_minor",
                    "closing_balance_minor", "declared_net_minor", "computed_net_minor", "line_count",
                    // additions beyond SPEC 4.4
                    "account_ref", "lines_hash", "published_at",
                    // R2a (V49_3)
                    "declared_totals", "computed_totals"),
            "v_statement_line", List.of("id", "tenant_id", "entity_id", "statement_id", "line_no", "line_type",
                    "txn_date", "value_date", "reference", "reference_normalized", "awb", "awb_normalized",
                    "carrier_code", "amount_minor", "currency", "description", "description_normalized", "payload",
                    // additions beyond SPEC 4.4
                    "line_key", "line_hash", "source_row"));

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Test
    void theIntakeMigrationIsApplied() {
        assertThat(owner().sql("select success from flyway_schema_history where version = '40'")
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void theViewsCarryTheSpecColumns() {
        for (String view : VIEWS) {
            List<String> columns = owner().sql("""
                            select column_name from information_schema.columns
                            where table_schema = 'intake' and table_name = :view
                            order by ordinal_position
                            """)
                    .param("view", view).query(String.class).list();
            assertThat(columns).as(view).containsExactlyElementsOf(VIEW_COLUMNS.get(view));
        }
        List<String> notBigint = owner().sql("""
                        select table_name || '.' || column_name from information_schema.columns
                        where table_schema = 'intake' and column_name like '%\\_minor' and data_type <> 'bigint'
                        """)
                .query(String.class).list();
        assertThat(notBigint).as("money columns are bigint minor units").isEmpty();
    }

    @Test
    void everyIntakeRelationIsFencedByRowLevelSecurity() {
        record Fence(String name, String kind, boolean rls, boolean forced, boolean tenantPolicy, boolean entityPolicy,
                boolean securityInvoker) {
        }
        List<Fence> fences = owner().sql("""
                        select c.relname as name,
                               case when c.relkind = 'v' then 'view' else 'table' end as kind,
                               c.relrowsecurity as rls,
                               c.relforcerowsecurity as forced,
                               exists (select 1 from pg_policy p
                                       where p.polrelid = c.oid and p.polname = 'tenant_isolation' and p.polpermissive)
                                   as tenant_policy,
                               exists (select 1 from pg_policy p
                                       where p.polrelid = c.oid and p.polname = 'entity_scope' and not p.polpermissive)
                                   as entity_policy,
                               exists (select 1 from unnest(c.reloptions) o
                                       where lower(o) in ('security_invoker=true', 'security_invoker=on',
                                                          'security_invoker=1', 'security_invoker=yes'))
                                   as security_invoker
                        from pg_class c
                        join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname = 'intake' and c.relkind in ('r', 'p', 'v', 'm', 'f')
                        order by c.relname
                        """)
                .query((rs, n) -> new Fence(rs.getString("name"), rs.getString("kind"), rs.getBoolean("rls"),
                        rs.getBoolean("forced"), rs.getBoolean("tenant_policy"), rs.getBoolean("entity_policy"),
                        rs.getBoolean("security_invoker")))
                .list();

        List<String> expected = new ArrayList<>(TABLES);
        expected.addAll(VIEWS);
        assertThat(fences).extracting(Fence::name).containsExactlyInAnyOrderElementsOf(expected);
        for (Fence fence : fences) {
            if (fence.kind().equals("view")) {
                assertThat(fence.securityInvoker()).as(fence.name() + " is security_invoker").isTrue();
            } else {
                assertThat(fence.rls()).as(fence.name() + " has RLS").isTrue();
                assertThat(fence.forced()).as(fence.name() + " forces RLS").isTrue();
                assertThat(fence.tenantPolicy()).as(fence.name() + " has the tenant policy").isTrue();
                assertThat(fence.entityPolicy()).as(fence.name() + " has the entity policy")
                        .isEqualTo(ENTITY_OWNED.contains(fence.name()));
            }
        }
    }

    @Test
    void theApplicationNeverDeletesAndNeverRewritesLines() {
        for (String table : TABLES) {
            String name = "intake." + table;
            assertThat(privilege(name, "SELECT")).as(name + " SELECT").isTrue();
            assertThat(privilege(name, "INSERT")).as(name + " INSERT").isTrue();
            assertThat(privilege(name, "DELETE")).as(name + " DELETE").isFalse();
            assertThat(privilege(name, "TRUNCATE")).as(name + " TRUNCATE").isFalse();
            assertThat(privilege(name, "UPDATE")).as(name + " UPDATE").isEqualTo(!table.equals("statement_line"));
        }
        for (String view : VIEWS) {
            String name = "intake." + view;
            assertThat(privilege(name, "SELECT")).as(name + " SELECT").isTrue();
            assertThat(privilege(name, "INSERT")).as(name + " INSERT").isFalse();
            assertThat(privilege(name, "UPDATE")).as(name + " UPDATE").isFalse();
            assertThat(privilege(name, "DELETE")).as(name + " DELETE").isFalse();
        }
    }

    @Test
    void theClosedValueListsMatchTheJavaEnums() {
        Map<String, Set<String>> expected = new LinkedHashMap<>();
        expected.put("import_template.kind", names(StatementKind.values()));
        expected.put("import_template.format", names(FileFormat.values()));
        expected.put("import_template.state", names(TemplateState.values()));
        expected.put("import_template.source", names(TemplateSource.values()));
        expected.put("import_template.preview_outcome", Set.of("VERIFIED", "UNVERIFIED", "REJECTED"));
        expected.put("import_template.preview_oracle_method", names(OracleMethod.values()));
        expected.put("import_file.format", names(FileFormat.values()));
        expected.put("import_file.kind", names(StatementKind.values()));
        expected.put("import_file.state", names(ImportFileState.values()));
        expected.put("import_file.oracle_method", names(OracleMethod.values()));
        expected.put("import_file.reject_reason", names(RejectReason.values()));
        expected.put("statement.kind", names(StatementKind.values()));
        expected.put("statement.state", names(StatementState.values()));
        expected.put("statement.oracle_method", names(OracleMethod.values()));
        expected.put("statement_line.line_type", names(LineType.values()));
        expected.forEach((column, values) -> {
            String[] parts = column.split("\\.");
            assertThat(checkValues(parts[0], parts[0] + "_" + parts[1] + "_check")).as(column)
                    .isEqualTo(new TreeSet<>(values));
        });
        Set<String> withoutCounterparty = Arrays.stream(StatementKind.values())
                .filter(kind -> !kind.requiresCounterparty()).map(Enum::name)
                .collect(Collectors.toCollection(TreeSet::new));
        assertThat(checkValues("statement", "statement_counterparty_check")).isEqualTo(withoutCounterparty);
    }

    @Test
    void theCloneStepsAreRegisteredAfterThePlatformSteps() {
        assertThat(owner().sql("select ordinal, clone_fn from tenant_clone_step where module = 'intake' order by ordinal")
                .query((rs, n) -> tuple(rs.getInt(1), rs.getString(2))).list())
                .containsExactly(
                        tuple(4000, "clone_intake_import_template"),
                        tuple(4010, "clone_intake_import_file"),
                        tuple(4020, "clone_intake_statement"),
                        tuple(4030, "clone_intake_statement_line"));
        assertThat(owner().sql("select max(ordinal) from tenant_clone_step where module = 'platform'")
                .query(Integer.class).single()).isLessThan(4000);
    }

    @Test
    void cloningASeedCopiesEveryIntakeRowWithRemappedIds() {
        Seed seed = createSeed();
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);

        // In the seed: the views hide the PENDING revision 2 and its line; tenant-only sessions see templates only.
        List<Long> seedViews = asSystem(transactions, seed.tenant(), status -> List.of(
                count("intake.v_import_file"), count("intake.v_statement"), count("intake.v_statement_line")));
        assertThat(seedViews).containsExactly(2L, 1L, 1L);
        List<Long> tenantOnly = inTenant(transactions, seed.tenant(), status -> List.of(
                count("intake.import_template"), count("intake.import_file"), count("intake.statement")));
        assertThat(tenantOnly).containsExactly(1L, 0L, 0L);

        UUID sandbox = Ids.newId();
        TestcontainersConfiguration.clonerJdbc().sql("select platform_clone_tenant(:seed, :target, :name)")
                .param("seed", seed.tenant()).param("target", sandbox).param("name", "Intake sandbox")
                .query().singleValue();

        for (String table : TABLES) {
            assertThat(ownerCount("intake." + table, sandbox)).as(table)
                    .isEqualTo(ownerCount("intake." + table, seed.tenant()))
                    .isPositive();
        }
        assertThat(owner().sql("""
                        select family_id, author_id, activated_by, counterparty_party_id, preview_import_file_id
                        from intake.import_template where id = :id
                        """)
                .param("id", Ids.remap(seed.template(), sandbox))
                .query((rs, n) -> List.of(rs.getObject(1), rs.getObject(2), rs.getObject(3), rs.getObject(4),
                        rs.getObject(5)))
                .single())
                .containsExactly(Ids.remap(seed.template(), sandbox), Ids.remap(seed.analyst(), sandbox),
                        Ids.remap(seed.manager(), sandbox), Ids.remap(seed.courier(), sandbox),
                        Ids.remap(seed.file1(), sandbox));
        assertThat(owner().sql("""
                        select entity_id, document_id, template_id, uploaded_by, counterparty_party_id
                        from intake.import_file where id = :id
                        """)
                .param("id", Ids.remap(seed.file2(), sandbox))
                .query((rs, n) -> List.of(rs.getObject(1), rs.getObject(2), rs.getObject(3), rs.getObject(4),
                        rs.getObject(5)))
                .single())
                .containsExactly(Ids.remap(seed.entity(), sandbox), Ids.remap(seed.document2(), sandbox),
                        Ids.remap(seed.template(), sandbox), Ids.remap(seed.analyst(), sandbox),
                        Ids.remap(seed.courier(), sandbox));
        assertThat(owner().sql("""
                        select import_file_id, supersedes_statement_id, entity_id, state
                        from intake.statement where id = :id
                        """)
                .param("id", Ids.remap(seed.revision2(), sandbox))
                .query((rs, n) -> List.of(rs.getObject(1), rs.getObject(2), rs.getObject(3), rs.getObject(4)))
                .single())
                .containsExactly(Ids.remap(seed.file2(), sandbox), Ids.remap(seed.revision1(), sandbox),
                        Ids.remap(seed.entity(), sandbox), "PENDING");
        assertThat(owner().sql("select statement_id, payload from intake.statement_line where id = :id")
                .param("id", Ids.remap(seed.line1(), sandbox))
                .query((rs, n) -> List.of(rs.getObject(1), rs.getString(2)))
                .single())
                .containsExactly(Ids.remap(seed.revision1(), sandbox),
                        owner().sql("select payload::text from intake.statement_line where id = :id")
                                .param("id", seed.line1()).query(String.class).single());

        // The sandbox sees its copy through the views, and deleting it removes every intake row.
        List<Long> sandboxViews = asSystem(transactions, sandbox, status -> List.of(
                count("intake.v_import_file"), count("intake.v_statement"), count("intake.v_statement_line")));
        assertThat(sandboxViews).containsExactly(2L, 1L, 1L);
        TestcontainersConfiguration.clonerJdbc().sql("select platform_delete_tenant(:id)")
                .param("id", sandbox).query().singleValue();
        for (String table : TABLES) {
            assertThat(ownerCount("intake." + table, sandbox)).as(table).isZero();
        }
    }

    // --- seed --------------------------------------------------------------------------------------------------------

    /**
     * A SEED tenant with one entity, an ACTIVE remittance template, and two files of the same business key: revision 1
     * PUBLISHED with one line, revision 2 PENDING (waiting for a spot check) with one line.
     */
    record Seed(UUID tenant, UUID entity, UUID analyst, UUID manager, UUID courier, UUID template, UUID file1,
            UUID file2, UUID document2, UUID revision1, UUID revision2, UUID line1) {
    }

    private Seed createSeed() {
        UUID tenant = createTenant("Intake seed", "SEED", "{\"currency\": \"EGP\"}");
        UUID entity = createEntity(tenant, "EG01");
        UUID analyst = createUser(tenant, "analyst", "Ali Analyst");
        UUID manager = createUser(tenant, "finance_manager", "Mona Manager");
        UUID courier = Ids.newId();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar)
                        values (:id, :t, 'PROVIDER', 'SWIFT', 'Swift Courier', 'سويفت')
                        """)
                .param("id", courier).param("t", tenant).update();
        UUID document1 = document(tenant, entity, manager, "swift-statement-2026-10.csv");
        UUID document2 = document(tenant, entity, manager, "swift-statement-2026-10-rev2.csv");
        Instant at = Instant.parse("2026-11-02T08:00:00Z");
        String fingerprint = hex(sha256("Statement No|Statement Date|AWB".getBytes(StandardCharsets.UTF_8)));

        UUID template = Ids.newId();
        UUID file1 = Ids.newId();
        owner().sql("""
                        insert into intake.import_template (id, tenant_id, family_id, template_version, name, kind,
                            counterparty_party_id, format, fingerprint, dsl, state, source, author_id, activated_by,
                            activated_at, preview_import_file_id, preview_outcome, preview_oracle_method, previewed_at,
                            preview_report, created_at, updated_at)
                        values (:id, :t, :id, 1, 'Swift Courier CSV', 'REMITTANCE', :courier, 'CSV', :fp,
                                '{"dslVersion": 1, "format": "CSV"}', 'ACTIVE', 'SEED', :analyst, :manager, :at,
                                :file1, 'VERIFIED', 'SUMMARY_TOTALS', :at, '{"rowCount": 1}', :at, :at)
                        """)
                .param("id", template).param("t", tenant).param("courier", courier).param("fp", fingerprint)
                .param("analyst", analyst).param("manager", manager).param("at", java.sql.Timestamp.from(at))
                .param("file1", file1).update();
        insertFile(file1, tenant, entity, document1, template, "swift-statement-2026-10.csv", "PUBLISHED", analyst,
                courier, at, "SUMMARY_TOTALS");
        UUID file2 = Ids.newId();
        insertFile(file2, tenant, entity, document2, template, "swift-statement-2026-10-rev2.csv", "UNVERIFIED",
                analyst, courier, at, "ROW_IDENTITY");

        UUID revision1 = Ids.newId();
        UUID revision2 = Ids.newId();
        insertStatement(revision1, tenant, entity, file1, courier, 1, null, "POSTED", "SUMMARY_TOTALS", at, at);
        insertStatement(revision2, tenant, entity, file2, courier, 2, revision1, "PENDING", "ROW_IDENTITY", null, at);
        UUID line1 = insertLine(tenant, entity, revision1, at);
        insertLine(tenant, entity, revision2, at);
        return new Seed(tenant, entity, analyst, manager, courier, template, file1, file2, document2, revision1,
                revision2, line1);
    }

    private static UUID document(UUID tenant, UUID entity, UUID createdBy, String fileName) {
        byte[] content = (fileName + " " + tenant).getBytes(StandardCharsets.UTF_8);
        byte[] sha = sha256(content);
        owner().sql("""
                        insert into document_blob (sha256, bytes, size_bytes) values (:sha, :bytes, :size)
                        on conflict do nothing
                        """)
                .param("sha", sha).param("bytes", content).param("size", content.length).update();
        UUID id = Ids.newId();
        owner().sql("""
                        insert into document (id, tenant_id, entity_id, kind, subject_type, file_name, content_type,
                                              size_bytes, sha256, created_by)
                        values (:id, :t, :e, 'UPLOAD', 'intake.import_file', :name, 'text/csv', :size, :sha, :user)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("name", fileName)
                .param("size", content.length).param("sha", sha).param("user", createdBy).update();
        return id;
    }

    private static void insertFile(UUID id, UUID tenant, UUID entity, UUID document, UUID template, String fileName,
            String state, UUID uploadedBy, UUID courier, Instant at, String oracleMethod) {
        owner().sql("""
                        insert into intake.import_file (id, tenant_id, entity_id, file_name, content_type, size_bytes,
                            sha256, document_id, format, kind, counterparty_party_id, fingerprint, state, template_id,
                            template_version, oracle_method, oracle_report, row_count, uploaded_by, uploaded_at,
                            state_changed_at)
                        values (:id, :t, :e, :name, 'text/csv', 120, :sha, :document, 'CSV', 'REMITTANCE', :courier,
                                :fp, :state, :template, 1, :oracle, '{"outcome": "VERIFIED"}', 1, :user, :at, :at)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("name", fileName)
                .param("sha", sha256(fileName.getBytes(StandardCharsets.UTF_8))).param("document", document)
                .param("courier", courier).param("fp", hex(sha256(new byte[] {1})))
                .param("state", state).param("template", template).param("oracle", oracleMethod)
                .param("user", uploadedBy).param("at", java.sql.Timestamp.from(at)).update();
    }

    private static void insertStatement(UUID id, UUID tenant, UUID entity, UUID file, UUID courier, int revision,
            UUID supersedes, String state, String oracleMethod, Instant publishedAt, Instant at) {
        owner().sql("""
                        insert into intake.statement (id, tenant_id, entity_id, import_file_id, kind,
                            counterparty_party_id, statement_ref, statement_key, period_start, period_end,
                            statement_date, revision, supersedes_statement_id, state, oracle_method, currency,
                            declared_net_minor, computed_net_minor, line_count, declared_totals, computed_totals,
                            lines_hash, published_at, state_changed_at, created_at)
                        values (:id, :t, :e, :file, 'REMITTANCE', :courier, 'SWF-2026-10', 'SWIFT:SWF-2026-10',
                                date '2026-10-01', date '2026-10-31', date '2026-11-02', :revision, :supersedes, :state,
                                :oracle, 'EGP', 125050, 125050, 1, '{"NET_TOTAL": 125050}', '{"NET_TOTAL": 125050}',
                                :hash, :published, :at, :at)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("file", file)
                .param("courier", courier).param("revision", revision).param("supersedes", supersedes)
                .param("state", state).param("oracle", oracleMethod)
                .param("hash", hex(sha256(id.toString().getBytes(StandardCharsets.UTF_8))))
                .param("published", publishedAt == null ? null : java.sql.Timestamp.from(publishedAt))
                .param("at", java.sql.Timestamp.from(at)).update();
    }

    private static UUID insertLine(UUID tenant, UUID entity, UUID statement, Instant at) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into intake.statement_line (id, tenant_id, entity_id, statement_id, line_no, line_type,
                            line_key, line_hash, source_row, txn_date, reference, reference_normalized, awb,
                            awb_normalized, amount_minor, currency, payload, created_at)
                        values (:id, :t, :e, :statement, 1, 'PARCEL', 'AWB:SWF1000001', :hash, 2,
                                date '2026-10-05', 'SB-10001', 'SB10001', 'SWF1000001', 'SWF1000001', 125050, 'EGP',
                                cast(:payload as jsonb), :at)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("statement", statement)
                .param("hash", hex(sha256(id.toString().getBytes(StandardCharsets.UTF_8))))
                .param("payload", """
                        {"kind": "REMITTANCE", "lineNo": 1, "lineType": "PARCEL", "awb": "SWF1000001", "orderNumber": "SB-10001",
                         "currency": "EGP", "codMinor": 130000, "netMinor": 125050}
                        """)
                .param("at", java.sql.Timestamp.from(at)).update();
        return id;
    }

    // --- helpers -----------------------------------------------------------------------------------------------------

    private long count(String relation) {
        return jdbc.sql("select count(*) from " + relation).query(Long.class).single();
    }

    private static long ownerCount(String table, UUID tenant) {
        return owner().sql("select count(*) from " + table + " where tenant_id = :t").param("t", tenant)
                .query(Long.class).single();
    }

    private static boolean privilege(String relation, String privilege) {
        return owner().sql("select has_table_privilege('mizan_app', cast(:relation as regclass), :privilege)")
                .param("relation", relation).param("privilege", privilege).query(Boolean.class).single();
    }

    /** The quoted values of a check constraint of an intake table. */
    private static Set<String> checkValues(String table, String constraint) {
        String definition = owner().sql("""
                        select pg_get_constraintdef(c.oid) from pg_constraint c
                        where c.conrelid = cast(:table as regclass) and c.conname = :constraint and c.contype = 'c'
                        """)
                .param("table", "intake." + table).param("constraint", constraint).query(String.class).single();
        Set<String> values = new TreeSet<>();
        Matcher matcher = Pattern.compile("'([A-Z0-9_]+)'::text").matcher(definition);
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        return values;
    }

    private static Set<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).collect(Collectors.toCollection(TreeSet::new));
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
