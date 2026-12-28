package app.mizan.platform.webhooks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Connector secrets: AES-256-GCM with a fresh nonce, the key id stored and authenticated, rotation by key id. */
class ConnectorSecretsTest {

    private static final String KEY_1 = key("test-only-key-number-one-32bytes");
    private static final String KEY_2 = key("test-only-key-number-two-32bytes");

    @Test
    void encryptsWithAFreshNonceAndDecryptsBack() {
        ConnectorSecrets secrets = new ConnectorSecrets(new ConnectorSecretProperties(KEY_1, "k1", Map.of()));

        ConnectorSecrets.Sealed first = secrets.encrypt("whsec-value");
        ConnectorSecrets.Sealed second = secrets.encrypt("whsec-value");

        assertThat(first.keyId()).isEqualTo("k1");
        assertThat(first.ciphertext()).isNotEqualTo(second.ciphertext());
        assertThat(new String(first.ciphertext(), StandardCharsets.ISO_8859_1)).doesNotContain("whsec-value");
        assertThat(secrets.decrypt(first.ciphertext(), "k1")).isEqualTo("whsec-value");
        assertThat(secrets.decrypt(second.ciphertext(), "k1")).isEqualTo("whsec-value");
    }

    @Test
    void aRotatedKeyStillDecryptsOlderSecrets() {
        ConnectorSecrets.Sealed old = new ConnectorSecrets(new ConnectorSecretProperties(KEY_1, "k1", Map.of()))
                .encrypt("old-secret");
        ConnectorSecrets rotated = new ConnectorSecrets(new ConnectorSecretProperties(KEY_2, "k2",
                Map.of("k1", KEY_1)));

        assertThat(rotated.decrypt(old.ciphertext(), "k1")).isEqualTo("old-secret");
        assertThat(rotated.encrypt("new-secret").keyId()).isEqualTo("k2");
    }

    @Test
    void tamperingOrRelabellingIsDetected() {
        ConnectorSecrets secrets = new ConnectorSecrets(new ConnectorSecretProperties(KEY_2, "k2",
                Map.of("k1", KEY_1)));
        ConnectorSecrets.Sealed sealed = secrets.encrypt("secret");
        byte[] tampered = Arrays.copyOf(sealed.ciphertext(), sealed.ciphertext().length);
        tampered[tampered.length - 1] ^= 1;

        assertThatThrownBy(() -> secrets.decrypt(tampered, "k2")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> secrets.decrypt(sealed.ciphertext(), "k1")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> secrets.decrypt(sealed.ciphertext(), "unknown"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("unknown");
    }

    @Test
    void refusesKeysThatAreNotAes256() {
        assertThatThrownBy(() -> new ConnectorSecrets(new ConnectorSecretProperties(
                Base64.getEncoder().encodeToString(new byte[16]), "short", Map.of())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("32 bytes");
        assertThatThrownBy(() -> new ConnectorSecrets(new ConnectorSecretProperties(null, "none", Map.of())))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void newSecretsAreRandomAndUrlSafe() {
        String a = ConnectorSecrets.newSecret();
        String b = ConnectorSecrets.newSecret();

        assertThat(a).isNotEqualTo(b).hasSize(43).matches("[A-Za-z0-9_-]+");
    }

    private static String key(String thirtyTwoChars) {
        return Base64.getEncoder().encodeToString(thirtyTwoChars.getBytes(StandardCharsets.US_ASCII));
    }
}
