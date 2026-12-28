package app.mizan.platform.webhooks;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Signatures: base64 HMAC-SHA256 over the timestamp, event id, topic and raw body. */
class WebhookSignaturesTest {

    private static final byte[] BODY = "{\"id\":1}".getBytes(StandardCharsets.UTF_8);

    @Test
    void theMacIsStandardHmacSha256() {
        // RFC 4231-style vector: HMAC-SHA256("key", "The quick brown fox jumps over the lazy dog"), base64
        byte[] message = "The quick brown fox jumps over the lazy dog".getBytes(StandardCharsets.UTF_8);

        assertThat(WebhookSignatures.hmac("key", message)).isEqualTo("97yD9DBThCSxMpjmqm+xQ+9NWaFJRhdZl0edvC0aPNg=");
    }

    @Test
    void signsTheHeadersFollowedByTheBody() {
        byte[] message = "1764669600\nevt-1\norders/create\n{\"id\":1}".getBytes(StandardCharsets.UTF_8);

        assertThat(WebhookSignatures.sign("secret", "1764669600", "evt-1", "orders/create", BODY))
                .isEqualTo(WebhookSignatures.hmac("secret", message));
    }

    @Test
    void anyChangeToHeadersBodySecretOrSignatureFails() {
        String signature = WebhookSignatures.sign("secret", "1764669600", "evt-1", "orders/create", BODY);

        assertThat(WebhookSignatures.matches("secret", "1764669600", "evt-1", "orders/create", BODY, signature))
                .isTrue();
        assertThat(WebhookSignatures.matches("secret", "1764669601", "evt-1", "orders/create", BODY, signature))
                .isFalse();
        assertThat(WebhookSignatures.matches("secret", "1764669600", "evt-2", "orders/create", BODY, signature))
                .isFalse();
        assertThat(WebhookSignatures.matches("secret", "1764669600", "evt-1", "orders/paid", BODY, signature))
                .isFalse();
        assertThat(WebhookSignatures.matches("secret", "1764669600", "evt-1", "orders/create",
                "{\"id\":2}".getBytes(StandardCharsets.UTF_8), signature)).isFalse();
        assertThat(WebhookSignatures.matches("other", "1764669600", "evt-1", "orders/create", BODY, signature))
                .isFalse();
        assertThat(WebhookSignatures.matches("secret", "1764669600", "evt-1", "orders/create", BODY,
                signature.substring(1))).isFalse();
        assertThat(WebhookSignatures.matches("secret", "1764669600", "evt-1", "orders/create", BODY, null)).isFalse();
    }
}
