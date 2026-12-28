package app.mizan.platform.text;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** CSV cells that spreadsheets cannot evaluate (PRODUCT 8.9) and that RFC 4180 readers parse back. */
class CsvSafeTest {

    @ParameterizedTest
    @ValueSource(strings = {"=1+1", "+20", "-3", "@SUM(A1)", "\t=1", "\r=1", "  =HYPERLINK(\"x\")", " -1"})
    void textThatLooksLikeAFormulaStartsWithAnApostrophe(String value) {
        String cell = CsvSafe.text(value);
        assertThat(CsvSafe.isFormulaSafe(cell, false)).isTrue();
        assertThat(cell.startsWith("'") || cell.startsWith("\"'")).isTrue();
    }

    @Test
    void ordinaryTextIsUnchanged() {
        assertThat(CsvSafe.text("SW12345678")).isEqualTo("SW12345678");
        assertThat(CsvSafe.text("شحنة مفقودة ٧٥١٠")).isEqualTo("شحنة مفقودة ٧٥١٠");
        assertThat(CsvSafe.text("")).isEmpty();
        assertThat(CsvSafe.text(null)).isEmpty();
    }

    @Test
    void cellsWithSeparatorsOrQuotesAreQuoted() {
        assertThat(CsvSafe.text("a,b")).isEqualTo("\"a,b\"");
        assertThat(CsvSafe.text("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
        assertThat(CsvSafe.text("two\nlines")).isEqualTo("\"two\nlines\"");
        assertThat(CsvSafe.text("=1,2")).isEqualTo("\"'=1,2\"");
        assertThat(CsvSafe.isFormulaSafe(CsvSafe.text("=1,2"), false)).isTrue();
    }

    @Test
    void numbersAreWrittenPlainly() {
        assertThat(CsvSafe.amount(-15_000, 2)).isEqualTo("-150.00");
        assertThat(CsvSafe.amount(5, 3)).isEqualTo("0.005");
        assertThat(CsvSafe.amount(1_234_567, 0)).isEqualTo("1234567");
        assertThat(CsvSafe.decimal(new BigDecimal("1E+3"))).isEqualTo("1000");
        assertThat(CsvSafe.decimal(null)).isEmpty();
        assertThat(CsvSafe.integer(-7)).isEqualTo("-7");
        assertThat(CsvSafe.date(LocalDate.of(2026, 12, 2))).isEqualTo("2026-12-02");
        assertThatThrownBy(() -> CsvSafe.amount(1, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void strictFilesRejectALeadingMinusEvenOnANumber() {
        assertThat(CsvSafe.isFormulaSafe("-150.00", true)).isTrue();
        assertThat(CsvSafe.isFormulaSafe("-150.00", false)).isFalse();
        assertThat(CsvSafe.isFormulaSafe(CsvSafe.text("-150.00"), false)).isTrue();
        assertThat(CsvSafe.isFormulaSafe("=cmd", true)).isFalse();
        assertThat(CsvSafe.isFormulaSafe("\"=cmd\"", true)).isFalse();
    }

    @Test
    void rowsJoinWithCommasAndEndWithCrlf() {
        assertThat(CsvSafe.row(CsvSafe.text("AWB"), CsvSafe.amount(250, 2), "")).isEqualTo("AWB,2.50," + CsvSafe.EOL);
        assertThat(CsvSafe.row(List.of())).isEqualTo(CsvSafe.EOL);
        assertThat(CsvSafe.textRow("awb", "=x")).isEqualTo("awb,'=x\r\n");
        assertThat(CsvSafe.BOM).isEqualTo("\uFEFF");
    }
}
