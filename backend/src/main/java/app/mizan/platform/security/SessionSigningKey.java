package app.mizan.platform.security;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

/** The HMAC-SHA256 key that signs and verifies session tokens. */
record SessionSigningKey(SecretKey secretKey) {

    /** HS256 needs a key of at least 256 bits (RFC 7518, section 3.2). */
    static final int MIN_BYTES = 32;

    private static final Logger log = LoggerFactory.getLogger(SessionSigningKey.class);

    /**
     * Uses the configured secret, else the environment secret, else a random key (with a warning).
     *
     * @throws IllegalStateException when a secret is given but shorter than 32 bytes
     */
    static SessionSigningKey resolve(String configuredSecret, String environmentSecret) {
        String secret = StringUtils.hasText(configuredSecret) ? configuredSecret : environmentSecret;
        if (!StringUtils.hasText(secret)) {
            byte[] random = new byte[MIN_BYTES];
            new SecureRandom().nextBytes(random);
            log.warn("No session signing secret configured (app.security.jwt-secret or MIZAN_JWT_SECRET): "
                    + "using a random key, so sessions will not survive a restart");
            return new SessionSigningKey(new SecretKeySpec(random, "HmacSHA256"));
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_BYTES) {
            throw new IllegalStateException("The session signing secret (app.security.jwt-secret or MIZAN_JWT_SECRET) must be at least "
                    + MIN_BYTES + " bytes long, got " + bytes.length);
        }
        return new SessionSigningKey(new SecretKeySpec(bytes, "HmacSHA256"));
    }

    @Override
    public String toString() {
        return "SessionSigningKey[redacted]";
    }
}
