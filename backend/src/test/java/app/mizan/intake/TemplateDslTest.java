package app.mizan.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.intake.internal.template.CanonicalField;
import app.mizan.intake.internal.template.DeclaredTotal;
import app.mizan.intake.internal.template.FileFormat;
import app.mizan.intake.internal.template.StatementField;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.TemplateDslCodec;
import app.mizan.intake.internal.template.TemplateDslRules;
import app.mizan.intake.internal.template.TemplateManifest;
import app.mizan.intake.internal.template.ValueSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import tools.jackson.core.JacksonException;

/**
 * The template DSL (docs/spec/intake.md section 6): the R1 templates shipped in {@code intake/templates} decode strictly
 * and satisfy the kind rules, the canonical form round-trips, and malformed or wrong-kind templates are refused.
 */
class TemplateDslTest {

    static final List<String> RESOURCES = TemplateManifest.R1_RESOURCES;

    @ParameterizedTest
    @FieldSource("RESOURCES")
    void everyShippedTemplateDecodesAndFitsItsKind(String resource) {
        TemplateManifest manifest = manifest(resource);

        assertThat(manifest.kind().supportedInR1()).isTrue();
        assertThat(TemplateDslRules.check(manifest.kind(), manifest.dsl())).as(resource).isEmpty();
        assertThat(TemplateDslCodec.read(TemplateDslCodec.write(manifest.dsl()))).isEqualTo(manifest.dsl());
        assertThat(manifest.counterpartyCode() == null).as(resource + " counterparty")
                .isEqualTo(!manifest.kind().requiresCounterparty());
    }

    @Test
    void theShippedTemplatesCoverTheGeneratorFiles() {
        List<TemplateManifest> manifests = RESOURCES.stream().map(TemplateDslTest::manifest).toList();
        assertThat(manifests).extracting(TemplateManifest::sampleFile).containsExactly(
                "swift-statement-2026-10.csv", "nile-statement-2026-11-01.xlsx", "nile-statement-2026-11-26.xlsx",
                "shiphub-statement-2026-11-01.xlsx", "pcb-statement-2026-11.xlsx", "dtb-statement-2026-11.mt940",
                "swift-claim-response.csv", "opening-tb.csv", "opening-items-swift-pending-cod.csv",
                "opening-items-swift-remittance-in-transit.csv", "opening-items-bank-balances.csv");
        // The Nile new layout is mapped by hand in the tour; the seed only installs the old one.
        assertThat(manifests).filteredOn(m -> !m.seedInstalls()).extracting(TemplateManifest::sampleFile)
                .containsExactly("nile-statement-2026-11-26.xlsx");
        TemplateManifest nileNew = manifests.get(2);
        assertThat(nileNew.dsl().header().rowCount()).isEqualTo(2);
        assertThat(nileNew.dsl().numbers().sign()).isEqualTo(TemplateDsl.NumberFormat.SignConvention.PARENTHESES);
        assertThat(nileNew.dsl().totals().get(DeclaredTotal.NET_TOTAL))
                .isEqualTo(new ValueSource.Cell("ملخص", "B8"));
    }

    @Test
    void defaultsAreFilledInTheCanonicalForm() {
        TemplateDsl dsl = TemplateDslCodec.read("""
                {"dslVersion": 1, "format": "CSV",
                 "header": {"firstRow": 1, "rowCount": 1}, "data": {"firstRow": 2, "end": "LAST_ROW"},
                 "columns": [{"field": "AWB", "header": ["AWB"]}, {"field": "NET_AMOUNT", "column": "O"}],
                 "statement": {"STATEMENT_REF": {"source": "FILE_NAME", "part": "STEM"}}}
                """);
        assertThat(dsl.numbers()).isEqualTo(TemplateDsl.NumberFormat.DEFAULT);
        assertThat(dsl.dates()).isNotNull();
        assertThat(dsl.columns()).allMatch(binding -> Objects.equals(binding.optional(), Boolean.FALSE));
        assertThat(TemplateDslRules.check(StatementKind.REMITTANCE, dsl)).isEmpty();
        assertThat(TemplateDslCodec.write(dsl).get("numbers").get("thousandsSeparator").asString()).isEqualTo("COMMA");
        assertThat(TemplateDslCodec.write(dsl).propertyNames()).doesNotContain("sheet", "valueMaps", "defaults",
                "currency", "rowFilters", "totals");
    }

