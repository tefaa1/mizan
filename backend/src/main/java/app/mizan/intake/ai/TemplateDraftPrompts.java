package app.mizan.intake.ai;

import app.mizan.ai.AiHashes;
import app.mizan.ai.AiPrompt;
import app.mizan.ai.AiUseCase;
import app.mizan.intake.StatementKind;
import app.mizan.intake.ai.TemplateDraftValidators.Failure;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** Builds the requests of the use case {@code template-draft}: a byte-stable prefix and the masked input as JSON. */
final class TemplateDraftPrompts {

    static final int VERSION = 1;
    static final String SYSTEM = resource("system.md");
    static final String FEWSHOTS = resource("fewshots.json");
    static final String PROMPT_VERSION =
            AiHashes.promptVersion(AiUseCase.TEMPLATE_DRAFT, VERSION, SYSTEM, FEWSHOTS);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private TemplateDraftPrompts() {
    }

    /** The first turn: the masked file. */
    static AiPrompt first(MaskedFile file, StatementKind hint) {
        return prompt(input(file, hint));
    }

    /** The repair: a fresh call with the same input, the refused draft and what Java found wrong with it. */
    static AiPrompt repair(MaskedFile file, StatementKind hint, TemplateDraft previous, List<Failure> failures) {
        Map<String, Object> input = input(file, hint);
        input.put("previousDraft", previous);
        input.put("failures", failures);
        return prompt(input);
    }

    /** The fixture key of a file: 16 hex of the SHA-256 of its bytes. */
    static String scenarioKey(byte[] bytes) {
        return AiHashes.sha256(bytes).substring(0, 16);
    }

    private static Map<String, Object> input(MaskedFile file, StatementKind hint) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("file", file.asInput(hint == null ? "UNKNOWN" : hint.name()));
        return input;
    }

    private static AiPrompt prompt(Map<String, Object> input) {
        return new AiPrompt(SYSTEM, List.of("Examples (masked input and the accepted answer):\n" + FEWSHOTS),
                JSON.writeValueAsString(input));
    }

    private static String resource(String name) {
        String path = "ai-prompts/template-draft/v" + VERSION + "/" + name;
        try (InputStream in = TemplateDraftPrompts.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Missing " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
