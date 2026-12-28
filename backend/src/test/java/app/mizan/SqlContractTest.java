package app.mizan;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * SPEC 1.2 rule 1 (SQL contracts), checked on the sources: migrations ({@code src/main/resources/db/migration/*.sql})
 * and SQL in Java string literals ({@code src/main/java/**}).
 *
 * <ul>
 *   <li>SQL of one owner references another owner's schema only through its views ({@code <schema>.v_*}) and
 *       functions ({@code <schema>.fn_*}), never a base table (also no cross-schema foreign keys, rule 2). Platform
 *       tables in {@code public} are shared and unqualified, so they never count.</li>
 *   <li>Business-schema SQL (every owner but the platform) never reads the database clock ({@code now()},
 *       {@code current_date}, {@code current_timestamp}, {@code localtimestamp}): business dates are the bind
 *       parameter {@code :today}, real timestamps come from Java. Column defaults in DDL ({@code default now()}) are
 *       real timestamps and allowed.</li>
 * </ul>
 *
 * <p>Owners follow docs/spec/lanes.md section 3: a migration by its version range, a repeatable migration
 * ({@code R__<lane>_<topic>.sql}, for views that read the views of modules migrated later) by the lane in its name, a
 * Java file by its top-level package. The ledger lane's schemas ({@code ledger}, {@code posting}, {@code tax}) count
 * as one owner. Java literals are checked only when they look like SQL, so job types such as
 * {@code "disputes.detect"} are not mistaken for table references.
 */
class SqlContractTest {

    /** Owner to the schemas it owns. */
    static final Map<String, Set<String>> SCHEMAS = Map.ofEntries(
            Map.entry("platform", Set.of("public")),
            Map.entry("ledger", Set.of("ledger", "posting", "tax")),
            Map.entry("commerce", Set.of("commerce")),
            Map.entry("intake", Set.of("intake")),
            Map.entry("settlement", Set.of("settlement")),
            Map.entry("banking", Set.of("banking")),
            Map.entry("disputes", Set.of("disputes")),
            Map.entry("reporting", Set.of("reporting")),
            Map.entry("seed", Set.of("seed")),
            Map.entry("payables", Set.of("payables")),
            Map.entry("tax", Set.of("tax")),
            Map.entry("close", Set.of("close")),
            Map.entry("treasury", Set.of("treasury")),
            Map.entry("profit", Set.of("profit")),
            Map.entry("ai", Set.of("ai")));

    /** Top-level Java package to owner. */
    static final Map<String, String> PACKAGES = Map.ofEntries(
            Map.entry("platform", "platform"),
            Map.entry("ledger", "ledger"),
            Map.entry("postingrules", "ledger"),
            Map.entry("tax", "tax"),
            Map.entry("commerce", "commerce"),
            Map.entry("intake", "intake"),
            Map.entry("settlement", "settlement"),
            Map.entry("banking", "banking"),
            Map.entry("disputes", "disputes"),
            Map.entry("reporting", "reporting"),
            Map.entry("seed", "seed"),
            Map.entry("payables", "payables"),
            Map.entry("close", "close"),
            Map.entry("treasury", "treasury"),
            Map.entry("profitability", "profit"),
            Map.entry("ai", "ai"));

    private static final String BUSINESS_SCHEMAS = "ledger|posting|tax|commerce|intake|settlement|banking|disputes"
            + "|reporting|seed|payables|close|treasury|profit|ai";
    private static final Pattern TABLE_REFERENCE = Pattern.compile("(?i)\\b(?:from|join|into|update|table|references"
            + "|only|lateral|exists)\\s+(" + BUSINESS_SCHEMAS + ")\\s*\\.\\s*\"?([a-z_][a-z0-9_]*)");
    private static final Pattern FUNCTION_REFERENCE = Pattern.compile("(?i)\\b(" + BUSINESS_SCHEMAS
            + ")\\s*\\.\\s*\"?([a-z_][a-z0-9_]*)\"?\\s*\\(");
    private static final Pattern CLOCK = Pattern.compile(
            "(?i)(\\bdefault\\s+)?\\b(now\\s*\\(\\s*\\)|current_date\\b|current_timestamp\\b|localtimestamp\\b)");
    private static final Pattern LOOKS_LIKE_SQL = Pattern.compile(
            "(?is).*\\b(select\\s.+\\sfrom|insert\\s+into|update\\s+\\S+\\s+set|delete\\s+from|create\\s+(or\\s+replace\\s+)?"
                    + "(table|view|function|index|trigger)|alter\\s+table|with\\s+\\w+\\s+as\\s*\\()\\b.*");
    private static final Pattern MIGRATION = Pattern.compile("V(\\d+)(?:_\\d+)*__.+\\.sql");
    private static final Pattern REPEATABLE = Pattern.compile("R__([a-z]+)_.+\\.sql");

    @Test
    void migrationsAndJavaSqlRespectTheContracts() {
        List<String> violations = new ArrayList<>();
        Path migrations = Path.of("src/main/resources/db/migration");
        for (Path file : files(migrations, ".sql")) {
            String owner = migrationOwner(file.getFileName().toString());
            if (owner == null) {
                violations.add(file.getFileName() + ": outside every lane's migration range (lanes.md section 3)");
                continue;
            }
            violations.addAll(check(owner, file.getFileName().toString(), stripSql(read(file))));
        }
        Path java = Path.of("src/main/java");
        for (Path file : files(java, ".java")) {
            String owner = javaOwner(java.relativize(file));
            for (String literal : stringLiterals(read(file))) {
                if (LOOKS_LIKE_SQL.matcher(literal).matches()) {
                    violations.addAll(check(owner, java.relativize(file).toString(), stripSql(literal)));
                }
            }
        }
        assertThat(violations).as("SQL contract violations (SPEC 1.2)").isEmpty();
    }

    @Test
    void theCheckCatchesBaseTablesOfOtherModulesAndTheDatabaseClock() {
        assertThat(check("commerce", "t", "select * from ledger.journal j")).hasSize(1);
        assertThat(check("commerce", "t", "select * from ledger.v_open_item o join disputes.v_exception e on true"))
                .isEmpty();
        assertThat(check("reporting", "t", "select ledger.fn_invariant_report()")).isEmpty();
        assertThat(check("reporting", "t", "select ledger.post_events(:id)")).hasSize(1);
        assertThat(check("ledger", "t", "insert into ledger.journal (id) select id from posting.posting_ruleset"))
                .isEmpty();
        assertThat(check("banking", "t", "create table banking.x (y uuid references commerce.sales_order (id))"))
                .hasSize(1);
        assertThat(check("platform", "t", "update tenant set last_active_at = now()")).isEmpty();
        assertThat(check("intake", "t", "update intake.import_file set parsed_at = now()")).hasSize(1);
        assertThat(check("intake", "t", "select * from intake.statement where value_date <= current_date")).hasSize(1);
        assertThat(check("intake", "t", "create table intake.y (created_at timestamptz not null default now())"))
                .isEmpty();
        assertThat(check("intake", "t", stripSql("-- reads ledger.journal\nselect 'ledger.journal', now()::text")))
                .as("comments and quoted text are ignored, the clock is not").hasSize(1);
        assertThat(LOOKS_LIKE_SQL.matcher("disputes.detect").matches()).isFalse();
        assertThat(LOOKS_LIKE_SQL.matcher("select id from commerce.shipment").matches()).isTrue();
    }

    @Test
    void stringLiteralsIncludeTextBlocksAndSkipComments() {
        String source = """
                class X {
                    // "select * from ledger.journal" in a comment
                    String a = "select 1 from commerce.v_order";
                    char c = '"';
                    String b = \"""
                            select *
                            from intake.statement
                            \""";
                    /* "not a literal" */
                    String d = "escaped \\" quote";
                }
                """;

        List<String> literals = stringLiterals(source);

        assertThat(literals).hasSize(3);
        assertThat(literals.get(0)).isEqualTo("select 1 from commerce.v_order");
        assertThat(literals.get(1)).contains("from intake.statement");
        assertThat(literals.get(2)).isEqualTo("escaped \\\" quote");
    }

    @Test
    void migrationsBelongToTheirLanesRange() {
        assertThat(migrationOwner("V0_1__extensions.sql")).isEqualTo("platform");
        assertThat(migrationOwner("V6__platform_services.sql")).isEqualTo("platform");
        assertThat(migrationOwner("V12__ledger.sql")).isEqualTo("ledger");
        assertThat(migrationOwner("V75__disputes.sql")).isEqualTo("disputes");
        assertThat(migrationOwner("V163__platform_late.sql")).isEqualTo("platform");
        assertThat(migrationOwner("V120__tax_e_invoice_document.sql")).isEqualTo("tax");
        assertThat(migrationOwner("V170__ai.sql")).isEqualTo("ai");
        assertThat(migrationOwner("V180__nobody.sql")).isNull();
        assertThat(migrationOwner("R__commerce_money_state.sql")).isEqualTo("commerce");
        assertThat(migrationOwner("R__nobody_views.sql")).isNull();
    }

    // --- the check ----------------------------------------------------------------------------------------------------

    static List<String> check(String owner, String source, String sql) {
        Set<String> own = SCHEMAS.get(owner);
        List<String> violations = new ArrayList<>();
        Set<Integer> tableReferences = new java.util.HashSet<>();
        Matcher tables = TABLE_REFERENCE.matcher(sql);
        while (tables.find()) {
            tableReferences.add(tables.start(1));
            String schema = tables.group(1).toLowerCase(Locale.ROOT);
            String object = tables.group(2).toLowerCase(Locale.ROOT);
            if (!own.contains(schema) && !object.startsWith("v_") && !object.startsWith("fn_")) {
                violations.add(source + ": " + owner + " references the base table " + schema + "." + object
                        + " (use a " + schema + ".v_* view)");
            }
        }
        Matcher functions = FUNCTION_REFERENCE.matcher(sql);
        while (functions.find()) {
            if (tableReferences.contains(functions.start(1))) {
                continue; // "references x.y (id)", "insert into x.y (a)": a table, checked above
            }
            String schema = functions.group(1).toLowerCase(Locale.ROOT);
            String object = functions.group(2).toLowerCase(Locale.ROOT);
            if (!own.contains(schema) && !object.startsWith("fn_") && !object.startsWith("v_")) {
                violations.add(source + ": " + owner + " calls " + schema + "." + object
                        + "() (only " + schema + ".fn_* functions are a contract)");
            }
        }
        if (!owner.equals("platform")) {
            Matcher clock = CLOCK.matcher(sql);
            while (clock.find()) {
                if (clock.group(1) == null) {
                    violations.add(source + ": " + owner + " reads the database clock (" + clock.group(2)
                            + "); pass :today or a timestamp from Java");
                }
            }
        }
        return violations;
    }

    static String migrationOwner(String fileName) {
        Matcher repeatable = REPEATABLE.matcher(fileName);
        if (repeatable.matches()) {
            return SCHEMAS.containsKey(repeatable.group(1)) ? repeatable.group(1) : null;
        }
        Matcher matcher = MIGRATION.matcher(fileName);
        if (!matcher.matches()) {
            return null;
        }
        int version = Integer.parseInt(matcher.group(1));
        if (version <= 9 || (version >= 160 && version <= 169)) {
            return "platform";
        }
        Map<Integer, String> ranges = new LinkedHashMap<>();
        ranges.put(10, "ledger");
        ranges.put(20, "ledger");
        ranges.put(30, "commerce");
        ranges.put(40, "intake");
        ranges.put(50, "settlement");
        ranges.put(60, "banking");
        ranges.put(70, "disputes");
        ranges.put(80, "reporting");
        ranges.put(90, "seed");
        if (version < 100) {
            return ranges.get(version / 10 * 10);
        }
        // R2 (docs/spec/r2-integration.md 1.2): payables 100-119, tax 120-129, close 130-139, treasury 140-149,
        // profitability 150-159, ai 170-179
        return version < 120 ? "payables" : version < 130 ? "tax" : version < 140 ? "close" : version < 150 ? "treasury"
                : version < 160 ? "profit" : version >= 170 && version < 180 ? "ai" : null;
    }

    static String javaOwner(Path relative) {
        // app/mizan/<package>/...; root classes (app/mizan/X.java) belong to the platform lane
        if (relative.getNameCount() < 4) {
            return "platform";
        }
        String owner = PACKAGES.get(relative.getName(2).toString());
        return owner == null ? "platform" : owner;
    }

    /** SQL without comments and single-quoted literals (dollar-quoted bodies stay: they are code). */
    static String stripSql(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int i = 0;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
                while (i < sql.length() && sql.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? sql.length() : end + 2;
            } else if (c == '\'') {
                i++;
                while (i < sql.length()) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        break;
                    }
                    i++;
                }
                i++;
                out.append("''");
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /** The contents of the string literals and text blocks of a Java source, comments and char literals skipped. */
    static List<String> stringLiterals(String source) {
        List<String> literals = new ArrayList<>();
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                while (i < n && source.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
            } else if (c == '\'') {
                i++;
                while (i < n && source.charAt(i) != '\'') {
                    i += source.charAt(i) == '\\' ? 2 : 1;
                }
                i++;
            } else if (source.startsWith("\"\"\"", i)) {
                int start = source.indexOf('\n', i + 3) + 1;
                int end = start;
                while (end < n && !(source.startsWith("\"\"\"", end) && source.charAt(end - 1) != '\\')) {
                    end++;
                }
                literals.add(source.substring(start, Math.min(end, n)));
                i = end + 3;
            } else if (c == '"') {
                int start = i + 1;
                int end = start;
                while (end < n && source.charAt(end) != '"') {
                    end += source.charAt(end) == '\\' ? 2 : 1;
                }
                literals.add(source.substring(start, Math.min(end, n)));
                i = end + 1;
            } else {
                i++;
            }
        }
        return literals;
    }

    private static List<Path> files(Path root, String extension) {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(p -> p.toString().endsWith(extension)).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
