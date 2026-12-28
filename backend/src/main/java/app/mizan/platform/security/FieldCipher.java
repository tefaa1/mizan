package app.mizan.platform.security;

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

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Platform field encryption (r2a 2.2): AES-256-GCM envelopes ({@code nonce || ciphertext || tag}) and HMAC-SHA256 blind
 * indexes, keyed by {@code MIZAN_DATA_KEY} (the {@code app.connectors.data-key} property, whose default is the readable
 * DEV-ONLY placeholder of application.yaml, never a real key). The AAD is the field name, so a sandbox clone that copies
 * ciphertexts under remapped ids still decrypts. Used for payee IBANs and TOTP secrets.
 */
@Component
public class FieldCipher {

    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKey key;
    private final String keyId;
    private final byte[] indexKey;

    public FieldCipher(@Value("${app.connectors.data-key:}") String dataKey,
            @Value("${app.connectors.data-key-id:dev-1}") String keyId) {
        if (dataKey == null || dataKey.isBlank()) {
            throw new IllegalStateException("app.connectors.data-key (MIZAN_DATA_KEY) is not set");
        }
        byte[] bytes = Base64.getDecoder().decode(dataKey.strip());
        if (bytes.length != 32) {
            throw new IllegalStateException("The data key must be 32 bytes (AES-256), got " + bytes.length);
        }
        this.key = new SecretKeySpec(bytes, "AES");
        this.keyId = Objects.requireNonNull(keyId);
        this.indexKey = hmac(hmac(new byte[32], bytes), "mizan/platform-blind-index/v1\u0001".getBytes(StandardCharsets.UTF_8));
    }

    public String keyId() {
        return keyId;
    }

    public byte[] encrypt(String field, byte[] plaintext) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(field));
            byte[] sealed = cipher.doFinal(plaintext);
            return ByteBuffer.allocate(NONCE_BYTES + sealed.length).put(nonce).put(sealed).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not encrypt " + field, e);
        }
    }

    public byte[] encrypt(String field, String plaintext) {
        return encrypt(field, plaintext.getBytes(StandardCharsets.UTF_8));
    }

    public byte[] decrypt(String field, byte[] sealed) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_BYTES));
            cipher.updateAAD(aad(field));
            return cipher.doFinal(sealed, NONCE_BYTES, sealed.length - NONCE_BYTES);
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IllegalStateException("Could not decrypt " + field, e);
        }
    }

    public String decryptString(String field, byte[] sealed) {
        return new String(decrypt(field, sealed), StandardCharsets.UTF_8);
    }

    /** HMAC-SHA256 blind index of a normalised value for {@code field}. */
    public byte[] blindIndex(String field, String normalized) {
        return hmac(indexKey, (field + ":" + normalized).getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] aad(String field) {
        return ("mizan.platform." + field).getBytes(StandardCharsets.UTF_8);
    }

    static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
