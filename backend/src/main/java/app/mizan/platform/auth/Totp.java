package app.mizan.platform.auth;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Map;
import java.util.OptionalLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * RFC 6238 TOTP (r2a 6.1): HMAC-SHA1, 6 digits, 30-second steps, one step of drift each way. A used step is never
 * accepted again (the caller keeps {@code app_user.totp_last_step}).
 *
 * <p>Demo personas have fixed public secrets [r2a D12]: the ASCII bytes of {@code MIZANDEMO} followed by the two-digit
 * persona number, right-padded with {@code 0} to 20 bytes (for example {@code MIZANDEMO05000000000} for the treasurer).
 * They protect nothing: the demo shows its own current code in {@code GET /api/auth/me.demoAuthenticator}.
 */
public final class Totp {

    public static final int STEP_SECONDS = 30;
    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Persona numbers of the seed (V2, V162): the NN of the user ids. */
    static final Map<String, Integer> PERSONA_NUMBERS = Map.ofEntries(Map.entry("owner", 1),
            Map.entry("finance_manager", 2), Map.entry("accountant", 3), Map.entry("analyst", 4),
            Map.entry("treasurer", 5), Map.entry("auditor", 6), Map.entry("admin", 7), Map.entry("employee", 8),
            Map.entry("supplier", 9), Map.entry("employee2", 11), Map.entry("supplier2", 12));

    private Totp() {
    }

    public static byte[] demoSecret(String persona) {
        int number = PERSONA_NUMBERS.getOrDefault(persona, Math.abs(persona.hashCode() % 90) + 13);
        StringBuilder text = new StringBuilder("MIZANDEMO").append(String.format("%02d", number));
        while (text.length() < 20) {
            text.append('0');
        }
        return text.toString().getBytes(StandardCharsets.US_ASCII);
    }

    public static byte[] newSecret() {
        byte[] secret = new byte[20];
        RANDOM.nextBytes(secret);
        return secret;
    }

    public static long step(Instant at) {
        return Math.floorDiv(at.getEpochSecond(), STEP_SECONDS);
    }

    public static String code(byte[] secret, long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int offset = hash[hash.length - 1] & 0x0f;
            int binary = ((hash[offset] & 0x7f) << 24) | ((hash[offset + 1] & 0xff) << 16)
                    | ((hash[offset + 2] & 0xff) << 8) | (hash[offset + 3] & 0xff);
            return String.format("%06d", binary % 1_000_000);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The step the code belongs to (now, one before or one after), when it is newer than {@code lastStep}; empty for a
     * wrong or replayed code.
     */
    public static OptionalLong verify(byte[] secret, String code, Instant now, Long lastStep) {
        if (code == null || !code.strip().matches("\\d{6}")) {
            return OptionalLong.empty();
        }
        String wanted = code.strip();
        long current = step(now);
        for (long s = current - 1; s <= current + 1; s++) {
            if (code(secret, s).equals(wanted)) {
                return lastStep != null && s <= lastStep ? OptionalLong.empty() : OptionalLong.of(s);
            }
        }
        return OptionalLong.empty();
    }

    public static String base32(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte b : bytes) {
            buffer = (buffer << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                out.append(BASE32.charAt((buffer >> (bits - 5)) & 31));
                bits -= 5;
            }
        }
        if (bits > 0) {
            out.append(BASE32.charAt((buffer << (5 - bits)) & 31));
        }
        while (out.length() % 8 != 0) {
            out.append('=');
        }
        return out.toString();
    }

    public static String otpauthUri(String issuer, String account, byte[] secret) {
        String encodedIssuer = java.net.URLEncoder.encode(issuer, StandardCharsets.UTF_8).replace("+", "%20");
        String encodedAccount = java.net.URLEncoder.encode(account, StandardCharsets.UTF_8).replace("+", "%20");
        return "otpauth://totp/" + encodedIssuer + ":" + encodedAccount + "?secret=" + base32(secret).replace("=", "")
                + "&issuer=" + encodedIssuer + "&algorithm=SHA1&digits=6&period=30";
    }
}
