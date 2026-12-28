package app.mizan.ai;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** The SHA-256 hashes of the module: scenario keys, prompt versions and request hashes. */
public final class AiHashes {

    private AiHashes() {
    }

    public static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The first 16 hex characters: the form of a scenario key. */
    public static String scenarioKey(String canonicalInput) {
        return sha256(canonicalInput).substring(0, 16);
    }

    /** {@code <useCase>@<n>+sha:<8 hex over the static prompt parts>}. */
    public static String promptVersion(AiUseCase useCase, int version, String... promptParts) {
        return useCase.id() + "@" + version + "+sha:" + sha256(String.join("\n\u0000\n", promptParts)).substring(0, 8);
    }

    /** The cached prefix: system and static blocks. */
    public static String prefixSha256(AiPrompt prompt) {
        return sha256(prompt.system() + "\n\u0000\n" + String.join("\n\u0000\n", prompt.staticBlocks()));
    }

    /** The {@code requestSha256} of a fixture turn: the whole prompt, as built. */
    public static String requestSha256(AiPrompt prompt) {
        return sha256(prefixSha256(prompt) + "\n" + prompt.userContent());
    }
}
