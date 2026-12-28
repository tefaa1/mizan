package app.mizan.intake.ai;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.intake.StatementKind;
import app.mizan.intake.ai.TemplateDraftValidators.Checked;
import app.mizan.intake.ai.TemplateDraftValidators.Failure;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.SignConvention;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.node.ObjectNode;

/** Every reason of r3.md 4.4 fails on one broken setting of an answer that passes; the hero's answer passes. */
class TemplateDraftValidatorsTest {

    static final DevDrafts.Case HERO = DevDrafts.dev(DevDrafts.HERO);

    @Test
    void theCorrectAnswersPassEveryCheck() {
        for (String id : AuthorFixturesTest.DEV) {
            DevDrafts.Case c = DevDrafts.dev(id);
            Checked checked = TemplateDraftValidators.check(DevDrafts.answers(c).getLast(), c.masked(), null);
            assertThat(checked.verdicts()).as(id).hasSize(7).allMatch(TemplateDraftValidators.Verdict::passed);
            assertThat(checked.kind()).isEqualTo(StatementKind.REMITTANCE);
        }
    }

    static Stream<Arguments> broken() {
        return Stream.of(
                broken("schema_ranges", "header_rows_out_of_range", d -> d.put("headerLastRow", 4)),
                broken("schema_ranges", "data_start_out_of_range", d -> d.put("dataStartRow", 2)),
                broken("schema_ranges", "separators_conflict", d -> d.put("decimalSeparator", "COMMA")
                        .put("thousandsSeparator", "COMMA")),
                broken("sheet_exists", "sheet_not_found", d -> d.put("sheetName", "ورقة")),
                broken("headers_verbatim", "header_not_found", d -> column(d, 0).putArray("headerPath").add("AWB")),
                broken("headers_verbatim", "column_bound_twice", d -> column(d, 0).put("field", "WEIGHT")
                        .putArray("headerPath").add("بيانات الشحنة").add("رقم الطلب")),
                broken("samples_verbatim", "sample_mismatch", d -> column(d, 4).put("sampleQuote", "1")),
                broken("samples_parse", "sample_unparseable", d -> d.put("signConvention", "SIGNED")),
                broken("samples_parse", "sample_unparseable", d -> d.put("dateFormat", "MDY")),
                broken("required_fields", "required_field_missing", d -> column(d, 4).put("field", "IGNORE")),
                broken("totals_located", "total_cell_not_numeric", d -> total(d).put("cell", "A5")),
                broken("totals_located", "total_label_not_found", d -> total(d).put("labelQuote", "المجموع")),
                broken("totals_located", "constant_not_found",
                        d -> ((ObjectNode) d.get("statementRef")).put("quote", "NE-1")));
    }

    static Arguments broken(String validator, String reason, Consumer<ObjectNode> change) {
        return Arguments.of(validator, reason, change);
    }

    static ObjectNode column(ObjectNode draft, int index) {
        return (ObjectNode) draft.get("columns").get(index);
    }

    static ObjectNode total(ObjectNode draft) {
        return (ObjectNode) draft.get("totals").get("cells").get(1);
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("broken")
    void everyReasonHasAFailingCase(String validator, String reason, Consumer<ObjectNode> change) {
        ObjectNode draft = TemplateDraftFixtures.JSON.valueToTree(DevDrafts.hero(HERO, SignConvention.PARENTHESES));
        change.accept(draft);
        Checked checked = TemplateDraftValidators.check(
                TemplateDraftFixtures.JSON.treeToValue(draft, TemplateDraft.class), HERO.masked(), null);
        assertThat(checked.passed()).isFalse();
        List<Failure> failures = checked.verdicts().stream().flatMap(v -> v.failures().stream()).toList();
        assertThat(failures).extracting(Failure::validator, Failure::reason)
                .contains(org.assertj.core.groups.Tuple.tuple(validator, reason));
    }

    @Test
    void twoColumnsWithTheSameHeaderAreAmbiguous() {
        String csv = "AWB,Amount,Amount\nNE1,1.00,2.00\n";
        MaskedFile file = MaskedFile.of(app.mizan.intake.internal.read.RawFiles.read(
                csv.getBytes(java.nio.charset.StandardCharsets.UTF_8)), "x.csv");
        ObjectNode draft = TemplateDraftFixtures.JSON.valueToTree(DevDrafts.hero(HERO, SignConvention.SIGNED));
        draft.put("sheetName", "").put("headerLastRow", 1).put("dataStartRow", 2);
        var columns = draft.putArray("columns");
        columns.addObject().put("field", "COD_AMOUNT").put("sampleCell", "B2").put("sampleQuote", "1.00")
                .putArray("headerPath").add("Amount");
        ((ObjectNode) draft.get("totals")).put("kind", "NONE").put("sheetName", "").putArray("cells");
        Checked checked = TemplateDraftValidators.check(
                TemplateDraftFixtures.JSON.treeToValue(draft, TemplateDraft.class), file, StatementKind.REMITTANCE);
        assertThat(checked.verdicts().stream().flatMap(v -> v.failures().stream()).map(Failure::reason))
                .contains("header_ambiguous");
    }
}
