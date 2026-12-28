package app.mizan.banking.matching;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Signatures of solutions (docs/spec/banking.md 7.4): {@code sha256_hex("lines:" + sorted line ids joined by "," +
 * "|items:" + sorted "accountKey/openItemKey/amount" joined by ",")}. A RULE solution whose signature equals a REJECTED or
 * REVERSED group of the entity is never proposed again.
 */
public final class Signatures {

    /** One allocation of a signature. */
    public record Member(String accountKey, String openItemKey, long amountMinor) {
    }

    private Signatures() {
    }

    public static String of(Collection<UUID> lineIds, Collection<Member> members) {
        String lines = String.join(",", lineIds.stream().map(UUID::toString).sorted().toList());
        String items = String.join(",", members.stream()
                .map(m -> m.accountKey() + "/" + m.openItemKey() + "/" + m.amountMinor()).sorted().toList());
        return sha256Hex("lines:" + lines + "|items:" + items);
    }

    static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