    /** The stored form has no null or empty members: it is the form the JSON Schema of intake.md 6.8 describes. */
    @Test
    void theCanonicalFormOmitsNullAndEmptyMembers() {
        TemplateDsl mt940 = TemplateDslCodec.read("""
                {"dslVersion": 1, "format": "MT940", "columns": [], "valueMaps": {}, "sheet": null}
                """);
        assertThat(TemplateDslCodec.write(mt940).propertyNames()).containsExactlyInAnyOrder("dslVersion", "format");
        assertThat(TemplateDslCodec.read(TemplateDslCodec.write(mt940))).isEqualTo(mt940);
    }

    @Test
    void malformedTemplatesAreRefusedWhileDecoding() {
        String base = """
                {"dslVersion": 1, "format": "%s", %s
                 "header": {"firstRow": %d, "rowCount": 1}, "data": {"firstRow": 2, "end": "LAST_ROW"},
                 "columns": [{"field": "AWB", %s}]}
                """;
        // data must start after the header
        assertThatThrownBy(() -> TemplateDslCodec.read(base.formatted("CSV", "", 2, "\"header\": [\"AWB\"]")))
                .isInstanceOf(JacksonException.class);
        // a CSV has no sheet
        assertThatThrownBy(() -> TemplateDslCodec.read(base.formatted("CSV", "\"sheet\": {\"name\": \"S\"},", 1,
                "\"header\": [\"AWB\"]"))).isInstanceOf(JacksonException.class);
        // header text or column letter, exactly one
        assertThatThrownBy(() -> TemplateDslCodec.read(base.formatted("XLSX", "", 1,
                "\"header\": [\"AWB\"], \"column\": \"A\""))).isInstanceOf(JacksonException.class);
        // unknown properties are not part of the closed DSL
        assertThatThrownBy(() -> TemplateDslCodec.read(base.formatted("CSV", "\"script\": \"x\",", 1,
                "\"header\": [\"AWB\"]"))).isInstanceOf(JacksonException.class);
        // MT940 takes no layout
        assertThatThrownBy(() -> TemplateDslCodec.read("""
                {"dslVersion": 1, "format": "MT940", "dates": "DMY"}
                """)).isInstanceOf(JacksonException.class);
        assertThatThrownBy(() -> TemplateDslCodec.read("""
                {"dslVersion": 2, "format": "MT940"}
                """)).isInstanceOf(JacksonException.class);
    }

    @Test
    void theKindRulesNameEveryProblem() {
        TemplateDsl swift = manifest(RESOURCES.getFirst()).dsl();
        assertThat(TemplateDslRules.check(StatementKind.BANK, swift))
                .extracting(TemplateDslRules.Problem::path)
                .contains("columns[0].field", "valueMaps.STATUS", "totals.COD_TOTAL");
        // R2: every kind has rules; a remittance layout fails the payroll ones field by field
        assertThat(TemplateDslRules.check(StatementKind.PAYROLL, swift))
                .extracting(TemplateDslRules.Problem::path).contains("columns[0].field", "totals.COD_TOTAL");

        TemplateDsl mt940 = TemplateDslCodec.read("{\"dslVersion\": 1, \"format\": \"MT940\"}");
        assertThat(mt940.format()).isEqualTo(FileFormat.MT940);
        assertThat(TemplateDslRules.check(StatementKind.BANK, mt940)).isEmpty();
        assertThat(TemplateDslRules.check(StatementKind.REMITTANCE, mt940))
                .extracting(TemplateDslRules.Problem::path).containsExactly("format");

        TemplateDsl unmapped = TemplateDslCodec.read("""
                {"dslVersion": 1, "format": "CSV",
                 "header": {"firstRow": 1, "rowCount": 1}, "data": {"firstRow": 2, "end": "LAST_ROW"},
                 "columns": [{"field": "AWB", "header": ["AWB"]}, {"field": "STATUS", "header": ["Status"]}],
                 "valueMaps": {"STATUS": {"Lost in transit": "VANISHED"}},
                 "statement": {"STATEMENT_DATE": {"source": "DATA_COLUMN", "field": "EVENT_DATE", "pick": "MAX"}}}
                """);
        assertThat(TemplateDslRules.check(StatementKind.REMITTANCE, unmapped))
                .extracting(TemplateDslRules.Problem::path)
                .containsExactlyInAnyOrder("valueMaps.STATUS.Lost in transit", "columns",
                        "statement.STATEMENT_REF", "statement.STATEMENT_DATE.field");
        assertThat(unmapped.statement()).containsOnlyKeys(StatementField.STATEMENT_DATE);
        assertThat(unmapped.binding(CanonicalField.AWB)).isNotNull();
    }

    static TemplateManifest manifest(String resource) {
        try (InputStream in = TemplateDslTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            return TemplateDslCodec.readManifest(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
