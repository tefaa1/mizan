package app.mizan.platform.party;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** IBAN checks; every seed IBAN of docs/spec/r2a.md 9.1 passes. */
class IbanTest {

    @ParameterizedTest
    @ValueSource(strings = {"EG430093001110000000311200451", "EG960093002410000000311300562",
            "EG780092004520000000311300562", "EG210092001210000000311500784", "EG660093003010000000311600895",
            "EG950091000330000000000000808", "EG140091000330000000000000811", "EG430092009990000000000000001",
            "EG160092009990000000000000002", "EG150091000100000001002003004", "GB82 WEST 1234 5698 7654 32"})
    void acceptsValidIbans(String iban) {
        assertThat(Iban.parse(iban)).hasValue(Iban.canonical(iban));
    }

    @Test
    void refusesBadChecksumsAndLengths() {
        assertThat(Iban.parse("EG430093001110000000311200452")).isEmpty();
        assertThat(Iban.parse("EG43009300111000000031120045")).isEmpty();
        assertThat(Iban.parse("not an iban")).isEmpty();
        assertThat(Iban.last4("EG430093001110000000311200451")).isEqualTo("0451");
    }
}
