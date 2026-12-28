package app.mizan.platform.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.ids.Ids;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** {@link Ids} lives in its own package; its tests sit here with the other tenancy and id tests. */
class IdsTest {

    @Test
    void newIdIsAnRfc9562Version7Uuid() {
        UUID id = Ids.newId();

        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
    }

    @Test
    void newIdEmbedsTheCurrentTime() {
        long before = System.currentTimeMillis();
        UUID id = Ids.newId();
        long after = System.currentTimeMillis();

        // The counter may borrow a millisecond or two under heavy load, never more than that here.
        assertThat(Ids.epochMillis(id)).isBetween(before, after + 5);
    }

    @Test
    void idsFromOneThreadAreStrictlyIncreasingEvenWithinTheSameMillisecond() {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 20_000; i++) {
            ids.add(Ids.newId());
        }

        for (int i = 1; i < ids.size(); i++) {
            // UUID.compareTo compares signed longs; v7 ids of this era have a positive most significant half
            assertThat(ids.get(i)).isGreaterThan(ids.get(i - 1));
            assertThat(ids.get(i).toString()).isGreaterThan(ids.get(i - 1).toString());
        }
    }

    @Test
    void idsAreUniqueAcrossThreads() throws Exception {
        Set<UUID> ids = ConcurrentHashMap.newKeySet();
        try (var executor = Executors.newFixedThreadPool(8)) {
            for (int t = 0; t < 8; t++) {
                executor.submit(() -> IntStream.range(0, 5_000).forEach(i -> ids.add(Ids.newId())));
            }
        }

        assertThat(ids).hasSize(40_000);
    }

    @Test
    void epochMillisRejectsOtherVersions() {
        assertThatThrownBy(() -> Ids.epochMillis(UUID.randomUUID())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void remapIsDeterministicAndDependsOnBothIds() {
        UUID old = UUID.fromString("00000000-0000-0000-0001-000000000001");
        UUID sandboxA = Ids.newId();
        UUID sandboxB = Ids.newId();

        assertThat(Ids.remap(old, sandboxA)).isEqualTo(Ids.remap(old, sandboxA));
        assertThat(Ids.remap(old, sandboxA)).isNotEqualTo(Ids.remap(old, sandboxB));
        assertThat(Ids.remap(old, sandboxA)).isNotEqualTo(old);

        Set<UUID> remapped = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            remapped.add(Ids.remap(Ids.newId(), sandboxA));
        }
        assertThat(remapped).hasSize(1000);
    }

    @Test
    void remapMatchesPostgresMd5Uuid() {
        // select md5('00000000-0000-0000-0001-000000000001' || '00000000-0000-0000-0000-000000000002')::uuid
        // computed independently: md5 of the 72 ASCII characters, hex read as a UUID
        UUID old = UUID.fromString("00000000-0000-0000-0001-000000000001");
        UUID target = UUID.fromString("00000000-0000-0000-0000-000000000002");
        String hex = md5Hex(old.toString() + target.toString());
        UUID expected = UUID.fromString(hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16)
                + "-" + hex.substring(16, 20) + "-" + hex.substring(20));

        assertThat(Ids.remap(old, target)).isEqualTo(expected);
    }

    private static String md5Hex(String text) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("MD5")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
