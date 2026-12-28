package app.mizan.platform.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** RFC 6238 TOTP, the replay guard and the demo secrets (D-PL1). */
class TotpTest {

    private static final byte[] RFC_SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    void matchesTheRfc6238Vectors() {
        // RFC 6238 appendix B (SHA1, 8 digits 94287082 / 07081804 / 89005924): the last six digits
        assertThat(Totp.code(RFC_SECRET, Totp.step(Instant.ofEpochSecond(59)))).isEqualTo("287082");
        assertThat(Totp.code(RFC_SECRET, Totp.step(Instant.ofEpochSecond(1111111109)))).isEqualTo("081804");
        assertThat(Totp.code(RFC_SECRET, Totp.step(Instant.ofEpochSecond(1234567890)))).isEqualTo("005924");
    }

    @Test
    void acceptsOneStepOfDriftAndRefusesReplays() {
        Instant now = Instant.ofEpochSecond(1_800_000_000L);
        long step = Totp.step(now);
        String previous = Totp.code(RFC_SECRET, step - 1);

        assertThat(Totp.verify(RFC_SECRET, previous, now, null)).hasValue(step - 1);
        assertThat(Totp.verify(RFC_SECRET, previous, now, step - 1)).isEmpty();
        assertThat(Totp.verify(RFC_SECRET, Totp.code(RFC_SECRET, step - 2), now, null)).isEmpty();
        assertThat(Totp.verify(RFC_SECRET, "abc", now, null)).isEmpty();
    }

    @Test
    void demoSecretsAreFixedPerPersona() {
        assertThat(new String(Totp.demoSecret("owner"), StandardCharsets.US_ASCII)).isEqualTo("MIZANDEMO01000000000");
        assertThat(Totp.demoSecret("supplier2")).hasSize(20).isNotEqualTo(Totp.demoSecret("supplier"));
        assertThat(Totp.base32(Totp.demoSecret("owner"))).matches("[A-Z2-7]{32}");
        assertThat(Totp.otpauthUri("Mizan", "owner", Totp.demoSecret("owner"))).startsWith("otpauth://totp/");
    }
}
