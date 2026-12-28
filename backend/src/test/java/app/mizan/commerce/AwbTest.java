package app.mizan.commerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The Java twin of {@code commerce.fn_normalize_awb} (CommerceContractIT checks that both agree). */
class AwbTest {

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @CsvSource(delimiter = '|', value = {
            "NE7204107825|NE7204107825",
            "' ne-720 410 7825 '|NE7204107825",
            "#SB7510|SB7510",
            "sb 7510|SB7510",
            "NE٧٢٠٤١٠٧٨٢٥|NE7204107825",
            "LT۵۱۳۲۰۲۶۵۱|LT513202651",
            "ＳＷ４０３２０５３３|SW40320533",
            "‏SW-4032 0533|SW40320533",
            "cp/880.418_553|CP880418553"})
    void normalisesToUpperCaseAsciiLettersAndDigits(String raw, String expected) {
        assertThat(Awb.normalize(raw)).isEqualTo(expected);
    }

    @Test
    void aReferenceWithoutLettersOrDigitsNormalisesToNull() {
        assertThat(Awb.normalize(null)).isNull();
        assertThat(Awb.normalize("")).isNull();
        assertThat(Awb.normalize(" -#/ ")).isNull();
        assertThat(Awb.normalize("رقم")).as("Arabic letters are not part of an AWB").isNull();
    }

    @Test
    void theOpenItemKeyUsesTheNormalisedAwb() {
        assertThat(Awb.openItemKey("ne 7204107825")).isEqualTo("SHIPMENT:NE7204107825");
        assertThatThrownBy(() -> Awb.openItemKey("--")).isInstanceOf(IllegalArgumentException.class);
    }
}
