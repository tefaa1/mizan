package app.mizan.platform.webhooks;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * AES-256-GCM for connector secrets (PRODUCT 8.9 "field encryption"): a fresh 12-byte nonce per encryption, stored in
 * front of the ciphertext and tag ({@code nonce || ciphertext || tag} in {@code connector.secret_ciphertext}), and the
 * id of the key in {@code connector.secret_key_id}, so a rotated key can still decrypt older rows. The key id is the
 * additional authenticated data: a ciphertext cannot be relabelled with another key id.
 */
final class ConnectorSecrets {

    /** The base64 of the readable placeholder in application.yaml; never a real key. */
    static final String DEV_ONLY_KEY = "ZGV2LW9ubHktbWl6YW4tZGF0YS1rZXktMzJieXRlcyE=";

    private static final Logger log = LoggerFactory.getLogger(ConnectorSecrets.class);
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** A ciphertext and the id of the key that made it. */
    record Sealed(byte[] ciphertext, String keyId) {
    }

    private final String currentKeyId;
    private final Map<String, SecretKey> keys;

    ConnectorSecrets(ConnectorSecretProperties properties) {
        if (properties.dataKey() == null || properties.dataKey().isBlank()) {
            throw new IllegalStateException("app.connectors.data-key (MIZAN_DATA_KEY) is not set");
        }
        Map<String, SecretKey> byId = new HashMap<>();
        properties.retiredKeys().forEach((id, key) -> byId.put(id, key(id, key)));
        byId.put(properties.dataKeyId(), key(properties.dataKeyId(), properties.dataKey()));
        this.keys = Map.copyOf(byId);
        this.currentKeyId = properties.dataKeyId();
        if (DEV_ONLY_KEY.equals(properties.dataKey().strip())) {
            log.warn("Connector secrets are encrypted with the DEV-ONLY data key from application.yaml; set MIZAN_DATA_KEY "
                    + "to a random 32-byte base64 key outside local development");
        }
    }

    Sealed encrypt(String secret) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keys.get(currentKeyId), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(currentKeyId.getBytes(StandardCharsets.UTF_8));
            byte[] sealed = cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8));
            return new Sealed(ByteBuffer.allocate(NONCE_BYTES + sealed.length).put(nonce).put(sealed).array(),
                    currentKeyId);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not encrypt a connector secret", e);
        }
    }

    String decrypt(byte[] ciphertext, String keyId) {
        SecretKey key = keys.get(keyId);
        if (key == null) {
            throw new IllegalStateException("The connector secret was encrypted with the unknown data key '" + keyId
                    + "'; configure it under app.connectors.retired-keys");
        }
        if (ciphertext == null || ciphertext.length <= NONCE_BYTES) {
            throw new IllegalStateException("The connector secret is malformed");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, ciphertext, 0, NONCE_BYTES));
            cipher.updateAAD(keyId.getBytes(StandardCharsets.UTF_8));
            byte[] plain = cipher.doFinal(ciphertext, NONCE_BYTES, ciphertext.length - NONCE_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not decrypt a connector secret (wrong data key?)", e);
        }
    }

    /** A new random webhook secret: 32 bytes, base64url without padding. */
    static String newSecret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static SecretKey key(String id, String base64) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Data key '" + id + "' is not valid base64", e);
        }
        if (bytes.length != 32) {
            throw new IllegalStateException("Data key '" + id + "' must be 32 bytes (AES-256), got " + bytes.length);
        }
        return new SecretKeySpec(bytes, "AES");
    }
}
