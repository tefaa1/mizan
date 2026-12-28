package app.mizan;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.platform.tenancy.PlatformDataTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * The cross-module SQL contract as a whole (SPEC 4.4), checked on the migrated database: every view of the table
 * exists in its owner's schema as a view, carries {@code tenant_id} (and {@code entity_id} unless its rows are
 * tenant-wide), and has the SPEC columns in SPEC order (modules may add columns, never rename or drop them within a
 * release); {@code ledger.fn_account_balances(uuid, date)} is SECURITY INVOKER and returns the SPEC columns. Each
 * module's contract IT checks its own views in more depth; this one keeps the SPEC table and the merged migrations in
 * step.
 *
 * <p>Writes {@code target/artifacts/schema-inventory.json}: the base tables and views of every schema, for the README's
 * table inventory (SPEC 14) and the Proof page.
 */
@PlatformDataTest
class SqlViewContractIT {

    static final Path ARTIFACT = Path.of("target", "artifacts", "schema-inventory.json");

    /** SPEC 4.4, verbatim: view to its columns beyond tenant_id/entity_id. */
    static final Map<String, List<String>> SPEC_VIEWS = specViews();

    /** SPEC 4.4 views whose rows are tenant-wide (no entity_id): none in R1. */
    static final Set<String> TENANT_WIDE_VIEWS = Set.of();

    /** The business schemas (SPEC 1.1) and the platform's. */
    static final List<String> SCHEMAS = List.of("public", "ledger", "posting", "tax", "commerce", "intake",
            "settlement", "banking", "disputes", "reporting", "payables", "close", "treasury", "profit", "ai");

