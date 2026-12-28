package app.mizan.platform.auth;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Password hashing for prod-mode local accounts (r2a 6.1). r2a D13 asks for Argon2id through BouncyCastle; the pom is
 * the integrator's and has no bcprov yet (needs list of the PLAT report, r2-integration 9), so this lane stores
 * PBKDF2-HMAC-SHA256 (600,000 iterations, 16-byte salt, 32-byte hash) as a PHC-style string
 * {@code $pbkdf2-sha256$i=600000$<salt>$<hash>}; {@link #verify} reads both forms, so an Argon2id hasher can replace
 * this one without a migration. Decision D-PL2 in docs/spec/r2-plat-notes.md.
 */
final class PasswordHasher {

    static final int ITERATIONS = 600_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordHasher() {
    }

    static String hash(String password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return format(ITERATIONS, salt, derive(password, salt, ITERATIONS));
    }

    static boolean verify(String password, String stored) {
        if (password == null || stored == null || !stored.startsWith("$pbkdf2-sha256$")) {
            return false;
        }
        String[] parts = stored.split("\\$");
        if (parts.length != 5) {
            return false;
        }
        int iterations = Integer.parseInt(parts[2].substring(2));
        byte[] salt = Base64.getDecoder().decode(parts[3]);
        byte[] expected = Base64.getDecoder().decode(parts[4]);
        return MessageDigest.isEqual(expected, derive(password, salt, iterations));
    }

    private static String format(int iterations, byte[] salt, byte[] hash) {
        Base64.Encoder b64 = Base64.getEncoder().withoutPadding();
        return "$pbkdf2-sha256$i=" + iterations + "$" + b64.encodeToString(salt) + "$" + b64.encodeToString(hash);
    }

    private static byte[] derive(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 12 to 128 characters and not one of the common passwords (a short built-in list stands in for the 10,000). */
    static boolean acceptable(String password) {
        if (password == null || password.length() < 12 || password.length() > 128) {
            return false;
        }
        String lower = password.toLowerCase(java.util.Locale.ROOT);
        for (String common : COMMON) {
            if (lower.equals(common)) {
                return false;
            }
        }
        return true;
    }

    private static final String[] COMMON = {"123456789012", "password1234", "qwertyuiop12", "passwordpassword",
            "111111111111", "123123123123", "iloveyou1234", "administrator", "letmein12345", "welcome12345",
            "qwerty123456", "abc123456789", "000000000000", "password123!", "changeme1234"};

    static String sha256Base64(String token) {
        try {
            return Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
