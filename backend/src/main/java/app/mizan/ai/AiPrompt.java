package app.mizan.ai;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * A prompt. {@code system} and {@code staticBlocks} are byte-stable for a prompt version (the cached prefix);
 * {@code userContent} is the masked input. {@code references} are business references in it, such as statement numbers:
 * one that looks like an account number is not personal data.
 */
public record AiPrompt(String system, List<String> staticBlocks, String userContent, Set<String> references) {

    public AiPrompt(String system, List<String> staticBlocks, String userContent) {
        this(system, staticBlocks, userContent, Set.of());
    }

    public AiPrompt {
        Objects.requireNonNull(system, "system");
        Objects.requireNonNull(userContent, "userContent");
        staticBlocks = List.copyOf(staticBlocks);
        references = Set.copyOf(references);
    }
}
