package app.mizan.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PiiDetectorTest {

    private final PiiDetector detector = new PiiDetector();

    @ParameterizedTest
    @CsvSource({
            "mail a.b@example.com now, EMAIL",
            "EG380019000500000000263180002, IBAN",
            "to DE89 3704 0044 0532 0130 00 today, IBAN",
            "call 01012345678, PHONE",
            "Tel01212345678, PHONE",
            "٠١٠١٢٣٤٥٦٧٨, PHONE",
            "+20 100 123 4567, PHONE",
            "00201001234567, PHONE",
            "+4915112345678, PHONE",
            "010-1234-5678, PHONE",
            "+966 50 123 4567, PHONE",
            "050 123 4567, PHONE",
            "TRF 010 12345678 AHMED, PHONE",
            "0101 234 5678, PHONE",
            "0100-1234567, PHONE",
            "00966 50 123 4567, PHONE",
            "0501234567, PHONE",
            "29001011234567, NATIONAL_ID",
            "4111 1111 1111 1111, CARD",
            "4111111111111111, CARD",
            "acc 1000234567, ACCOUNT",
            "account1000234567, ACCOUNT"})
    void findsPersonalValues(String text, PiiKind kind) {
        assertThat(detector.scan(text)).singleElement().extracting(PiiFinding::kind).isEqualTo(kind);
    }

    @ParameterizedTest
    @ValueSource(strings = {"NE7204109141", "BST-2026-11-30", "1,234,567.89", "ORD-100234", "2026-11-30 2026-11-29",
            "20-11-2026 1234", "012 2026-11-30", "012 30-11-2026", "+1250 2026-11-30", "05-11-2026 10:30",
            "NE0501234567", "050 2026-11-30", "NLR W47 batch 118", "شركة النيل للشحن", ""})
    void keepsBusinessValues(String text) {
        assertThat(detector.scan(text)).isEmpty();
    }

    @Test
    void aKnownReferenceIsNotPersonalOnlyWhereItStandsAlone() {
        assertThat(detector.scan("ref 2026112600 now", List.of("2026112600"))).isEmpty();
        assertThat(detector.scan("٢٠٢٦١١٢٦٠٠", List.of("2026112600"))).isEmpty();
        assertThat(detector.scan("acc 92026112600", List.of("2026112600"))).hasSize(1);
        assertThat(detector.scan("2026112600 01012345678", List.of("2026112600"))).singleElement()
                .extracting(PiiFinding::kind).isEqualTo(PiiKind.PHONE);
    }

    @Test
    void masksEqualValuesWithEqualTokensAndLeavesNothingToFind() {
        MaskTokens tokens = new MaskTokens();
        String masked = tokens.mask("01012345678 a@b.com 01012345678 01212345678", detector);

        assertThat(masked).isEqualTo("«PHONE-1» «EMAIL-1» «PHONE-1» «PHONE-2»");
        assertThat(detector.scan(MaskTokens.strip(masked))).isEmpty();
        assertThat(detector.scan("x 01012345678").getFirst()).isEqualTo(new PiiFinding(PiiKind.PHONE, 2, 13));
    }
}
