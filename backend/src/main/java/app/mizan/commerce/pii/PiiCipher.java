package app.mizan.commerce.pii;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Field encryption of customer PII (docs/spec/commerce.md 10), module-internal until the platform offers a shared
 * service (section 17).
 *
 * <ul>
 *   <li>Envelope: AES-256-GCM with a fresh 12-byte nonce; stored as {@code nonce || ciphertext || tag(16)} with the key
 *       id in {@code sales_order.pii_key_id}. The AAD is the field ({@code commerce.sales_order.customer_name}), not
 *       the row: sandbox clones copy ciphertexts under remapped ids and still decrypt.</li>
 *   <li>Blind index: {@code HMAC-SHA256(bidxKey, field + ":" + normalised value)} with
 *       {@code bidxKey = HKDF-SHA256(dataKey, info "mizan/blind-index/v1")}, one deployment-wide key (decision D5).</li>
 * </ul>
 *
 * <p>The data key is {@code MIZAN_DATA_KEY} (base64 of 32 bytes), read as {@code app.commerce.data-key} with the
 * connectors' {@code app.connectors.data-key} as the default, so one environment variable keys both. Startup fails in
 * {@code app.auth.mode=prod} with the dev-only default key. R1 never decrypts; {@link #decrypt} exists for the tests and
 * the R2 read path.
 */
@Component
public class PiiCipher {

    /** The base64 of the readable dev-only placeholder in application.yaml; never a real key. */
    static final String DEV_ONLY_KEY = "ZGV2LW9ubHktbWl6YW4tZGF0YS1rZXktMzJieXRlcyE=";

    public static final String NAME_FIELD = "customer_name";
    public static final String PHONE_FIELD = "customer_phone";

    private static final Logger log = LoggerFactory.getLogger(PiiCipher.class);
    private static final String AAD_PREFIX = "commerce.sales_order.";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKey key;
    private final String keyId;
    private final byte[] indexKey;

    public PiiCipher(@Value("${app.commerce.data-key:${app.connectors.data-key:}}") String dataKey,
            @Value("${app.commerce.data-key-id:${app.connectors.data-key-id:dev-1}}") String keyId,
            @Value("${app.auth.mode:demo}") String authMode) {
        if (dataKey == null || dataKey.isBlank()) {
            throw new IllegalStateException("app.commerce.data-key (MIZAN_DATA_KEY) is not set");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(dataKey.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("The commerce data key is not valid base64", e);
        }
        if (bytes.length != 32) {
            throw new IllegalStateException("The commerce data key must be 32 bytes (AES-256), got " + bytes.length);
        }
        if (DEV_ONLY_KEY.equals(dataKey.strip())) {
            if ("prod".equalsIgnoreCase(authMode)) {
                throw new IllegalStateException("app.auth.mode=prod with the DEV-ONLY data key: set MIZAN_DATA_KEY");
            }
            log.warn("Customer PII is encrypted with the DEV-ONLY data key; set MIZAN_DATA_KEY outside development");
        }
        this.key = new SecretKeySpec(bytes, "AES");
        this.keyId = Objects.requireNonNull(keyId, "keyId");
        this.indexKey = hkdf(bytes, "mizan/blind-index/v1".getBytes(StandardCharsets.UTF_8));
    }

    /** The id of the data key that {@link #encrypt} uses ({@code sales_order.pii_key_id}). */
    public String keyId() {
        return keyId;
    }

    /** {@code nonce || ciphertext || tag} of {@code plaintext} for {@code field}; {@code null} stays {@code null}. */
    public byte[] encrypt(String field, String plaintext) {
        if (plaintext == null) {
            return null;
        }
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(field));
            byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(NONCE_BYTES + sealed.length).put(nonce).put(sealed).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not encrypt " + field, e);
        }
    }

    /** The plaintext of a value {@link #encrypt} made for the same field. */
    public String decrypt(String field, byte[] sealed) {
        if (sealed == null) {
            return null;
        }
        if (sealed.length <= NONCE_BYTES) {
            throw new IllegalStateException("The " + field + " ciphertext is malformed");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_BYTES));
            cipher.updateAAD(aad(field));
            return new String(cipher.doFinal(sealed, NONCE_BYTES, sealed.length - NONCE_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not decrypt " + field + " (wrong key, field or tampered value)", e);
        }
    }

    /** The 32-byte blind index of a normalised value; {@code null} stays {@code null}. */
    public byte[] blindIndex(String field, String normalized) {
        if (normalized == null) {
            return null;
        }
        return hmac(indexKey, (field + ":" + normalized).getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] aad(String field) {
        return (AAD_PREFIX + Objects.requireNonNull(field, "field")).getBytes(StandardCharsets.UTF_8);
    }

    /** HKDF-SHA256 (RFC 5869) without salt, one block of output. */
    static byte[] hkdf(byte[] inputKey, byte[] info) {
        byte[] prk = hmac(new byte[32], inputKey);
        byte[] block = new byte[info.length + 1];
        System.arraycopy(info, 0, block, 0, info.length);
        block[info.length] = 1;
        return hmac(prk, block);
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is required by the Java platform", e);
        }
    }
}
