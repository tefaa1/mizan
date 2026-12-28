package app.mizan.banking.ai;

import app.mizan.ai.AiHashes;
import java.util.HashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** Refuses a held-out split that differs from its lock (r3.md 6.1). */
final class HeldOutLock {

    private HeldOutLock() {
    }

    static void verify(String split) {
        if (!split.equals("heldout")) {
            return;
        }
        JsonNode lock = EvalFiles.JSON.readTree(EvalFiles.read(EvalFiles.root().resolve("heldout.lock.json")));
        Map<String, String> locked = new HashMap<>();
        lock.get("items").forEach(i -> locked.put(i.get("itemId").asString(), i.get("itemSha256").asString()));
        Map<String, String> actual = new HashMap<>();
        for (String line : EvalFiles.read(EvalFiles.root().resolve("items/heldout.jsonl")).split("\n")) {
            if (!line.isBlank()) {
                actual.put(EvalFiles.JSON.readTree(line).get("itemId").asString(), AiHashes.sha256(line));
            }
        }
        if (!locked.equals(actual)) {
            throw new IllegalStateException("eval/match-suggest/items/heldout.jsonl differs from heldout.lock.json");
        }
    }
}
