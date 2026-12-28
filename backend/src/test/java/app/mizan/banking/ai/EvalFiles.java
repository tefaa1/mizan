package app.mizan.banking.ai;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The golden set of {@code eval/match-suggest} at the repo root. */
final class EvalFiles {

    static final JsonMapper JSON = JsonMapper.builder().build();

    private EvalFiles() {
    }

    /** {@code eval/match-suggest}, found upwards from the working directory. */
    static Path root() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path root = dir.resolve("eval/match-suggest");
            if (Files.isRegularFile(root.resolve("items/dev.jsonl"))) {
                return root;
            }
        }
        throw new IllegalStateException("eval/match-suggest/items/dev.jsonl not found above the working directory");
    }

    /** Golden items by id, in file order. */
    static Map<String, JsonNode> items(String split) {
        Map<String, JsonNode> items = new LinkedHashMap<>();
        for (String line : read(root().resolve("items/" + split + ".jsonl")).split("\n")) {
            if (!line.isBlank()) {
                JsonNode item = JSON.readTree(line);
                items.put(item.get("itemId").asString(), item);
            }
        }
        return items;
    }

    static String read(Path path) {
        try {
            return Files.readString(path).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void write(Path path, String text) {
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