    private static Map<String, List<String>> specViews() {
        Map<String, List<String>> views = new LinkedHashMap<>();
        views.put("ledger.v_account", List.of("id", "code", "system_key", "name_en", "name_ar", "type", "normal_side",
                "is_control", "parent_id", "is_postable"));
        views.put("ledger.v_fiscal_period", List.of("id", "code", "kind", "start_date", "end_date", "status"));
        views.put("ledger.v_journal", List.of("id", "number", "document_date", "period_id", "period_code", "late",
                "source_module", "source_type", "source_id", "business_event_id", "generation", "reverses_journal_id",
                "reversed_by_journal_id", "description", "created_at"));
        views.put("ledger.v_posting", List.of("id", "journal_id", "line_no", "account_id", "account_code",
                "txn_currency", "txn_amount_minor", "functional_amount_minor", "open_item_key", "document_date",
                "period_id"));
        views.put("ledger.v_open_item", List.of("id", "account_id", "account_code", "account_system_key", "item_key",
                "key_prefix", "side", "balance_minor", "original_minor", "currency", "party_id", "opened_on",
                "last_movement_on", "closed_on"));
        views.put("ledger.v_business_event", List.of("id", "event_type", "event_key", "document_date",
                "source_module", "source_type", "source_id", "status", "attempts", "last_error", "journal_id",
                "created_at"));
        views.put("commerce.v_order", List.of("id", "order_number", "external_id", "channel", "ordered_at",
                "payment_method", "currency", "total_minor", "status", "reference_only"));
        views.put("commerce.v_shipment", List.of("id", "order_id", "order_number", "awb", "awb_normalized",
                "provider_party_id", "carrier_party_id", "kind", "status", "money_state", "expected_cod_minor",
                "final_cod_minor", "declared_weight_grams", "zone", "picked_up_on", "out_for_delivery_on",
                "delivered_on", "returned_on", "reference_only", "currency"));
        views.put("commerce.v_shipment_line", List.of("shipment_id", "order_line_id", "sku", "qty", "delivered_qty",
                "gross_minor", "unit_cost_minor"));
        views.put("commerce.v_cod_change", List.of("shipment_id", "seq", "source", "old_minor", "new_minor",
                "changed_at", "before_out_for_delivery"));
        views.put("intake.v_import_file", List.of("id", "file_name", "sha256_hex", "kind", "counterparty_party_id",
                "state", "template_id", "template_version", "oracle_method", "row_count", "uploaded_by", "uploaded_at",
                "document_id"));
        views.put("intake.v_statement", List.of("id", "import_file_id", "kind", "counterparty_party_id",
                "statement_ref", "statement_key", "period_start", "period_end", "statement_date", "revision",
                "supersedes_statement_id", "state", "oracle_method", "currency", "opening_balance_minor",
                "closing_balance_minor", "declared_net_minor", "computed_net_minor", "line_count"));
        views.put("intake.v_statement_line", List.of("id", "statement_id", "line_no", "line_type", "txn_date",
                "value_date", "reference", "reference_normalized", "awb", "awb_normalized", "carrier_code",
                "amount_minor", "currency", "description", "description_normalized", "payload"));
        views.put("settlement.v_contract_terms", List.of("provider_party_id", "provider_code", "provider_kind",
                "contract_id", "version", "effective_from", "effective_to", "currency", "tolerance_minor",
                "tolerance_bp", "rounding_mode", "rounding_level", "expected_lag_bd", "grace_bd", "claim_windows",
                "liability_rule", "response_time_bd", "calendar_id"));
        views.put("settlement.v_settlement_line", List.of("id", "statement_id", "statement_line_id", "shipment_id",
                "awb", "carrier_party_id", "match_method", "status", "cod_collected_minor", "expected_cod_minor", "fees",
                "variance_minor", "exception_types"));
        views.put("settlement.v_provider_lag", List.of("provider_party_id", "sample_size", "p50_bd", "p90_bd",
                "source"));
        views.put("banking.v_money_account", List.of("id", "code", "kind", "name", "bank_name", "currency",
                "iban_last4", "ledger_account_id", "opening_balance_minor", "opening_date"));
        views.put("banking.v_bank_line", List.of("id", "money_account_id", "statement_id", "statement_line_id",
                "value_date", "booking_date", "amount_minor", "currency", "narration", "narration_normalized",
                "reference", "state", "category", "match_group_id"));
        views.put("banking.v_match_group", List.of("id", "state", "actor_kind", "strategy", "rule_version",
                "ambiguous", "proposed_by", "approved_by", "proposed_at", "approved_at", "amount_minor",
                "difference_minor"));
        views.put("banking.v_match_item", List.of("match_group_id", "side", "bank_line_id", "open_item_key",
                "amount_minor"));
        views.put("disputes.v_exception", List.of("id", "type", "state", "provider_party_id", "shipment_id", "awb",
                "statement_id", "evidence_key", "exposure_minor", "claimable_minor", "recovered_minor",
                "written_off_minor", "currency", "trigger_date", "deadline_date", "claim_id"));
        views.put("disputes.v_claim", List.of("id", "number", "provider_party_id", "state", "period_start",
                "period_end", "submitted_on", "acknowledged_on", "claimable_minor", "accepted_minor", "recovered_minor",
                "currency"));
        views.put("disputes.v_recovery", List.of("id", "claim_id", "kind", "document_number", "document_date",
                "amount_minor", "allocated_minor", "recorded_on"));
        return views;
    }

    private final JdbcClient owner = TestcontainersConfiguration.ownerJdbc();

    @Test
    void everySpecViewExistsWithItsColumnsInSpecOrder() {
        List<String> violations = new ArrayList<>();
        SPEC_VIEWS.forEach((view, spec) -> {
            String[] name = view.split("\\.");
            List<String> kinds = owner.sql("""
                            select c.relkind::text from pg_class c join pg_namespace n on n.oid = c.relnamespace
                            where n.nspname = :schema and c.relname = :name
                            """).param("schema", name[0]).param("name", name[1]).query(String.class).list();
            if (!kinds.equals(List.of("v"))) {
                violations.add(view + ": not a view (relkind " + kinds + ")");
                return;
            }
            List<String> columns = columns(name[0], name[1]);
            if (!columns.contains("tenant_id")) {
                violations.add(view + ": no tenant_id");
            }
            if (!TENANT_WIDE_VIEWS.contains(view) && !columns.contains("entity_id")) {
                violations.add(view + ": no entity_id");
            }
            List<String> missing = spec.stream().filter(column -> !columns.contains(column)).toList();
            if (!missing.isEmpty()) {
                violations.add(view + ": missing " + missing);
            } else if (!columns.stream().filter(spec::contains).toList().equals(spec)) {
                violations.add(view + ": SPEC columns out of order " + columns);
            }
        });
        assertThat(violations).as("SPEC 4.4 views").isEmpty();
    }

