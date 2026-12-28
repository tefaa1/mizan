package app.mizan.commerce.pii;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/** Envelope encryption with blind indexes (docs/spec/commerce.md 10) and the masked display label. */
class PiiTest {

    private static String randomKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }

    @Test
    void valuesRoundTripPerFieldAndIndexesAreDeterministic() {
        PiiCipher cipher = new PiiCipher(randomKey(), "test-1", "demo");
        byte[] one = cipher.encrypt(PiiCipher.PHONE_FIELD, "+201001234821");
        byte[] two = cipher.encrypt(PiiCipher.PHONE_FIELD, "+201001234821");

        assertThat(one).isNotEqualTo(two);
        assertThat(cipher.decrypt(PiiCipher.PHONE_FIELD, one)).isEqualTo("+201001234821");
        assertThatThrownBy(() -> cipher.decrypt(PiiCipher.NAME_FIELD, one)).isInstanceOf(IllegalStateException.class);
        assertThat(cipher.blindIndex(PiiCipher.PHONE_FIELD, "+201001234821"))
                .hasSize(32)
                .isEqualTo(cipher.blindIndex(PiiCipher.PHONE_FIELD, "+201001234821"))
                .isNotEqualTo(cipher.blindIndex(PiiCipher.NAME_FIELD, "+201001234821"));
        assertThat(cipher.encrypt(PiiCipher.NAME_FIELD, null)).isNull();
        assertThat(cipher.keyId()).isEqualTo("test-1");
    }

    @Test
    void aMissingOrShortKeyIsRefused() {
        assertThatThrownBy(() -> new PiiCipher("", "k", "demo")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new PiiCipher(Base64.getEncoder().encodeToString(new byte[16]), "k", "demo"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theLabelShowsInitialsAndTheLastThreeDigitsOnly() {
        CustomerPii pii = CustomerPii.of("Mariam", "Saleh", "01001234821");

        assertThat(pii.e164Phone()).isEqualTo("+201001234821");
        assertThat(pii.label()).isEqualTo("M.S. ···821");
        assertThat(pii.toString()).doesNotContain("Mariam").doesNotContain("1234821");
    }
}
