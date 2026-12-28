package app.mizan.platform.text;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** Arabic and Unicode canonicalization (PRODUCT 8.6). Non-ASCII text is written as escapes so the source stays ASCII. */
class ArabicTextTest {

    /** Ahmad with hamza on the alef. */
    static final String AHMAD_HAMZA = "أحمد";
    /** Ahmad with a bare alef. */
    static final String AHMAD = "احمد";

    @Test
    void canonicalFormMapsArabicDigitsToAscii() {
        assertThat(ArabicText.canonicalize("١٢٣٤٥٦٧٨٩٠"))
                .isEqualTo("1234567890");
        assertThat(ArabicText.canonicalize("۱۲۳۴۵۶۷۸۹۰"))
                .isEqualTo("1234567890");
        assertThat(ArabicText.canonicalize("AWB ٤٥٦-77")).isEqualTo("AWB 456-77");
    }

    @Test
    void canonicalFormStripsBidiMarksAndNoBreakSpaces() {
        assertThat(ArabicText.canonicalize("‏SWIFT‎")).isEqualTo("SWIFT");
        assertThat(ArabicText.canonicalize("؜" + AHMAD)).isEqualTo(AHMAD);
        assertThat(ArabicText.canonicalize("1 250 000")).isEqualTo("1250000");
    }

    @Test
    void canonicalFormIsNfkcAndLeavesLettersAlone() {
        // full-width digits and the "fi" ligature are compatibility characters
        assertThat(ArabicText.canonicalize("１２ ﬁle")).isEqualTo("12 file");
        // a presentation form of the letter alef becomes the letter
        assertThat(ArabicText.canonicalize("ﺍ")).isEqualTo("ا");
        // letter forms are not unified when stored
        assertThat(ArabicText.canonicalize(AHMAD_HAMZA)).isEqualTo(AHMAD_HAMZA);
        assertThat(ArabicText.canonicalize("Swift Couriers")).isEqualTo("Swift Couriers");
        assertThat(ArabicText.canonicalize(null)).isNull();
        assertThat(ArabicText.canonicalize("")).isEmpty();
    }

    @Test
    void matchKeysUnifyLetterFormsAndDropDiacritics() {
        assertThat(ArabicText.normalizeForMatch(AHMAD_HAMZA)).isEqualTo(AHMAD);
        assertThat(ArabicText.normalizeForMatch("إبراهيم"))
                .as("alef with hamza below").isEqualTo("ابراهيم");
        assertThat(ArabicText.normalizeForMatch("آمال")).as("alef with madda")
                .isEqualTo("امال");
        // Mostafa: alef maksura becomes yaa
        assertThat(ArabicText.normalizeForMatch("مصطفى"))
                .isEqualTo("مصطفي");
        // Farsi yeh becomes yaa
        assertThat(ArabicText.normalizeForMatch("علی")).isEqualTo("علي");
        // company: taa marbuta becomes haa
        assertThat(ArabicText.normalizeForMatch("شركة")).isEqualTo("شركه");
        // Mohammad with shadda and fatha, and a tatweel
        assertThat(ArabicText.normalizeForMatch("مُحَـمَّد"))
                .isEqualTo("محمد");
    }

    @Test
    void matchKeysAreLowerCaseWithSingleSpaces() {
        assertThat(ArabicText.normalizeForMatch("  Swift \t  COURIERS\n")).isEqualTo("swift couriers");
        assertThat(ArabicText.normalizeForMatch("‏" + AHMAD_HAMZA + "   ١٢")).isEqualTo(AHMAD + " 12");
        assertThat(ArabicText.normalizeForMatch("INV-٤٥")).isEqualTo("inv-45");
        assertThat(ArabicText.normalizeForMatch(null)).isNull();
        assertThat(ArabicText.normalizeForMatch(" ‏ ")).isEmpty();
    }

    @Test
    void amountsParseFromArabicAndAsciiNotation() {
        // 1,250.50 written with Arabic-Indic digits, the Arabic thousands separator and the Arabic decimal separator
        assertThat(ArabicText.parseDecimal("١٬٢٥٠٫٥٠"))
                .isEqualTo(new BigDecimal("1250.50"));
        assertThat(ArabicText.parseDecimal("1,250.50")).isEqualTo(new BigDecimal("1250.50"));
        assertThat(ArabicText.parseDecimal("1250.5")).isEqualTo(new BigDecimal("1250.5"));
        assertThat(ArabicText.parseDecimal(" 1 250 ")).isEqualTo(new BigDecimal("1250"));
        assertThat(ArabicText.parseDecimal("+7")).isEqualTo(new BigDecimal("7"));
        assertThat(ArabicText.parseDecimal(".5")).isEqualTo(new BigDecimal("0.5"));
        assertThat(ArabicText.parseDecimal("-0.125")).isEqualTo(new BigDecimal("-0.125"));
        assertThat(ArabicText.parseDecimal("125.00-")).as("trailing minus").isEqualTo(new BigDecimal("-125.00"));
        assertThat(ArabicText.parseDecimal("−42")).as("minus sign").isEqualTo(new BigDecimal("-42"));
        assertThat(ArabicText.parseDecimal("‏٥٫٠‎")).isEqualTo(new BigDecimal("5.0"));
    }

    @Test
    void amountsParseWithExplicitSeparators() {
        assertThat(ArabicText.parseDecimal("1.250,50", ',', '.')).isEqualTo(new BigDecimal("1250.50"));
        assertThat(ArabicText.parseDecimal("١٬٢٥٠٫٥", ',', '.'))
                .as("the Arabic separators keep their meaning").isEqualTo(new BigDecimal("1250.5"));
        assertThatThrownBy(() -> ArabicText.parseDecimal("1.5", '.', '.'))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anythingElseIsNotANumber() {
        for (String text : new String[] {"", " ", "abc", "1.2.3", "12a", "--5", "-", ".", "1e5", "١-٢"}) {
            assertThatThrownBy(() -> ArabicText.parseDecimal(text)).as("'%s'", text)
                    .isInstanceOf(NumberFormatException.class);
        }
        assertThatThrownBy(() -> ArabicText.parseDecimal(null)).isInstanceOf(NumberFormatException.class);
    }
}