    @Test
    void accountBalancesFunctionHasItsSpecSignature() {
        List<Map<String, Object>> functions = owner.sql("""
                        select pg_get_function_identity_arguments(p.oid) as arguments, p.prosecdef as definer,
                               pg_get_function_result(p.oid) as result
                        from pg_proc p join pg_namespace n on n.oid = p.pronamespace
                        where n.nspname = 'ledger' and p.proname = 'fn_account_balances'
                        """).query().listOfRows();
        assertThat(functions).hasSize(1);
        Map<String, Object> function = functions.getFirst();
        assertThat(function.get("arguments").toString()).matches("\\w+ uuid, \\w+ date");
        assertThat(function.get("definer")).as("SECURITY INVOKER").isEqualTo(false);
        List<String> outputs = owner.sql("""
                        select r.parameter_name from information_schema.routines f
                        join information_schema.parameters r on r.specific_schema = f.specific_schema
                         and r.specific_name = f.specific_name
                        where f.routine_schema = 'ledger' and f.routine_name = 'fn_account_balances'
                          and r.parameter_mode = 'OUT'
                        order by r.ordinal_position
                        """).query(String.class).list();
        assertThat(outputs).as(function.get("result").toString())
                .contains("account_id", "account_code", "debit_minor", "credit_minor", "balance_minor");
    }

    @Test
    void writesTheSchemaInventory() throws IOException {
        Map<String, Object> inventory = new LinkedHashMap<>();
        int tables = 0;
        for (String schema : SCHEMAS) {
            List<String> baseTables = relations(schema, "r", "p");
            baseTables.remove("flyway_schema_history");
            List<String> views = relations(schema, "v");
            tables += baseTables.size();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("tables", baseTables.size());
            entry.put("views", views.size());
            entry.put("tableNames", baseTables);
            entry.put("viewNames", views);
            inventory.put(schema, entry);
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("source", "SqlViewContractIT, the migrated test database (flyway_schema_history not counted)");
        report.put("tables", tables);
        report.put("schemas", inventory);
        Files.createDirectories(ARTIFACT.getParent());
        Files.writeString(ARTIFACT, JsonMapper.builder().build().writerWithDefaultPrettyPrinter()
                .writeValueAsString(report) + "\n");

        Map<String, Integer> perSchema = new TreeMap<>();
        for (String schema : SCHEMAS) {
            perSchema.put(schema, relations(schema, "r", "p").size());
        }
        assertThat(perSchema.get("reporting")).as("reporting owns views only (SPEC 1.1)").isZero();
        assertThat(tables).as("51 tables of R1, the 12 of PRODUCT 10.2 for R2 and the 2 of the ai module (R3)").isEqualTo(65);
    }

    private List<String> columns(String schema, String name) {
        return owner.sql("""
                        select column_name from information_schema.columns
                        where table_schema = :schema and table_name = :name
                        order by ordinal_position
                        """).param("schema", schema).param("name", name).query(String.class).list();
    }

    private List<String> relations(String schema, String... kinds) {
        return new ArrayList<>(owner.sql("""
                        select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname = :schema and c.relkind::text in (:kinds) and not c.relispartition
                        order by c.relname
                        """).param("schema", schema).param("kinds", List.of(kinds)).query(String.class).list());
    }
}
