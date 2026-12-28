package app.mizan.platform.ids;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Identifier factory. Every entity id is generated here, in Java, never by the database.
 *
 * <p>{@link #newId()} returns RFC 9562 UUID version 7 values: a 48-bit Unix millisecond timestamp, a 12-bit counter
 * that keeps ids from one process strictly increasing within the same millisecond, and 62 random bits. Ids therefore
 * sort by creation time, which keeps B-tree inserts append-mostly.
 *
 * <p>{@link #remap(UUID, UUID)} is the Java twin of the SQL function {@code remap_id(old, target)} used when a sandbox
 * tenant is cloned from a seed: the id of a cloned row is {@code md5(old || target)} read as a UUID.
 */
public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int COUNTER_BITS = 12;
    private static final long COUNTER_MASK = (1L << COUNTER_BITS) - 1;
    private static final long VARIANT_BITS = 0x8000_0000_0000_0000L;
    private static final long RANDOM_62_MASK = 0x3FFF_FFFF_FFFF_FFFFL;

    /** (unix millis << 12) | counter of the last id handed out. */
    private static final AtomicLong LAST = new AtomicLong();

    private Ids() {
    }

    /** A new time-ordered UUIDv7. Thread-safe and monotonic within this JVM. */
    public static UUID newId() {
        long next = LAST.updateAndGet(prev -> {
            long candidate = (System.currentTimeMillis() << COUNTER_BITS) | RANDOM.nextInt(1 << (COUNTER_BITS - 1));
            // Same millisecond (or a clock step backwards): keep counting up; a counter overflow borrows the next ms.
            return candidate > prev ? candidate : prev + 1;
        });
        long millis = next >>> COUNTER_BITS;
        long msb = (millis << 16) | (0x7L << 12) | (next & COUNTER_MASK);
        long lsb = VARIANT_BITS | (RANDOM.nextLong() & RANDOM_62_MASK);
        return new UUID(msb, lsb);
    }

    /** The Unix epoch millisecond embedded in a UUIDv7. */
    public static long epochMillis(UUID uuidV7) {
        if (uuidV7.version() != 7) {
            throw new IllegalArgumentException("Not a UUIDv7: " + uuidV7);
        }
        return uuidV7.getMostSignificantBits() >>> 16;
    }

    /**
     * Deterministic id of the copy of {@code old} inside tenant {@code target}; identical to SQL
     * {@code remap_id(old, target) = md5(old::text || target::text)::uuid}.
     */
    public static UUID remap(UUID old, UUID target) {
        Objects.requireNonNull(old, "old");
        Objects.requireNonNull(target, "target");
        byte[] digest = md5((old.toString() + target.toString()).getBytes(StandardCharsets.US_ASCII));
        long msb = 0;
        long lsb = 0;
        for (int i = 0; i < 8; i++) {
            msb = (msb << 8) | (digest[i] & 0xFF);
            lsb = (lsb << 8) | (digest[i + 8] & 0xFF);
        }
        return new UUID(msb, lsb);
    }

    private static byte[] md5(byte[] input) {
        try {
            return MessageDigest.getInstance("MD5").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 is required by the Java platform specification", e);
        }
    }
}
