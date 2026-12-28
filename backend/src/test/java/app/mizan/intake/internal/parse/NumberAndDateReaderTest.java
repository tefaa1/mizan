package app.mizan.intake.internal.parse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.intake.internal.read.XlsxFiles;
import app.mizan.intake.internal.template.DateFormat;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.DecimalSeparator;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.DigitSet;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.SignConvention;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.ThousandsSeparator;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** Cell reading (docs/spec/intake.md 6.4): digit sets, Arabic separators, signs, decimals, date orders and serials. */
class NumberAndDateReaderTest {

    static final NumberFormat ARABIC = new NumberFormat(DigitSet.ARABIC_INDIC, DecimalSeparator.ARABIC,
            ThousandsSeparator.ARABIC, SignConvention.PARENTHESES);

    @Test
    void numbersInEveryConvention() throws Exception {
        assertThat(NumberReader.read("1,234.50", NumberFormat.DEFAULT)).isEqualByComparingTo("1234.50");
        assertThat(NumberReader.read("-22.96", NumberFormat.DEFAULT)).isEqualByComparingTo("-22.96");
        assertThat(NumberReader.read("(٢٢٫٩٦)", ARABIC)).isEqualByComparingTo("-22.96");
        assertThat(NumberReader.read("١٬٢٣٤٫٥٠", ARABIC)).isEqualByComparingTo("1234.50");
        assertThat(NumberReader.read("22.96-", new NumberFormat(DigitSet.AUTO, DecimalSeparator.DOT,
                ThousandsSeparator.COMMA, SignConvention.TRAILING_MINUS))).isEqualByComparingTo("-22.96");
        assertThat(NumberReader.read("1.234,50", new NumberFormat(DigitSet.AUTO, DecimalSeparator.COMMA,
                ThousandsSeparator.DOT, SignConvention.SIGNED))).isEqualByComparingTo("1234.50");
    }

    @Test
    void wrongDigitsAndJunkAreUnparseable() {
        assertThatThrownBy(() -> NumberReader.read("١٢", new NumberFormat(DigitSet.LATIN, DecimalSeparator.DOT,
                ThousandsSeparator.COMMA, SignConvention.SIGNED))).isInstanceOf(NumberReader.NumberProblem.class);
        assertThatThrownBy(() -> NumberReader.read("12a", NumberFormat.DEFAULT))
                .isInstanceOf(NumberReader.NumberProblem.class);
    }

    @Test
    void minorUnitsAreExact() throws Exception {
        assertThat(NumberReader.toMinor(new BigDecimal("1469.57"), 2, false)).isEqualTo(146957);
        assertThat(NumberReader.toMinor(new BigDecimal("1469.5700000000002"), 2, true)).isEqualTo(146957);
        assertThatThrownBy(() -> NumberReader.toMinor(new BigDecimal("1.234"), 2, false))
                .isInstanceOf(NumberReader.NumberProblem.class)
                .extracting(e -> ((NumberReader.NumberProblem) e).code()).isEqualTo(NumberReader.TOO_MANY_DECIMALS);
    }

    @Test
    void datesInEveryOrder() {
        assertThat(DateReader.read("2026-11-04", DateFormat.YMD)).isEqualTo(LocalDate.of(2026, 11, 4));
        assertThat(DateReader.read("04/11/2026", DateFormat.DMY)).isEqualTo(LocalDate.of(2026, 11, 4));
        assertThat(DateReader.read("11/04/2026", DateFormat.MDY)).isEqualTo(LocalDate.of(2026, 11, 4));
        assertThat(DateReader.read("٠٤/١١/٢٠٢٦", DateFormat.DMY)).isEqualTo(LocalDate.of(2026, 11, 4));
        assertThat(DateReader.read("31/02/2026", DateFormat.DMY)).isNull();
        assertThat(DateReader.readAll("من 01/11/2026 إلى 30/11/2026", DateFormat.DMY))
                .containsExactly(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
    }

    @Test
    void excelSerialsIn1900And1904() {
        assertThat(XlsxFiles.serialToDate(new BigDecimal("46330"), false)).isEqualTo(LocalDate.of(2026, 11, 4));
        assertThat(XlsxFiles.serialToDate(new BigDecimal("44868"), true)).isEqualTo(LocalDate.of(2026, 11, 4));
    }
}
