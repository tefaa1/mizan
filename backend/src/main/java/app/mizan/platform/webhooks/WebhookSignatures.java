package app.mizan.platform.webhooks;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HMAC-SHA256 webhook signatures keyed with the connector's secret: base64 of the MAC of
 * {@code <timestamp>\n<event id>\n<topic>\n} followed by the raw body. Binding the headers into the MAC means a
 * captured delivery can neither be replayed with a fresh timestamp nor slip past deduplication under a new event id.
 */
final class WebhookSignatures {

    private WebhookSignatures() {
    }

    /** The signature of a delivery. */
    static String sign(String secret, String timestamp, String eventId, String topic, byte[] body) {
        byte[] head = (timestamp + "\n" + eventId + "\n" + topic + "\n").getBytes(StandardCharsets.UTF_8);
        byte[] message = new byte[head.length + body.length];
        System.arraycopy(head, 0, message, 0, head.length);
        System.arraycopy(body, 0, message, head.length, body.length);
        return hmac(secret, message);
    }

    /** Constant-time comparison of the expected and the presented signature. */
    static boolean matches(String secret, String timestamp, String eventId, String topic, byte[] body,
            String presented) {
        if (presented == null || presented.isBlank()) {
            return false;
        }
        byte[] expected = sign(secret, timestamp, eventId, topic, body).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, presented.strip().getBytes(StandardCharsets.US_ASCII));
    }

    /** Base64 HMAC-SHA256 of {@code message}. */
    static String hmac(String secret, byte[] message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(message));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is unavailable", e);
        }
    }
}
